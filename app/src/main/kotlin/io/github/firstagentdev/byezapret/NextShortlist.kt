package io.github.firstagentdev.byezapret

/**
 * CT-I06-6.2 (INV13): the strategies the shade button "Next" walks through. The main
 * list stays available for manual selection in the app.
 *
 * Order today: fresh 👍 on this network, then unrated, then 👎. A rejected strategy
 * therefore gives its place to the next one. Among equals the first line of every method
 * goes before the second lines (CT-I07-2.6): lines of one method tend to fail together.
 * Lab results will replace this order for unrated strategies (CT-I07-3.3).
 */
internal object NextShortlist {
    const val SIZE = 5

    /** DPI rules change: an old vote must neither ban nor promote a strategy for good. Starting value. */
    const val VOTE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun pick(
        entries: List<StrategyPoolEntry>,
        votes: List<FeedbackRecord>,
        network: NetworkType,
        nowMs: Long,
    ): List<StrategyPoolEntry> {
        val balance = votes
            .filter { it.networkType == network && nowMs - it.timestamp <= VOTE_TTL_MS }
            .groupBy { it.strategyHash }
            .mapValues { (_, own) -> own.sumOf { vote -> (if (vote.vote == FeedbackVote.CONFIRMED) 1 else -1).toInt() } }
        val placeInMethod = entries.groupBy { StrategyPool.methodOf(it.sourceLine) }
            .flatMap { (method, own) ->
                own.mapIndexed { place, entry -> entry to if (method == StrategyMethod.OWN) 0 else place }
            }
            .toMap()
        return entries
            .sortedWith(
                compareByDescending<StrategyPoolEntry> { (balance[strategyHashOf(it.sourceLine)] ?: 0).coerceIn(-1, 1) }
                    .thenBy { placeInMethod.getValue(it) },
            )
            .take(SIZE)
    }
}
