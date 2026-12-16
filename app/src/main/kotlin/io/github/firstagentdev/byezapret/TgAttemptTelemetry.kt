package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import okhttp3.Response

/**
 * How far a single upstream dial got before it succeeded or failed (CT-I04-6.1).
 *
 * The value is the stage that was **in progress** when the dial ended:
 * - [DNS]     name resolution (before OkHttp's `connectStart`)
 * - [TCP]     TCP connect
 * - [TLS]     TLS handshake
 * - [UPGRADE] request sent, waiting for the WebSocket 101 / HTTP response headers
 * - [READY]   the dial produced a usable connection or an answered HTTP response
 * - [UNKNOWN] not determinable (e.g. a bare budget timeout on a WebSocket dial)
 *
 * INV3: enum identifiers only - never a domain, URL or secret.
 */
enum class TgAttemptStage {
    UNKNOWN,
    DNS,
    TCP,
    TLS,
    UPGRADE,
    READY,
}

/**
 * Shape-only class of the route a dial used (CT-I04-6.1 / INV3).
 *
 * It answers "which kind of endpoint was dialled" without ever naming a domain, which is what the
 * media-host experiment needs: [KWS_MEDIA_1] is `kws{dc}-1.web.telegram.org`, [KWS_MEDIA] is
 * `kws{dc}.web.telegram.org`. The CF classes carry the scheme, never the CF domain.
 */
enum class TgRouteClass {
    /** Direct Telegram WebSocket on `kws{dc}.web.telegram.org` (non-media DC). */
    KWS_MAIN,

    /** Direct Telegram WebSocket on `kws{dc}.web.telegram.org` using TLS SNI fronting. */
    KWS_MAIN_FRONTED,

    /** Direct Telegram media WebSocket on `kws{dc}-1.web.telegram.org` (first media host). */
    KWS_MEDIA_1,

    /** Direct Telegram media WebSocket on `kws{dc}.web.telegram.org` (second media host). */
    KWS_MEDIA,

    /** Direct Telegram media WebSocket using TLS SNI fronting. */
    KWS_MEDIA_FRONTED,

    /** Cloudflare-fronted endpoint over TLS (`wss://` / `https://`). */
    CF_TLS,

    /** Cloudflare-fronted endpoint in cleartext (`ws://` / `http://`). */
    CF_PLAIN,

    /** Direct DC IP:443 TCP fallback. */
    DC_TCP,
}

/**
 * Implemented by connector failures that know how far the dial got and which route class it used.
 *
 * The chain reads this instead of pattern-matching human-readable messages, so the stage survives
 * refactors of the error text.
 */
interface TgAttemptDetail {
    /** Stage that was in progress when the dial failed. */
    val attemptStage: TgAttemptStage

    /** Route class of the failed dial, or null when the connector cannot tell. */
    val attemptRoute: TgRouteClass?

    /**
     * Individual dials made inside one connector call (media host A then B, TLS scheme then plain).
     * When non-empty the chain records these instead of a single aggregate attempt.
     */
    val subAttempts: List<TgTransportAttempt> get() = emptyList()
}

/** Generic [TgAttemptDetail] carrier for connectors that do not have a typed failure of their own. */
class TgDialFailure(
    message: String,
    override val attemptStage: TgAttemptStage,
    override val attemptRoute: TgRouteClass?,
    override val subAttempts: List<TgTransportAttempt> = emptyList(),
    cause: Throwable? = null,
) : IOException(message, cause), TgAttemptDetail

/**
 * Conservative stage classification from exception classes alone.
 *
 * Used where no `EventListener` stage is available: WebSocket dials (OkHttp 4.12.0 replaces the
 * client listener with `EventListener.NONE` for WebSocket calls, `RealWebSocket.kt:153-156`) and
 * the direct TCP fallback. Anything ambiguous - a bare `EOFException`, a `SocketException` reset,
 * a read timeout - stays [TgAttemptStage.UNKNOWN] rather than guessing.
 */
internal fun classifyFailureStage(failure: Throwable?): TgAttemptStage {
    var current: Throwable? = failure
    var depth = 0
    while (current != null && depth < 8) {
        val stage = when (current) {
            is UnknownHostException -> TgAttemptStage.DNS
            is SSLException -> TgAttemptStage.TLS
            is ConnectException -> TgAttemptStage.TCP
            is ProtocolException -> TgAttemptStage.UPGRADE
            else -> null
        }
        if (stage != null) return stage
        current = current.cause
        depth++
    }
    return TgAttemptStage.UNKNOWN
}

/**
 * Stage classification for one WebSocket dial.
 *
 * An HTTP status means the edge answered, so the failure is in the upgrade step; otherwise the
 * exception class decides. A dial that only hit our own `openLatch` budget stays
 * [TgAttemptStage.UNKNOWN]: nothing was observed, and inventing a stage there would be exactly the
 * kind of unproven premise the 2.5 s "dead DIRECT_WS" reading was built on.
 */
internal fun classifyWsStage(failure: Throwable?, responseCode: Int?): TgAttemptStage {
    if (responseCode != null) return TgAttemptStage.UPGRADE
    return classifyFailureStage(failure)
}

