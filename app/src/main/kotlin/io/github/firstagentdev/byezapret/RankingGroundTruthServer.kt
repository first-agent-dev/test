package io.github.firstagentdev.byezapret

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/**
 * WS-R ground-truth fixture: a loopback HTTP server with a deterministic,
 * pre-registered outcome schedule per strategy id.
 *
 * Routes:
 *  - `GET /control?round=N` — path control; scripted failures mark whole
 *    rounds INVALID (`brokenControlRounds`), proving invalid rounds are
 *    excluded from scoring yet visible in the full log.
 *  - `GET /probe?strategy=<id>` — per-strategy outcome according to its
 *    [GroundTruthProfile]; the neutral arm follows [NeutralMode].
 *
 * Attempt counters are per strategy id and monotonic, so [GroundTruthProfile.NOISY_HALF]
 * is reproducible across runs (fresh server = same schedule).
 */
internal class RankingGroundTruthServer(
    private val neutralMode: NeutralMode,
    private val profiles: Map<String, GroundTruthProfile>,
    private val brokenControlRounds: Set<Int> = emptySet(),
) : AutoCloseable {

    private val attemptCounters = HashMap<String, AtomicInteger>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    init {
        server.createContext("/control") { exchange ->
            val round = exchange.requestURI.query
                ?.substringAfter("round=", "")
                ?.substringBefore("&")
                ?.toIntOrNull() ?: -1
            if (round in brokenControlRounds) {
                respond(exchange, 502, 0)
            } else {
                respond(exchange, 200, CONTROL_BODY_BYTES)
            }
        }
        server.createContext("/probe") { exchange ->
            val strategyId = exchange.requestURI.query
                ?.substringAfter("strategy=", "")
                ?.substringBefore("&")
                ?: ""
            val (status, bodyBytes) = probeOutcome(strategyId)
            respond(exchange, status, bodyBytes)
        }
        server.start()
    }

    /** Ephemeral loopback base URL; never recorded in reports (non-deterministic). */
    val baseUrl: String
        get() = "http://127.0.0.1:${server.address.port}"

    private fun nextAttempt(strategyId: String): Int = synchronized(attemptCounters) {
        attemptCounters.getOrPut(strategyId) { AtomicInteger(0) }.incrementAndGet()
    }

    private fun probeOutcome(strategyId: String): Pair<Int, Int> {
        if (strategyId.isEmpty()) return 400 to 0
        if (strategyId == NEUTRAL_STRATEGY_ID) {
            return when (neutralMode) {
                NeutralMode.BLOCKED -> 502 to 0
                NeutralMode.OPEN -> 200 to FULL_BODY_BYTES
            }
        }
        val profile = profiles[strategyId] ?: return 400 to 0
        val attempt = nextAttempt(strategyId)
        return when (profile) {
            GroundTruthProfile.WORKS -> 200 to FULL_BODY_BYTES
            GroundTruthProfile.BROKEN -> 502 to 0
            GroundTruthProfile.NOISY_HALF ->
                if (attempt % 2 == 1) 200 to FULL_BODY_BYTES else 502 to 0
            GroundTruthProfile.TRUNCATED_BODY -> 200 to 32
            GroundTruthProfile.NEUTRAL_LIKE ->
                when (neutralMode) {
                    NeutralMode.BLOCKED -> 502 to 0
                    NeutralMode.OPEN -> 200 to FULL_BODY_BYTES
                }
        }
    }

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
