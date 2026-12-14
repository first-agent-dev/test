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
    /** List rows in catalog order — one numbering for list AND shade anchor (D1). */
    val rows: List<StrategyPoolUi.Row>
        get() = StrategyPoolUi.rowsFrom(catalog)

    /** 1-based catalog position of [line]; null when no line or line not in catalog. */
    val activeNumber: Int?
        get() = StrategyPoolUi.activeRow(StrategyPool.entries, line) // MUT M2: seed pool?.plus(1)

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
            arguments,
            runId,
            catalog,
        )
    }
}
