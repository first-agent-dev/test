package io.github.firstagentdev.byezapret

/**
 * Production [LadderPort] (CT-I05-3.2, STEP-I05-3.2): «Следующая стратегия»
 * over the audited pool. The next target steps forward (wrapping) from the
 * active pool index — or from the persisted profile cursor when the active
 * line is a user import — with a bounded step-time skip over candidates that
 * are excluded in the current switch, conflict with the active blocked scope
 * (white-SNI, CT-I05-3.4), or fail to materialize. Promotion advances the
 * profile cursor and records the previous active state as last-good
 * (increment-05 (d) spec); a failed persistence write surfaces as `false`.
 */
internal class PoolLadderPort(
    private val sessionState: SessionStatePort,
    private val scopeProvider: () -> RuntimeScope,
    private val networkProvider: () -> NetworkType,
    private val stepping: StrategyPoolStore,
    private val neutralArguments: List<String>,
    private val engineRevision: String,
    private val entries: List<StrategyPoolEntry> = StrategyPool.entries,
) : LadderPort {

    private fun profileKey() = PoolProfileKey(
        networkType = networkProvider(),
        activeDomainSetHash = scopeProvider().activeDomainSetHash,
        engineRevision = engineRevision,
    )

    override fun nextTarget(excluded: List<String>): SwitchTarget? {
        val active = sessionState.current()
        val activeIndex = DpiStrategyLadder.poolIndexFor(active?.strategyLine.orEmpty(), entries)
        val cursor = stepping.read(profileKey()).cursor
        var index = DpiStrategyLadder.nextTarget(activeIndex, cursor, entries)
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
        val targetIndex = DpiStrategyLadder.poolIndexFor(target.state.strategyLine, entries)
        val profile = profileKey()
        val current = stepping.read(profile)
        val next = current.copy(
            cursor = targetIndex?.let { index -> DpiStrategyLadder.cursorAfter(index, entries) }
                ?: current.cursor,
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
