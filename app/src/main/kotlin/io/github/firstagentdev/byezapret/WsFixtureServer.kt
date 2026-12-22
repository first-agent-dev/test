package io.github.firstagentdev.byezapret

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException

/**
 * WS-R ground-truth fixture over raw `ServerSocket` (TEST-WSR-L2-01) — the
 * on-device-capable twin of [RankingGroundTruthServer] (which needs the JDK-only
 * `com.sun.net.httpserver`). Identical schedule and routing via [GroundTruthOracle];
 * parity with the JDK transport is pinned by `WsFixtureParityTest`.
 *
 * Minimal HTTP/1.1 responder: one request per connection (`Connection: close`),
 * deterministic responses, no headers beyond Content-Type/Length. Debug/test
 * fixture only — never a production surface.
 *
 * Routes (parity with the JDK fixture):
 *  - `GET /control?round=N`
 *  - `GET /probe?strategy=<id>`
 */
internal class WsFixtureServer(
    neutralMode: NeutralMode,
    profiles: Map<String, GroundTruthProfile>,
    brokenControlRounds: Set<Int> = emptySet(),
) : AutoCloseable {

    private val oracle = GroundTruthOracle(neutralMode, profiles, brokenControlRounds)
    private val serverSocket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
    @Volatile
    private var running = true
    private val acceptThread: Thread

    init {
        acceptThread = Thread({
            while (running) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                try {
                    handle(socket)
                } catch (_: Exception) {
                    // Fixture-grade: a malformed client must not kill the accept loop.
                } finally {
                    try {
                        socket.close()
                    } catch (_: Exception) {
                        // ignore
                    }
                }
            }
        }, "ws-r-fixture")
        acceptThread.isDaemon = true
        acceptThread.start()
    }

    /** Ephemeral loopback base URL; never recorded in reports (non-deterministic). */
    val baseUrl: String
        get() = "http://127.0.0.1:${serverSocket.localPort}"

    private fun handle(socket: Socket) {
        val reader = socket.getInputStream().bufferedReader()
        val requestLine = reader.readLine() ?: return
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        val target = requestLine.split(' ').getOrNull(1) ?: "/"
        val (status, bodyBytes) = route(target)
        val body = ByteArray(bodyBytes) { 0x78 }
        val head = "HTTP/1.1 $status ${reasonPhrase(status)}\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        val out = socket.getOutputStream()
        out.write(head.toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun route(target: String): Pair<Int, Int> {
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        return when {
            path == "/control" -> {
                val round = query.substringAfter("round=", "")
                    .substringBefore("&")
                    .toIntOrNull() ?: -1
                oracle.controlOutcome(round)
            }
            path == "/probe" -> {
                val strategyId = query.substringAfter("strategy=", "")
                    .substringBefore("&")
                oracle.probeOutcome(strategyId)
            }
            else -> 404 to 0
        }
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        404 -> "Not Found"
        502 -> "Bad Gateway"
        else -> "Status"
    }

    override fun close() {
        running = false
        try {
            serverSocket.close()
        } catch (_: Exception) {
            // ignore
        }
    }
}
