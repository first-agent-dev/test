package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgTransportChain
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-24: a socket that connects and stays silent is not a broken session - it is a reject with its own
 * reason. Before, the read timeout escaped as `LOCAL_ERROR` and the summary counted it among sessions
 * (the owner's journal has exactly one such record: `dc=null, setup=0, LOCAL_ERROR` at the end of a
 * silent window), which hid the fact that a third party was holding threads.
 */
class TgInitTimeoutTest {

    private val testSecret = "0123456789abcdef0123456789abcdef"

    private fun chain(): TgTransportChain = TgTransportChain(
        h2MediaConnector = null,
        directWsConnector = null,
        cfWsConnector = null,
        directTcpConnector = null,
        cfBalancer = TgDomainBalancer(emptyList()),
    )

    @Test
    fun aSilentSocketEndsAsAnInitTimeoutReject() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val observed = AtomicReference<TgSessionSummary?>(null)
        try {
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain(),
                relayExecutor = executor,
                initTimeoutMs = 120,
                onOutcome = { observed.set(it) },
            )
            val client = Socket("127.0.0.1", server.localPort)
            try {
                val accepted = server.accept()
                val summary = session.handle(accepted)
                assertEquals(TgSessionCloseCause.HANDSHAKE_REJECTED, summary.closedBy)
                assertEquals(TgRejectReason.INIT_TIMEOUT, summary.rejectReason)
                assertEquals("the reason reaches the journal, not the raw text", summary.rejectReason, observed.get()?.rejectReason)
                assertTrue("the message names the window, not a domain", "within 120 ms" in (summary.error ?: ""))
            } finally {
                client.close()
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    /** A closing client stays a different reason: the two must never collapse again. */
    @Test
    fun aClientThatHangsUpIsStillClosedBeforeInit() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        try {
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain(),
                relayExecutor = executor,
                initTimeoutMs = 5_000,
            )
            Socket("127.0.0.1", server.localPort).use { client ->
                val accepted = server.accept()
                client.close()
                val summary = session.handle(accepted)
                assertEquals(TgSessionCloseCause.HANDSHAKE_REJECTED, summary.closedBy)
                assertEquals(TgRejectReason.CLOSED_BEFORE_INIT, summary.rejectReason)
            }
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    /** The new reason survives the journal round trip and rolls up like the others. */
    @Test
    fun initTimeoutsAreJournalledAndCounted() {
        val dir = Files.createTempDirectory("tginit").toFile()
        var now = 5_000L
        val journal = TgJournal(dir, clock = { now })
        journal.record(
            TgSessionSummary(
                dcIdx = null,
                transportKind = null,
                bytesClientToUpstream = 0,
                bytesUpstreamToClient = 0,
                error = "Client sent no obf2 init within 10000 ms",
                closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
                rejectReason = TgRejectReason.INIT_TIMEOUT,
            ),
        )
        now = 6_000L
        journal.flush()
        val lines = TgJournal.read(dir)
        assertTrue(lines.any { it.contains("INIT_TIMEOUT") })
        val summary = TgJournalSummary.of(lines, sinceMs = 0L)
        assertEquals(1, summary.rejected)
        assertEquals(0, summary.sessions)
        assertEquals(mapOf(TgRejectReason.INIT_TIMEOUT to 1), summary.rejectedByReason)
    }
}
