package io.github.firstagentdev.byezapret

import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * R4-02 regression pins (audit round 2): thread-per-connection is bounded by a hard
 * slot cap — connections beyond [Socks5ProxyServer.maxClients] are accepted and closed
 * at once (prompt EOF/reset), admitted clients are unaffected, and the accept loop
 * resumes serving fresh handshakes as soon as a slot frees.
 *
 * Mutational witness (E482 MA-11): removing the cap check must kill
 * `rejectsConnectionsBeyondTheCapWithPromptEofWhileHeldClientsStayAccepted`.
 */
class Socks5ProxyServerConnectionCapTest {

    private fun connect(port: Int, soTimeoutMs: Int = 3_000): Socket =
        Socket("127.0.0.1", port).apply { soTimeout = soTimeoutMs }

    /** Rejected = prompt EOF (-1) or a reset — a read TIMEOUT means the socket was held open. */
    private fun assertPromptlyClosed(beyond: Socket, label: String) {
        val outcome = runCatching { beyond.getInputStream().read() }
        val promptlyClosed = outcome.fold(
            onSuccess = { it == -1 },
            onFailure = { it !is SocketTimeoutException },
        )
        assertTrue(
            "$label must be closed promptly (EOF or reset), never held open past the read " +
                "timeout; got $outcome",
            promptlyClosed,
        )
    }

    private fun awaitAdmitted(server: Socks5ProxyServer, expected: Int, deadlineMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + deadlineMs
        while (server.activeClientCount < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(
            "server must admit $expected client(s) into slots, got ${server.activeClientCount}",
            server.activeClientCount >= expected,
        )
    }

    @Test
    fun rejectsConnectionsBeyondTheCapWithPromptEofWhileHeldClientsStayAccepted() {
        Socks5ProxyServer(port = 0, maxClients = 2).use { server ->
            server.start()
            val held = mutableListOf<Socket>()
            try {
                repeat(2) { held += connect(server.boundPort) }
                awaitAdmitted(server, 2)

                connect(server.boundPort).use { beyond ->
                    assertPromptlyClosed(beyond, "the over-cap connection")
                }
                assertTrue(
                    "the rejection must be counted, got ${server.rejectedClientCount}",
                    server.rejectedClientCount >= 1,
                )
                assertTrue(
                    "admitted clients must keep their slots, got ${server.activeClientCount}",
                    server.activeClientCount == 2,
                )
            } finally {
                held.forEach { runCatching { it.close() } }
            }
        }
    }

    @Test
    fun resumesServingFreshHandshakesAfterASlotFrees() {
        Socks5ProxyServer(port = 0, maxClients = 1).use { server ->
            server.start()
            val held = connect(server.boundPort)
            try {
                awaitAdmitted(server, 1)
                connect(server.boundPort).use { beyond ->
                    assertPromptlyClosed(beyond, "the over-cap connection")
                }

                held.close()
                val deadline = System.currentTimeMillis() + 10_000
                var served = false
                while (!served && System.currentTimeMillis() < deadline) {
                    served = runCatching {
                        connect(server.boundPort, soTimeoutMs = 2_000).use { probe ->
                            val out = probe.getOutputStream()
                            out.write(byteArrayOf(5, 1, 0))
                            out.flush()
                            val input = probe.getInputStream()
                            input.read() == 5 && input.read() == 0
                        }
                    }.getOrDefault(false)
                    if (!served) Thread.sleep(100)
                }
                assertTrue(
                    "the server must resume serving SOCKS handshakes after a slot frees",
                    served,
                )
            } finally {
                runCatching { held.close() }
            }
        }
    }
}
