package io.github.firstagentdev.byezapret

import org.json.JSONObject

/** The 13 Slice-1 telemetry event rows (plan §4 / ADR §8.6). */
internal enum class TelemetryEventType {
    ENGINE_RUN_DISPATCHED,
    ENGINE_RUN_STARTING,
    ENGINE_RUN_READY,
    ENGINE_RUN_TERMINAL,
    SWITCH_TRANSITION,
    TUNNEL_SEGMENT_CLOSED,
    RX_ZERO_WINDOW_STARTED,
    RX_ZERO_WINDOW_ENDED,
    USER_VOTE,
    USER_CAPABILITY_VERDICT,
    TELEMETRY_HEALTH,
    TG_ATTEMPT_OUTCOME,
    JOURNAL_RECOVERED,
    /** Task 2026-12-21: shade Next admission verdicts (debug-grade tap feedback → diagnostics only). */
    NEXT_ADMISSION,
}

/**
 * CT-I06-1.7: coverage health row keyed by the network session — `txId = net-<epoch>`
 * keeps later sessions from coalescing into an earlier session's first row (the
 * idempotency key is `(type, identity, phase)`; health rows have no run/dispatch id).
 * Phase must already be normalized to the exporter allowlist by the caller.
 */
internal fun networkCoverageEvent(
    phase: String,
    networkEpoch: Long,
    nowMs: Long,
    payload: Map<String, String> = emptyMap(),
): TelemetryEvent = TelemetryEvent(
    type = TelemetryEventType.TELEMETRY_HEALTH,
    timestampMs = nowMs,
    txId = "net-$networkEpoch",
    phase = phase,
    payload = payload,
)

/** Opaque identity shared by both edges of one rx-zero window, distinct within a segment. */
internal fun rxZeroWindowTxId(runId: Long, segmentId: Long, startedAtMs: Long): String =
    "rx-$runId-$segmentId-$startedAtMs"

/**
 * One self-contained telemetry event. `payload` carries only allowlisted, typed fields
 * (enum names, counts, opaque aliases) — never raw argv/lines/hostlists/domains/IPs/
 * exception text. Terminal/segment summaries are self-contained: they carry their own
 * totals and do not depend on earlier rows.
 */
internal data class TelemetryEvent(
    val type: TelemetryEventType,
    val timestampMs: Long,
    val dispatchId: String? = null,
    val runId: Long? = null,
    val txId: String? = null,
    val segmentId: Long? = null,
    val phase: String? = null,
    val payload: Map<String, String> = emptyMap(),
) {
    /** Idempotency key: `(type, dispatchId/runId/txId/segmentId, phase)`; each rx-zero window has its own txId. */
    fun idempotencyKey(): String {
        val identity = when (type) {
            TelemetryEventType.ENGINE_RUN_DISPATCHED,
            TelemetryEventType.ENGINE_RUN_STARTING,
            TelemetryEventType.ENGINE_RUN_READY,
            TelemetryEventType.ENGINE_RUN_TERMINAL -> dispatchId ?: runId?.toString()
            TelemetryEventType.SWITCH_TRANSITION -> txId ?: dispatchId ?: runId?.toString()
            TelemetryEventType.TUNNEL_SEGMENT_CLOSED -> segmentId?.toString() ?: txId ?: runId?.toString()
            TelemetryEventType.RX_ZERO_WINDOW_STARTED,
            TelemetryEventType.RX_ZERO_WINDOW_ENDED -> txId ?: segmentId?.toString() ?: runId?.toString()
            TelemetryEventType.USER_VOTE,
            TelemetryEventType.USER_CAPABILITY_VERDICT -> txId ?: runId?.toString()
            TelemetryEventType.TELEMETRY_HEALTH,
            TelemetryEventType.TG_ATTEMPT_OUTCOME,
            TelemetryEventType.JOURNAL_RECOVERED,
            TelemetryEventType.NEXT_ADMISSION -> txId ?: dispatchId ?: runId?.toString()
        }
        return listOf(type.name, identity.orEmpty(), phase ?: "").joinToString("|")
    }

    /** Exact UTF-8 JSON row size for the per-event byte cap (≤2 KiB). */
    fun serializedBytes(): Int {
        val jsonPayload = JSONObject()
        payload.forEach { (key, value) -> jsonPayload.put(key, value) }
        val row = JSONObject().apply {
            put("type", type.name)
            put("timestampMs", timestampMs)
            put("dispatchId", dispatchId ?: JSONObject.NULL)
            put("runId", runId ?: JSONObject.NULL)
            put("txId", txId ?: JSONObject.NULL)
            put("segmentId", segmentId ?: JSONObject.NULL)
            put("phase", phase ?: JSONObject.NULL)
            put("payload", jsonPayload)
        }
        return row.toString().toByteArray(Charsets.UTF_8).size
    }

    val isCritical: Boolean
        get() = type == TelemetryEventType.ENGINE_RUN_TERMINAL ||
            type == TelemetryEventType.SWITCH_TRANSITION ||
            type == TelemetryEventType.TUNNEL_SEGMENT_CLOSED ||
            type == TelemetryEventType.USER_VOTE ||
            type == TelemetryEventType.JOURNAL_RECOVERED
}
