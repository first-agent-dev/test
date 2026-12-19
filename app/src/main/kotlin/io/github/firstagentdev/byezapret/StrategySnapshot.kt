package io.github.firstagentdev.byezapret

/**
 * Q67 / CT-I05-6.1: one immutable presentation snapshot — every strategy-bearing
 * view renders from this single value; callers supply one owner projection plus the
 * catalog/editable hostlist inputs, never synthesize an independent running identity.
 *
 * Inputs are explicit and Android-free: selected strategy and its hostlist from one
 * `DpiUiState` projection, runId only when that same strategy has verified running
 * attribution (otherwise zero), and catalog from the shared user-list SSOT.
 */
internal data class StrategySnapshot(
    /** Active strategy line (run/display truth); null = no strategy selected. */
    val line: String?,
    /** Hostlist paired with the owner-selected strategy, as display text. */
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
    /** List rows in catalog order — one numbering for list AND shade anchor (D1). */
    val rows: List<StrategyPoolUi.Row>
        get() = StrategyPoolUi.rowsFrom(catalog)

    /** 1-based catalog position of [line]; null when no line or line not in catalog. */
    val activeNumber: Int?
        get() = StrategyPoolUi.activeRow(catalog, line)?.plus(1)

    /** Catalog entry id for vote provenance (CT-I05-6.3); null = caller falls back to custom. */
    val entryId: String?
        get() = catalog.firstOrNull { it.sourceLine == line }?.id

    companion object {
        /** Single owner-projection builder (Q67): line/hostlist/run identity cannot drift across surfaces. */
        fun verifiedRunId(state: DpiUiState): Long = state.activeRunId.takeIf {
            state.attributionStatus == AttributionStatus.VERIFIED && state.stableRunId == it
        } ?: 0L

        fun capture(state: DpiUiState, catalog: List<StrategyPoolEntry>): StrategySnapshot {
            val runId = verifiedRunId(state)
            return capture(
                line = state.activeStrategy.line,
                hostlistText = state.selectedHostlistDomains?.joinToString("\n").orEmpty(),
                label = state.activeStrategy.label,
                arguments = state.activeStrategy.arguments,
                runId = runId,
                catalog = catalog,
            )
        }

        /** Explicit-input seam retained for pure catalog/format tests. */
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
            arguments,
            runId,
            catalog,
        )
    }
}

/**
 * CT-I05-6.2 (bug C2): the domain-compose preset is re-derived from the CURRENT session —
 * a cached ByeDpiPreset went stale after shade-promote and rewrote the session line back
 * to the old strategy. Pure: no prefs reads, JVM-testable.
 */
internal fun presetForSession(session: SessionState?): ByeDpiPreset? {
    val current = session ?: return null
    return when (val result = SessionStateStore.materialize(current, ByedpiEngineClient.neutralDefaultArguments())) {
        is SessionMaterializeResult.Materialized -> result.preset
        is SessionMaterializeResult.Invalid -> null
    }
}