/**
 * Records the stage an HTTP call reached from OkHttp's `EventListener` callbacks (CT-I04-6.1).
 *
 * Works for the HTTP/2 media path (`OkHttpClient.newCall`). It does **not** fire for WebSocket
 * calls: `RealWebSocket.connect()` derives a client with `eventListener(EventListener.NONE)`, so a
 * listener installed on the shared client never sees the WS TCP/TLS/upgrade stages.
 */
internal class TgHttpStageTracker : EventListener() {
    private val current = AtomicReference(TgAttemptStage.UNKNOWN)

    /** Stage that is in progress, or [TgAttemptStage.UNKNOWN] before the first event. */
    fun stage(): TgAttemptStage = current.get()

    private fun enter(stage: TgAttemptStage) {
        current.set(stage)
    }

    override fun dnsStart(call: Call, domainName: String) {
        enter(TgAttemptStage.DNS)
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        enter(TgAttemptStage.TCP)
    }

    override fun secureConnectStart(call: Call) {
        enter(TgAttemptStage.TLS)
    }

    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        enter(TgAttemptStage.UPGRADE)
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        enter(TgAttemptStage.UPGRADE)
    }

    override fun requestHeadersStart(call: Call) {
        enter(TgAttemptStage.UPGRADE)
    }

    override fun responseHeadersStart(call: Call) {
        enter(TgAttemptStage.UPGRADE)
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        enter(TgAttemptStage.READY)
    }

    override fun callEnd(call: Call) {
        enter(TgAttemptStage.READY)
    }

    // callFailed / connectFailed / responseFailed / canceled deliberately keep the in-progress
    // stage: the last stage entered is the one that was running when the call died.
}

/**
 * Pure formatter for the per-session `TG session (...)` log line (CT-I04-6.1 / INV3).
 *
 * Extracted from `TgRelayService` so the attempt rendering and its censoring are JVM-testable.
 * The historical fields are emitted verbatim; `attempts=[...]` is appended.
 */
internal object TgSessionLog {
    /** `KIND/route/stage/elapsedMs/ok|fail[: error]`, e.g. `DIRECT_WS/kws_media_1/unknown/2501ms/fail: ...`. */
    fun formatAttempt(attempt: TgTransportAttempt, censor: (String) -> String = { it }): String {
        val route = attempt.route?.name?.lowercase() ?: "-"
        val stage = attempt.stage.name.lowercase()
        val verdict = if (attempt.succeeded) "ok" else "fail"
        val base = "${attempt.kind.name}/$route/$stage/${attempt.elapsedMs}ms/$verdict"
        val error = attempt.error?.takeIf { it.isNotBlank() }?.let(censor)
        return if (error == null) base else "$base: $error"
    }

    fun formatAttempts(attempts: List<TgTransportAttempt>, censor: (String) -> String = { it }): String =
        attempts.joinToString(separator = ", ", prefix = "[", postfix = "]") { formatAttempt(it, censor) }

    fun formatLine(
        summary: TgSessionSummary,
        durationMs: Long,
        censor: (String?) -> String? = { it },
    ): String {
        val safeError = censor(summary.error)
        val attempts = formatAttempts(summary.attempts) { raw -> censor(raw) ?: raw }
        return "TG session (dc=${summary.dcIdx}, via=${summary.transportKind}, close=${summary.closedBy}, " +
            "up=${summary.bytesClientToUpstream}B, down=${summary.bytesUpstreamToClient}B, " +
            "setupMs=${summary.setupMs}, dur=${durationMs}ms, error=$safeError, attempts=$attempts)"
    }
}

/**
 * CT-I06-1.10: owner-hop from the `TgRelayService` terminal summary to the diagnostic sink.
 *
 * Only allowlisted typed fields are projected (enum names, counts, bytes) — never raw
 * hosts, exception text or secrets. A stale relay generation is rejected (null) so a
 * late session from a previous relay instance can never publish. This function has no
 * path into feedback, ladder, evaluator or restart decisions.
 */
internal fun tgAttemptOutcomeEvent(
    summary: TgSessionSummary,
    relayGeneration: Int,
    expectedGeneration: Int,
    timestampMs: Long,
): TelemetryEvent? {
    if (relayGeneration != expectedGeneration) return null
    val first = summary.attempts.firstOrNull()
    return TelemetryEvent(
        type = TelemetryEventType.TG_ATTEMPT_OUTCOME,
        timestampMs = timestampMs,
        txId = "$relayGeneration-${java.util.UUID.randomUUID()}",
        payload = mapOf(
            "dcIdx" to (summary.dcIdx?.toString() ?: ""),
            "transportKind" to (summary.transportKind?.name ?: ""),
            "closedBy" to summary.closedBy.name,
            "bytesUp" to summary.bytesClientToUpstream.toString(),
            "bytesDown" to summary.bytesUpstreamToClient.toString(),
            "setupMs" to summary.setupMs.toString(),
            "attemptsCount" to summary.attempts.size.toString(),
            "succeededCount" to summary.attempts.count { it.succeeded }.toString(),
            "firstStage" to (first?.stage?.name ?: ""),
            "firstRoute" to (first?.route?.name ?: ""),
        ),
    )
}
