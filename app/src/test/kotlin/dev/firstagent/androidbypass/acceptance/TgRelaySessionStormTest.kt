package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgStormPolicy
import io.github.firstagentdev.byezapret.TgTransportChain
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I07-23.10 (INV19) JVM spike: the session-side tarpit wiring on a real loopback socket pair.
 * The service scheduler itself is Android-side wiring (instrumented TEST-I07-23.10-A); here the
 * `stormHold` callback stands in for it and proves the session half of the contract: the verdict
 * releases the gate first, hands the socket off, and the session `finally` then leaves it alone.
 * Mutation this kills: `finally` closing the handed-off socket (the delay silently never happens).
 */
class TgRelaySessionStormTest {

    private val testSecret = "0123456789abcdef0123456789abcdef"

    private fun chain(): TgTransportChain = TgTransportChain(
        h2MediaConnector = null,
        directWsConnector = null,
        cfWsConnector = null,
        directTcpConnector = null,
        cfBalancer = TgDomainBalancer(emptyList()),
    )

    private class Harness {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val executor = Executors.newCachedThreadPool()
        fun close() {
            server.close()
            executor.shutdownNow()
        }
    }

    /** Connects a client, accepts server-side, lets [write] put the init bytes on the wire. */
    private fun dial(h: Harness, write: (Socket) -> Unit): Pair<Socket, Socket> {
        val client = Socket("127.0.0.1", h.server.localPort)
        val accepted = h.server.accept()
        write(client)
        return client to accepted
    }

    // The service's releaseGate pattern (CZ-34): idempotent, counted exactly once.
    private class GateProbe(val order: ConcurrentLinkedQueue<String>) {
        private val released = AtomicBoolean(false)
        val releases = AtomicLong(0)
        val release: () -> Unit = {
            if (released.compareAndSet(false, true)) {
                releases.incrementAndGet()
                order += "gate"
            }
        }
    }

    @Test
    fun handedOffSocketSurvivesSessionFinallyUntilSchedulerClosesIt() {
        val h = Harness()
        try {
            val order = ConcurrentLinkedQueue<String>()
            val gate = GateProbe(order)
            val heldSocket = AtomicReference<Socket?>(null)
            val heldDelay = AtomicLong(-1)
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain(),
                relayExecutor = h.executor,
                stormPolicy = TgStormPolicy(),
                stormHold = { socket, delayMs ->
                    order += "hold"
                    heldSocket.set(socket)
                    heldDelay.set(delayMs)
                    true
                },
            )
            val (client, accepted) = dial(h) { it.getOutputStream().write(ByteArray(64) { 0x5A }) }
            try {
                val summary = try {
                    session.handle(accepted, onHandshake = gate.release)
                } finally {
                    gate.release()
                }

                assertEquals(TgRejectReason.BAD_INIT, summary.rejectReason)
                assertSame("the scheduler owns the very socket the session refused", accepted, heldSocket.get())
                assertEquals("the first storm reject waits one ladder step", 50L, heldDelay.get())
                assertFalse("the session finally must not close a handed-off socket", accepted.isClosed)
                assertEquals(
                    "the gate permit is released at the verdict, before the hold",
                    listOf("gate", "hold"),
                    order.toList(),
                )
                assertEquals("released exactly once across verdict and caller finally", 1L, gate.releases.get())

                // The scheduler's turn: after its delay it closes the socket itself.
                accepted.close()
                assertTrue(accepted.isClosed)
            } finally {
                client.close()
            }
        } finally {
            h.close()
        }
    }

    @Test
    fun aRefusedHandoffClosesTheSocketImmediately() {
        val h = Harness()
        try {
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain(),
                relayExecutor = h.executor,
                stormPolicy = TgStormPolicy(),
                stormHold = { _, _ -> false },
            )
            val (client, accepted) = dial(h) { it.getOutputStream().write(ByteArray(64) { 0x5A }) }
            try {
                val summary = session.handle(accepted)
                assertEquals(TgRejectReason.BAD_INIT, summary.rejectReason)
                assertTrue("no scheduler accepted the socket: the finally closes it now", accepted.isClosed)
            } finally {
                client.close()
            }
        } finally {
            h.close()
        }
    }

    @Test
    fun anUpstreamFailureWithoutAttemptsHandsOffToo() {
        val h = Harness()
        try {
            val order = ConcurrentLinkedQueue<String>()
            val gate = GateProbe(order)
            val heldDelay = AtomicLong(-1)
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain(),
                relayExecutor = h.executor,
                stormPolicy = TgStormPolicy(),
                stormHold = { _, delayMs ->
                    order += "hold"
                    heldDelay.set(delayMs)
                    true
                },
            )
            val seed56 = MtprotoObf2.generateSafeSeed56(java.util.Random(7))
            val (wireInit, _) = MtprotoObf2.buildClientInit(
                secretHex = testSecret,
                protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                dcIdx = 2,
                seed56 = seed56,
            )
            val (client, accepted) = dial(h) { it.getOutputStream().write(wireInit) }
            try {
                val summary = try {
                    session.handle(accepted, onHandshake = gate.release)
                } finally {
                    gate.release()
                }

                assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, summary.closedBy)
                assertTrue("nothing was dialable", summary.attempts.isEmpty())
                assertEquals(50L, heldDelay.get())
                assertFalse("the no-attempts verdict is held, not closed", accepted.isClosed)
                assertEquals(listOf("gate", "hold"), order.toList())
                assertEquals(1L, gate.releases.get())
            } finally {
                client.close()
            }
        } finally {
            h.close()
        }
    }
}
