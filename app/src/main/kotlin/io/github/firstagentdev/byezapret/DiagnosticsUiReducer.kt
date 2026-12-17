package io.github.firstagentdev.byezapret

/** Honest evidence state for the Diagnostics screen (plan §4 vocabulary, Slice-1 subset). */
internal enum class EvidenceState {
    FRESH,
    STALE,
    INCOMPLETE_HISTORY,
    MEMORY_ONLY,
    NOT_RUN,
}

/** Last callback-derived network coverage observed in the telemetry journal. */
internal enum class DiagnosticsCoverage {
    ACTIVE,
    PENDING,
    LOST,
    UNKNOWN,
    NOT_RUN,
}

/** Thin render DTO for DiagnosticsActivity — no timers, probes or state machines. */
internal data class DiagnosticsUiState(
    val evidenceState: EvidenceState,
    val lastEventAtMs: Long?,
    val eventCount: Int,
    val historyComplete: Boolean,
    val storageDegraded: Boolean,
    val engineLayerOnly: Boolean,
    val networkCoverage: DiagnosticsCoverage,
    /** Slice 1 never claims a capability verdict: always NOT_RUN. */
    val capabilityState: String,
)

/**
 * CT-I06-1.9: pure reducer from journal events + health to an honest UI state.
 * Stale/incomplete/memory-only/engine-layer evidence is never shown as healthy.
 */
internal object DiagnosticsUiReducer {
    private const val FRESH_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun reduce(events: List<TelemetryEvent>, health: TelemetryHealth, nowMs: Long): DiagnosticsUiState {
        val last = events.maxOfOrNull { it.timestampMs }
        val hasEngineEvidence = events.any {
            it.type in setOf(
                TelemetryEventType.ENGINE_RUN_DISPATCHED,
                TelemetryEventType.ENGINE_RUN_STARTING,
                TelemetryEventType.ENGINE_RUN_READY,
                TelemetryEventType.ENGINE_RUN_TERMINAL,
            )
        }
        val hasCapabilityVerdict = events.any { it.type == TelemetryEventType.USER_CAPABILITY_VERDICT }
        val engineOnly = hasEngineEvidence && !hasCapabilityVerdict
        val lastNetworkHealth = events
            .filter { it.type == TelemetryEventType.TELEMETRY_HEALTH }
            .maxByOrNull { it.timestampMs }
        val networkCoverage = when (
            lastNetworkHealth?.payload?.get("coverage")
                ?: lastNetworkHealth?.phase?.removePrefix("NETWORK_")
        ) {
            "ACTIVE" -> DiagnosticsCoverage.ACTIVE
            "PENDING" -> DiagnosticsCoverage.PENDING
            "LOST" -> DiagnosticsCoverage.LOST
            "UNKNOWN", "CALLBACK_UNAVAILABLE" -> DiagnosticsCoverage.UNKNOWN
            else -> DiagnosticsCoverage.NOT_RUN
        }
        val incomplete = !health.historyComplete || health.recovered || health.rejected > 0L
        val state = when {
            incomplete -> EvidenceState.INCOMPLETE_HISTORY
            health.memoryOnly > 0L -> EvidenceState.MEMORY_ONLY
            events.isEmpty() -> EvidenceState.NOT_RUN
            last != null && nowMs - last > FRESH_WINDOW_MS -> EvidenceState.STALE
            else -> EvidenceState.FRESH
        }
        val degraded = incomplete || health.memoryOnly > 0L || health.droppedCritical > 0L
        return DiagnosticsUiState(
            evidenceState = state,
            lastEventAtMs = last,
            eventCount = events.size,
            historyComplete = health.historyComplete && !health.recovered && health.rejected == 0L,
            storageDegraded = degraded,
            engineLayerOnly = engineOnly,
            networkCoverage = networkCoverage,
            capabilityState = "NOT_RUN",
        )
    }
}
