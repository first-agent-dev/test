package io.github.firstagentdev.byezapret

import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * Real-probe transport seam and fetcher (WS-R L3; owner hybrid decision 2026-12-22).
 *
 * The run core measures only — it never starts, reconfigures or persists engine
 * state (INV5: plan/last-good are restored only via the UI restore flow). The
 * engine configuration under test is applied by the operator through the existing
 * start flow before the run:
 *
 * - [RealRunMode.NEUTRAL_FLAG] — the engine is started with the neutral line
 *   ([RealProbeRunAction.NEUTRAL_STRATEGY_LINE], `--udp-fake 0`): the engine
 *   runs the listener profile only, no bypass technique is applied; this run
 *   is the calibration/baseline run.
 * - [RealRunMode.STRATEGY] — the engine runs one real strategy; this run measures
 *   that strategy's bypass against the same catalog.
 *
 * [ProbeFetcher] fetches one catalog URL. [HttpProbeFetcher] is the production
 * implementation: HTTPS-only (port 443, ADR §5.4), no redirect following, body
 * read policy per [ProbeBodyProfile], optional SOCKS hop through the engine
 * ([viaEngine] arm) versus direct (NEUTRAL arm).
 */
internal fun interface ProbeFetcher {
    /** Fetches [url]; [viaEngine] selects the engine (SOCKS) path when available. */
    fun fetch(url: String, viaEngine: Boolean): ObservedHttpOutcome
}

/** Builds the probe URL for a catalog profile. Real mode: `https://host:443/path`. */
internal object ProbeUrls {
    fun https(profile: ProbeTargetProfile): String = "https://${profile.host}:443${profile.path}"
}

/**
 * Production [ProbeFetcher]: fresh connection per attempt, `Connection: close`,
 * no redirect follow (the classifier judges Location), truncation detection for
 * [ProbeBodyProfile.COMPLETE_SMALL_BODY], byte cap for [ProbeBodyProfile.READ_TO_CAP].
 *
 * @param engineSocks SOCKS address of the running engine (127.0.0.1:1080) for
 *   [viaEngine] arms; null = direct only (engine not on the probe path).
 */
internal class HttpProbeFetcher(
    private val engineSocks: InetSocketAddress?,
    private val connectTimeoutMs: Int = 8000,
    private val readTimeoutMs: Int = 8000,
) : ProbeFetcher {

    override fun fetch(url: String, viaEngine: Boolean): ObservedHttpOutcome {
        val proxy = if (viaEngine && engineSocks != null) {
            Proxy(Proxy.Type.SOCKS, engineSocks)
        } else {
            Proxy.NO_PROXY
        }
        return try {
            val connection = URL(url).openConnection(proxy) as HttpURLConnection
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Connection", "close")
            val status = connection.responseCode
            val locations = connection.getHeaderFields()["Location"]?.toList() ?: emptyList()
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            var bodyBytes = 0
            if (stream != null) {
                stream.use {
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = it.read(buffer)
                        if (read < 0) break
                        bodyBytes += read
                        if (bodyBytes >= ProbeCatalog.BODY_CAP_BYTES) break
                    }
                }
            }
            // COMPLETE_SMALL_BODY must observe a completed stream; the classifier
            // punishes truncation only for that profile (READ_TO_CAP is status-judged).
            val contentLength = connection.contentLengthLong
            val truncated = contentLength >= 0 && bodyBytes < contentLength
            connection.disconnect()
            ObservedHttpOutcome(status, locations, bodyBytes, truncated)
        } catch (_: Exception) {
            ObservedHttpOutcome(-1, emptyList(), 0, false)
        }
    }
}

/**
 * Hard wall-clock deadline per fetch (WS-R-ADV-1; calibration defect observed
 * on device 2026-12-22: DNS/connect-stack hangs outlived the 8s+8s phase
 * budgets — 65-123 s attempts nearly exhausted the 300 s FGS budget). A hung
 * [delegate] fetch is abandoned on a daemon thread and reported as transport
 * failure; `elapsedMs` in the run log keeps the observed truth.
 */
internal class DeadlineProbeFetcher(
    private val delegate: ProbeFetcher,
    private val deadlineMs: Long = ATTEMPT_DEADLINE_MS,
) : ProbeFetcher {

    override fun fetch(url: String, viaEngine: Boolean): ObservedHttpOutcome {
        var observed: ObservedHttpOutcome? = null
        val worker = Thread({ observed = delegate.fetch(url, viaEngine) }, "ws-r-probe-fetch")
        worker.isDaemon = true
        worker.start()
        worker.join(deadlineMs)
        return observed ?: ObservedHttpOutcome(-1, emptyList(), 0, false)
    }

    companion object {
        /** Covers the 8 s connect + 8 s read phase budgets plus DNS slack. */
        const val ATTEMPT_DEADLINE_MS: Long = 12_000
    }
}
