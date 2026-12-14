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

    fun lineAt(index: Int, entries: List<StrategyPoolEntry> = StrategyPool.entries): String =
        entries[index].sourceLine

    /** Exact line match against the pool; `null` for a user-imported custom line. */
    fun poolIndexFor(line: String, entries: List<StrategyPoolEntry> = StrategyPool.entries): Int? =
        entries.indexOfFirst { entry -> entry.sourceLine == line }
            .takeIf { index -> index >= 0 }

    /**
     * Next step target: forward (+1, wrapping) from the active pool index;
     * an active strategy outside the list resumes at the persisted
     * **line-keyed cursor** (`cursorLine` — reorder/delete safe, Q61), falling
     * back to the legacy Int cursor when the line is absent or the state is
     * pre-migration (default pool[0]). [entries] lets the production port step
     * over the same combined list it persists (default = the global pool).
     */
    fun nextTarget(
        activeIndex: Int?,
        persistedCursor: Int,
        entries: List<StrategyPoolEntry> = StrategyPool.entries,
        persistedCursorLine: String? = null,
    ): Int =
        if (activeIndex != null) {
            (activeIndex + 1) % entries.size
        } else {
            val lineIndex = persistedCursorLine?.let { line ->
                entries.indexOfFirst { entry -> entry.sourceLine == line }
                    .takeIf { index -> index >= 0 }
            }
            lineIndex ?: persistedCursor.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
        }

    /** Cursor persisted after a successful step to [target] (wraps). */
    fun cursorAfter(target: Int, entries: List<StrategyPoolEntry> = StrategyPool.entries): Int =
        (target + 1) % entries.size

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
