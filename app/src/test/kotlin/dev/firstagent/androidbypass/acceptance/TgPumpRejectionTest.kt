package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc17 (RC14-07) — a rejected pump submission must not leave a connected upstream behind.
 *
 * The production relay executor is a bounded pool over a `SynchronousQueue`, so `submit` rejects when the
 * pool is saturated or already shut down - which is exactly what a stop during connect produces. The old
 * code let that `RejectedExecutionException` escape with the upstream already open, and the outer cleanup
 * closes only the **client**; a `DIRECT_TCP` upstream (a raw socket nobody else owns) outlived the session.
 *
 * This witness occupies the only pool thread, drives one real loopback session through a valid obf2 init
 * and a fake upstream, and requires the upstream to be closed before the session reports its outcome.
 */
class TgPumpRejectionTest {

    private val testSecret = "0123456789abcdef0123456789abcdef"

    @Test
    fun aRejectedPumpClosesTheConnectedUpstreamInsteadOfLeakingIt() {
        // One thread, no queue: the second submission is rejected exactly like a saturated production pool.
        val pool = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, SynchronousQueue())
        val release = CountDownLatch(1)
        // Unbounded on purpose: a slow machine must never free the thread and turn this witness into a
        // false pass - the task is released in the finally block.
        pool.execute { release.await() }

        val upstreamClosed = CountDownLatch(1)
        val upstreamCloseCalls = AtomicBoolean(false)
        val observed = AtomicReference<TgSessionSummary?>(null)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val clientThread = Thread {
            runCatching {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, _) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = testSecret,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = 2,
                    )
                    client.getOutputStream().write(wireInit)
                    client.getOutputStream().flush()
                    // Blocks until the relay tears the session down.
                    client.getInputStream().read()
                }
            }
        }

        try {
            val upstream = object : TgUpstreamConnection {
                override val kind: TgTransportKind = TgTransportKind.DIRECT_TCP
                override val label: String = "tcp:2"
                override fun send(data: ByteArray) = Unit
                override fun receive(): ByteArray? = null
                override fun close() {
                    upstreamCloseCalls.set(true)
                    upstreamClosed.countDown()
                }
            }
            val chain = TgTransportChain(
                h2MediaConnector = null,
                directWsConnector = TgUpstreamConnector { _, _ -> upstream },
                cfWsConnector = null,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(emptyList()),
            )
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain,
                relayExecutor = pool,
                drainTimeoutMs = 200L,
                onOutcome = { observed.set(it) },
            )

            clientThread.start()
            val summary = server.accept().use { session.handle(it) }

            assertTrue(
                "the upstream must not outlive the session whose pump was rejected",
                upstreamClosed.await(3, TimeUnit.SECONDS),
            )
            assertTrue(upstreamCloseCalls.get())
            assertEquals(
                "the session reports its own failure, not a clean close",
                TgSessionCloseCause.LOCAL_ERROR,
                summary.closedBy,
            )
            assertNotNull(summary.error)
            assertEquals(summary, observed.get())
        } finally {
            release.countDown()
            pool.shutdownNow()
            server.close()
        }
    }
}
