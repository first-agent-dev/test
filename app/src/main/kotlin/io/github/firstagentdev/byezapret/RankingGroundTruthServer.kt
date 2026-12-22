package io.github.firstagentdev.byezapret

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

/**
 * WS-R ground-truth fixture over the JDK HTTP server (TEST-WSR-L2-01).
 *
 * **DEVICE-UNREACHABLE:** `com.sun.net.httpserver` is a JDK-only API that the
 * Android runtime does not provide; calling this class on a device throws
 * `NoClassDefFoundError`. Keep it JVM/CI-side; the on-device twin is
 * [WsFixtureServer] (raw `ServerSocket`, identical schedule via [GroundTruthOracle]).
 *
 * Routes:
 *  - `GET /control?round=N` — path control; scripted failures mark whole rounds
 *    INVALID (`brokenControlRounds`), proving invalid rounds are excluded from
 *    scoring yet visible in the full log.
 *  - `GET /probe?strategy=<id>` — per-strategy outcome according to its
 *    [GroundTruthProfile]; the neutral arm follows [NeutralMode].
 */
internal class RankingGroundTruthServer(
    neutralMode: NeutralMode,
    profiles: Map<String, GroundTruthProfile>,
    brokenControlRounds: Set<Int> = emptySet(),
) : AutoCloseable {

    private val oracle = GroundTruthOracle(neutralMode, profiles, brokenControlRounds)
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.createContext("/control") { exchange ->
            val round = exchange.requestURI.query
                ?.substringAfter("round=", "")
                ?.substringBefore("&")
                ?.toIntOrNull() ?: -1
            val (status, bodyBytes) = oracle.controlOutcome(round)
            respond(exchange, status, bodyBytes)
        }
        server.createContext("/probe") { exchange ->
            val strategyId = exchange.requestURI.query
                ?.substringAfter("strategy=", "")
                ?.substringBefore("&")
                ?: ""
            val (status, bodyBytes) = oracle.probeOutcome(strategyId)
            respond(exchange, status, bodyBytes)
        }
        server.start()
    }

    /** Ephemeral loopback base URL; never recorded in reports (non-deterministic). */
    val baseUrl: String
        get() = "http://127.0.0.1:${server.address.port}"

    private fun respond(exchange: com.sun.net.httpserver.HttpExchange, status: Int, bodyBytes: Int) {
        val body = ByteArray(bodyBytes) { 0x78 }
        exchange.responseHeaders.add("Content-Type", "application/octet-stream")
        exchange.sendResponseHeaders(status, if (bodyBytes == 0) -1L else bodyBytes.toLong())
        if (bodyBytes > 0) {
            exchange.responseBody.use { it.write(body) }
        }
        exchange.close()
    }

    override fun close() {
        server.stop(0)
    }
}
