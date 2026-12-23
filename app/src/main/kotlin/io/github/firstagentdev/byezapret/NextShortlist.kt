package io.github.firstagentdev.byezapret

/**
 * CT-I06-6.2 (INV13): the strategies the shade button "Next" walks through. The main
 * list stays available for manual selection in the app.
 *
 * Order today: fresh 👍 on this network, then unrated in main-list order, then 👎.
 * A rejected strategy therefore gives its place to the next one from the main list.
 * Lab results will replace the main-list order for unrated strategies (CT-I06-9.3).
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
        return entries
            .sortedByDescending { entry -> (balance[strategyHashOf(entry.sourceLine)] ?: 0).coerceIn(-1, 1) }
            .take(SIZE)
    }
}
