package io.github.firstagentdev.byezapret

/**
 * Production [LadderPort] (CT-I05-3.2, STEP-I05-3.2; Q61 contract 2026-12-13):
 * «Следующая стратегия» over the **combined user list** ([UserStrategyListStore]
 * seeded with the pinned pool) — one list drives tap, the shade button and the
 * future auto-pick. The provider is re-read on every switch so runtime list
 * edits are visible; the next target steps forward (wrapping) from the active
 * index — or from the persisted **line-keyed cursor** (legacy Int cursor as
 * fallback) when the active line is a user import — with a bounded step-time
 * skip over candidates that are excluded in the current switch, conflict with
 * the active blocked scope (white-SNI, CT-I05-3.4), or fail to materialize.
 * Promotion advances both cursors and records the previous active state as
 * last-good (increment-05 (d) spec); a failed persistence write surfaces as
 * `false`. An empty list (user deleted every row) yields a null target.
 */
internal class PoolLadderPort(
    private val sessionState: SessionStatePort,
    private val scopeProvider: () -> RuntimeScope,
    private val networkProvider: () -> NetworkType,
    private val stepping: StrategyPoolStore,
    private val neutralArguments: List<String>,
    private val engineRevision: String,
    private val entriesProvider: () -> List<StrategyPoolEntry> = { StrategyPool.entries },
) : LadderPort {

    // MUTATION MB3: construction-time capture (stale after list edits).
    private val cachedEntries: List<StrategyPoolEntry> by lazy { entriesProvider() }

    private fun profileKey() = PoolProfileKey(
        networkType = networkProvider(),
        activeDomainSetHash = scopeProvider().activeDomainSetHash,
        engineRevision = engineRevision,
    )

    override fun nextTarget(excluded: List<String>): SwitchTarget? {
        val entries = cachedEntries
        if (entries.isEmpty()) return null
        val active = sessionState.current()
        val activeIndex = DpiStrategyLadder.poolIndexFor(active?.strategyLine.orEmpty(), entries)
        val steppingState = stepping.read(profileKey())
        var index = DpiStrategyLadder.nextTarget(
            activeIndex,
            steppingState.cursor,
            entries,
            steppingState.cursorLine,
        )
        repeat(entries.size) {
            val line = DpiStrategyLadder.lineAt(index, entries)
            val conflicted = DpiStrategyLadder.whiteSniConflict(line, scopeProvider())
            if (line !in excluded && !conflicted) {
                val state = SessionState(line, active?.hostlistDomains ?: emptyList())
                when (val materialized = SessionStateStore.materialize(state, neutralArguments)) {
                    is SessionMaterializeResult.Materialized ->
                        return SwitchTarget(materialized.argv, materialized.label, state)
                    is SessionMaterializeResult.Invalid -> Unit // skip: unmaterializable
                }
            }
            index = (index + 1) % entries.size
        }
        return null
    }

    override fun recordPromotion(previousState: SessionState?, target: SwitchTarget): Boolean {
        val entries = cachedEntries
        val targetIndex = DpiStrategyLadder.poolIndexFor(target.state.strategyLine, entries)
        val profile = profileKey()
        val current = stepping.read(profile)
        val nextIndex = targetIndex?.let { index -> DpiStrategyLadder.cursorAfter(index, entries) }
        val next = current.copy(
            cursor = nextIndex ?: current.cursor,
            cursorLine = nextIndex?.let { index -> entries.getOrNull(index)?.sourceLine }
                ?: current.cursorLine,
            lastGoodId = previousState?.let { previous ->
                DpiStrategyLadder.poolIndexFor(previous.strategyLine, entries)
                    ?.let { index -> entries[index].id }
                    ?: STRATEGY_ID_CUSTOM
            },
            lastGoodLine = previousState?.strategyLine,
        )
        return stepping.write(profile, next)
    }
}
