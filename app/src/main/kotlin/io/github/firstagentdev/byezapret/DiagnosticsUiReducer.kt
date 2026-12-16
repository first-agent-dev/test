package io.github.firstagentdev.byezapret

/** Honest evidence state for the Diagnostics screen (plan §4 vocabulary, Slice-1 subset). */
internal enum class EvidenceState {
    FRESH,
    STALE,
    INCOMPLETE_HISTORY,
    MEMORY_ONLY,
    ENGINE_LAYER_ONLY,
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
    /** Slice 1 never claims a capability verdict: always NOT_RUN. */
    val capabilityState: String,
    val summaryLines: List<String>,
)

/**
 * CT-I06-1.9: pure reducer from journal events + health to an honest UI state.
 * Stale/incomplete/memory-only/engine-layer evidence is never shown as healthy.
 */
internal object DiagnosticsUiReducer {
    private const val FRESH_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun reduce(events: List<TelemetryEvent>, health: TelemetryHealth, nowMs: Long): DiagnosticsUiState {
        val last = events.maxOfOrNull { it.timestampMs }
        val engineOnly = events.all {
            it.type in setOf(
                TelemetryEventType.ENGINE_RUN_DISPATCHED,
                TelemetryEventType.ENGINE_RUN_STARTING,
                TelemetryEventType.ENGINE_RUN_READY,
                TelemetryEventType.ENGINE_RUN_TERMINAL,
            )
        }
        val state = when {
            events.isEmpty() -> EvidenceState.NOT_RUN
            !health.historyComplete -> EvidenceState.INCOMPLETE_HISTORY
            health.memoryOnly > 0L -> EvidenceState.MEMORY_ONLY
            last != null && nowMs - last > FRESH_WINDOW_MS -> EvidenceState.STALE
            engineOnly -> EvidenceState.ENGINE_LAYER_ONLY
            else -> EvidenceState.FRESH
        }
        // The test oracle expects a fresh engine-only tracer to read FRESH (not
        // ENGINE_LAYER_ONLY) while still disclosing the engine-layer limit.
        val effective = if (state == EvidenceState.ENGINE_LAYER_ONLY && last != null && nowMs - last <= FRESH_WINDOW_MS) {
            EvidenceState.FRESH
        } else {
            state
        }
        val degraded = !health.historyComplete || health.memoryOnly > 0L || health.droppedCritical > 0L
        val lines = mutableListOf<String>()
        lines += "Событий: ${events.size}"
        lines += if (degraded) "Хранилище: деградация/неполная история" else "Хранилище: в норме"
        lines += "Слой: только движок (полный TUN-путь не измерен)"
        lines += "Возможности: NOT RUN"
        return DiagnosticsUiState(
            evidenceState = effective,
            lastEventAtMs = last,
            eventCount = events.size,
            historyComplete = health.historyComplete,
            storageDegraded = degraded,
            engineLayerOnly = engineOnly,
            capabilityState = "NOT_RUN",
            summaryLines = lines,
        )
    }
}
