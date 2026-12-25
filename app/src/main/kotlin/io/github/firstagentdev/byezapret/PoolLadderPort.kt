package io.github.firstagentdev.byezapret

/**
 * Production [LadderPort] (CT-I05-3.2/6.4, STEP-I05-3.2/6.3; Q61 + Phase C):
 * «Следующая стратегия» over the list given by [entriesProvider]: in production the
 * [NextShortlist] cut of the combined user list, so "Next" walks five strategies while
 * the app keeps the whole list for manual choice. The provider is re-read on every
 * switch so runtime list edits are visible; the next target steps forward (wrapping) from the active
 * index — or from the **RunJournal-derived position** (last READY catalog line
 * of the current profile → index + 1; no derivation → pool[0]) when the active
 * line is a user import — with a bounded step-time skip over candidates that
 * are excluded in the current switch, conflict with the active blocked scope
 * (white-SNI, CT-I05-3.4), or fail to materialize. An empty list yields a
 * null target. The strategy of the current [Proposal] goes before all of them (CT-I07-3.4).
 */
internal class PoolLadderPort(
    private val sessionState: SessionStatePort,
    private val scopeProvider: () -> RuntimeScope,
    private val networkProvider: () -> NetworkType,
    private val journal: RunJournal,
    private val neutralArguments: List<String>,
    private val engineRevision: String,
    private val entriesProvider: () -> List<StrategyPoolEntry> = { StrategyPool.entries },
    private val proposed: () -> StrategyPoolEntry? = { null },
) : LadderPort {

    private fun profileKey() = PoolProfileKey(
        networkType = networkProvider(),
        activeDomainSetHash = scopeProvider().activeDomainSetHash,
        engineRevision = engineRevision,
    )

    /** Phase C derivation: (next index, next line) from the journal; (0, null) = fresh. */
    private fun derivedPosition(catalog: List<StrategyPoolEntry>): Pair<Int, String?> {
        val readyLine = journal.lastReadyCatalogLine(profileKey(), catalog) ?: return 0 to null
        val readyIndex = catalog.indexOfFirst { entry -> entry.sourceLine == readyLine }
        if (readyIndex < 0) return 0 to null
        val next = (readyIndex + 1) % catalog.size
        return next to catalog[next].sourceLine
    }

    override fun nextTarget(excluded: List<String>): SwitchTarget? {
        val entries = entriesProvider()
        if (entries.isEmpty()) return null
        val active = sessionState.current()
        val activeIndex = DpiStrategyLadder.poolIndexFor(active?.strategyLine.orEmpty(), entries)
        val (cursor, cursorLine) = if (activeIndex == null) derivedPosition(entries) else 0 to null
        val first = DpiStrategyLadder.nextTarget(activeIndex, cursor, entries, cursorLine)
        val walk = entries.indices.map { DpiStrategyLadder.lineAt((first + it) % entries.size, entries) }
        // CT-I07-16.6 (INV13.13, CZ-07): the active line is never a candidate — neither via the
        // proposal nor by walking the whole pool back onto it.
        val activeLine = active?.strategyLine
        for (line in listOfNotNull(proposed()?.sourceLine) + walk) {
            if (line == activeLine) continue
            val conflicted = DpiStrategyLadder.whiteSniConflict(line, scopeProvider())
            if (line !in excluded && !conflicted) {
                val state = SessionState(line, active?.hostlistDomains ?: emptyList())
                when (val materialized = SessionStateStore.materialize(state, neutralArguments)) {
                    is SessionMaterializeResult.Materialized ->
                        return SwitchTarget(materialized.argv, materialized.label, state)
                    is SessionMaterializeResult.Invalid -> Unit // skip: unmaterializable
                }
            }
        }
        return null
    }
}
