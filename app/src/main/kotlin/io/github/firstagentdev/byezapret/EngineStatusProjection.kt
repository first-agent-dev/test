package io.github.firstagentdev.byezapret

/**
 * 2026-12-21 (notification/status projection, device report 519530bd): every status
 * surface (the shared notification's anchor and the Activity top line) renders exactly
 * TWO global states:
 *  1) the applied strategy — `#N <flags>` (catalog number + line), or
 *  2) the coarse phase — stopped / running / switching.
 *
 * Transient tap claims (Busy / stale / accepted / not-ready) are NOT part of this
 * projection: they are debug-grade feedback and belong to the diagnostics journal
 * ([TelemetryEventType.NEXT_ADMISSION]), never to a status surface.
 *
 * Pure Kotlin, JVM-tested: one mapping from the sticky DTO + the shared
 * [StrategySnapshot]. The apply+hello sync step lands here by construction —
 * `publishStableAttribution` (committed ticket + SOCKS5 greeting) flips the projection
 * right after hello, so surfaces re-render from engine truth at that moment.
 */
internal sealed interface EngineStatusProjection {
    /** State 1: the applied strategy. [number] is the 1-based catalog position (null = custom line). */
    data class Strategy(val number: Int?, val line: String) : EngineStatusProjection

    /** State 2 phase: a start/switch/rollback transition is in flight. */
    data object Switching : EngineStatusProjection

    /** State 2 phase: the engine runs but no committed strategy is proven yet. */
    data object Running : EngineStatusProjection

    /** State 2 phase: the engine is stopped (or stopping — the honest target). */
    data object Stopped : EngineStatusProjection
}

/**
 * Single projection rule (CT-2026-12-21): stopping/stopped/failed beats transitions,
 * transitions beat the strategy claim, and only a VERIFIED committed run with a known
 * line renders as «стратегия #N». Anything else that runs is just «работает».
 */
internal fun engineStatusProjection(
    state: DpiUiState,
    snapshot: StrategySnapshot?,
): EngineStatusProjection = when {
    state.proxyPhase == ProxyUiPhase.STOPPING ||
        state.proxyPhase == ProxyUiPhase.STOPPED ||
        state.proxyPhase == ProxyUiPhase.FAILED ||
        state.proxyPhase == ProxyUiPhase.UNKNOWN -> EngineStatusProjection.Stopped
    state.pendingTransition ||
        state.proxyPhase == ProxyUiPhase.VALIDATING ||
        state.proxyPhase == ProxyUiPhase.STARTING -> EngineStatusProjection.Switching
    state.attributionStatus == AttributionStatus.VERIFIED &&
        state.stableRunId != null &&
        snapshot?.line != null -> EngineStatusProjection.Strategy(snapshot.activeNumber, snapshot.line)
    else -> EngineStatusProjection.Running
}
