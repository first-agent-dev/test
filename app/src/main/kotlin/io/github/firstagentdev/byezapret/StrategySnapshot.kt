package io.github.firstagentdev.byezapret

/**
 * SLICE-I05-6 (CT-I05-6.1): one immutable presentation snapshot — every strategy-bearing
 * view renders from this single value; no view reads session/sticky/catalog on its own.
 *
 * Inputs are explicit and Android-free: line/label/arguments/runId come from the orchestrator
 * DTO (`DpiUiState.activeStrategy` + `activeRunId`), hostlistText from one atomic SessionState
 * read, catalog from `UserStrategyListStore` (the same CONFIG_PREFS list the ladder steps over).
 */
internal data class StrategySnapshot(
    /** Active strategy line (run/display truth); null = no strategy selected. */
    val line: String?,
    /** Committed hostlist as display text (one atomic SessionState read). */
    val hostlistText: String,
    /** Derived summary label of the active strategy. */
    val label: String,
    /** Materialized argv of the active strategy. */
    val arguments: List<String>,
    /** Engine runId owning the current display (CT-I05-3.3). */
    val runId: Long,
    /** Catalog = the only source of positions/ids (CT-I05-6.3). */
    val catalog: List<StrategyPoolEntry>,
) {
    /** List rows in catalog order — one numbering for the list AND the shade anchor (D1, INV12.7). */
    val rows: List<StrategyPoolUi.Row>
        get() = StrategyPoolUi.rowsFrom(catalog)

    /** 1-based DISPLAY position of [line] in [rows]; null when no line or line not in rows. */
    val activeNumber: Int?
        get() = StrategyPoolUi.activeRowIn(rows, line)?.plus(1)

    /** Catalog entry id for vote provenance (CT-I05-6.3); null = caller falls back to custom. */
    val entryId: String?
        get() = catalog.firstOrNull { it.sourceLine == line }?.id

    companion object {
        /** Single seam (CT-I05-6.1): the ONLY builder every view host calls. */
        fun capture(
            line: String?,
            hostlistText: String,
            label: String,
            arguments: List<String>,
            runId: Long,
            catalog: List<StrategyPoolEntry>,
        ): StrategySnapshot = StrategySnapshot(
            line,
            hostlistText,
            label,
            // Deeply immutable snapshot (feedback #6): never alias caller-owned lists.
            arguments.toList(),
            runId,
            catalog.toList(),
        )

        /**
         * SLICE-I05-6 / feedback #2 (F-I): the ONE assembly seam for the shade and the
         * Activity projections. Previously each host hand-copied the field picking and the
         * hostlist fallback (VpnModeService's copy drifted and missed the staged-selection
         * fallback). Staged `selectedHostlistDomains` is the run's projection; the persisted
         * session read is the fallback only.
         */
        fun fromUiState(
            state: DpiUiState,
            persistedHostlistText: String,
            catalog: List<StrategyPoolEntry>,
        ): StrategySnapshot = capture(
            line = state.activeStrategy.line,
            hostlistText = state.selectedHostlistDomains?.joinToString("\n") ?: persistedHostlistText,
            label = state.activeStrategy.label,
            arguments = state.activeStrategy.arguments,
            runId = state.activeRunId,
            catalog = catalog,
        )
    }
}

/**
 * CT-I05-6.2 (bug C2): the domain-compose preset is re-derived from the CURRENT session —
 * a cached ByeDpiPreset went stale after shade-promote and rewrote the session line back
 * to the old strategy. Pure: no prefs reads, JVM-testable.
 *
 * CT-I07-4.1 (INV9.11, defect D1): with no session yet (fresh install, proxy never started)
 * the caller-supplied fallback line composes the preset instead of refusing; a live session
 * always wins over the fallback.
 *
 * CT-I07-16.10 (INV9.13, CZ-10): an explicit live line from the switch owner (staged or
 * running) wins over both — the persisted session may be a stale last-good, and composing
 * domains over it silently cancelled the staged selection.
 */
internal fun presetForSession(session: SessionState?, fallbackLine: String? = null, liveLine: String? = null): ByeDpiPreset? {
    val current = liveLine?.let { SessionState(it, emptyList()) } ?: session ?: fallbackLine?.let { SessionState(it, emptyList()) } ?: return null
    return when (val result = SessionStateStore.materialize(current, ByedpiEngineClient.neutralDefaultArguments())) {
        is SessionMaterializeResult.Materialized -> result.preset
        is SessionMaterializeResult.Invalid -> null
    }
}
