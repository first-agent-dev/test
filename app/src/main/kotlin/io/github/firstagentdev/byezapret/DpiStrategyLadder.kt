package io.github.firstagentdev.byezapret

/**
 * CT-I05-3.2 pure stepping semantics for the auto-pick ladder over
 * [StrategyPool.entries], plus the step-time white-SNI conflict re-check
 * against the active blocked [RuntimeScope] (CT-I05-3.4). Stateless: profile
 * cursor persistence lives in [StrategyPoolStore], switch orchestration in
 * EngineOrchestrator.
 */
internal object DpiStrategyLadder {
    val poolSize: Int
        get() = StrategyPool.entries.size

    fun lineAt(index: Int): String = StrategyPool.entries[index].sourceLine

    /** Exact line match against the pool; `null` for a user-imported custom line. */
    fun poolIndexFor(line: String): Int? =
        StrategyPool.entries.indexOfFirst { entry -> entry.sourceLine == line }
            .takeIf { index -> index >= 0 }

    /**
     * Next step target: forward (+1, wrapping) from the active pool index;
     * an active strategy outside the pool steps to the persisted cursor
     * (default pool[0]).
     */
    fun nextTarget(activeIndex: Int?, persistedCursor: Int): Int =
        if (activeIndex != null) {
            (activeIndex + 1) % poolSize
        } else {
            persistedCursor.coerceIn(0, (poolSize - 1).coerceAtLeast(0))
        }

    /** Cursor persisted after a successful step to [target] (wraps). */
    fun cursorAfter(target: Int): Int = (target + 1) % poolSize

    /**
     * Step-time re-validation (CT-I05-3.4): a literal white-SNI host that the
     * active blocked scope covers (exact or suffix) must never be injected —
     * the preset is skipped with a visible notice at step time, never at
     * import time (scope is state-dependent). Invalid lines return `false`
     * here; line validity itself is [ByedpiCliImporter]'s contract.
     */
    fun whiteSniConflict(line: String, scope: RuntimeScope): Boolean {
        if (scope.effectiveDomains.isEmpty()) return false
        val result = ByedpiCliImporter.parse(line)
        if (result !is ImportResult.Accepted) return false
        val whiteHosts = result.preset.groups
            .flatMap { group -> group.operations }
            .filterIsInstance<ByeDpiOperation.FakeSniLiteral>()
            .map { literal -> literal.host }
        return whiteHosts.any { host ->
            scope.effectiveDomains.any { blocked ->
                host == blocked || host.endsWith(".$blocked")
            }
        }
    }
}
