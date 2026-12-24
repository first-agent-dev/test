package io.github.firstagentdev.byezapret

/**
 * CT-I06-6.2 (INV13): the strategies the shade button "Next" walks through. The main
 * list stays available for manual selection in the app.
 *
 * Order today: fresh 👍 on this network, then unrated, then 👎. A rejected strategy
 * therefore gives its place to the next one. Among equals the first line of every method
 * goes before the second lines (CT-I07-2.6): lines of one method tend to fail together.
 * Between the votes and that order stand the checks (CT-I07-3.3): what works goes first, the
 * faster one before the slower one, and what a check has refused is left out while there is
 * something else to walk to. A strategy is as good as it is for the worst of the services.
 */
internal object NextShortlist {
    const val SIZE = 5

    /** With fewer "Next" would have nowhere to go. */
    private const val ENOUGH = 2

    /** DPI rules change: an old vote must neither ban nor promote a strategy for good. Starting value. */
    const val VOTE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun pick(
        entries: List<StrategyPoolEntry>,
        votes: List<FeedbackRecord>,
        network: NetworkType,
        nowMs: Long,
        checks: List<StrategyCheck> = emptyList(),
    ): List<StrategyPoolEntry> {
        val ranks = Ranks(votes, network, nowMs, checks)
        val ordered = ordered(entries, ranks)
        val worthTrying = ordered.filter { ranks.vote(it) > 0 || ranks.check(it).first != Verdict.FAILS.rank }
        return (if (worthTrying.size >= ENOUGH) worthTrying else ordered).take(SIZE)
    }

    /** The whole list in the same order: a check goes through it from the most promising line on. */
    fun ordered(
        entries: List<StrategyPoolEntry>,
        votes: List<FeedbackRecord>,
        network: NetworkType,
        nowMs: Long,
        checks: List<StrategyCheck>,
    ): List<StrategyPoolEntry> = ordered(entries, Ranks(votes, network, nowMs, checks))

    private fun ordered(entries: List<StrategyPoolEntry>, ranks: Ranks): List<StrategyPoolEntry> {
        val placeInMethod = entries.groupBy { StrategyPool.methodOf(it.sourceLine) }
            .flatMap { (method, own) ->
                own.mapIndexed { place, entry -> entry to if (method == StrategyMethod.OWN) 0 else place }
            }
            .toMap()
        return entries.sortedWith(
            compareByDescending(ranks::vote)
                .thenByDescending { ranks.check(it).first }
                .thenByDescending(ranks::allServices)
                .thenBy { ranks.check(it).second }
                .thenBy { placeInMethod.getValue(it) },
        )
    }

    private class Ranks(votes: List<FeedbackRecord>, network: NetworkType, nowMs: Long, checks: List<StrategyCheck>) {
        private val balance = votes
            .filter { it.networkType == network && nowMs - it.timestamp <= VOTE_TTL_MS }
            .groupBy { it.strategyHash }
            .mapValues { (_, own) -> own.sumOf { vote -> (if (vote.vote == FeedbackVote.CONFIRMED) 1 else -1).toInt() } }
        private val known = checks
            .filter { it.network == network.name.lowercase() && it.verdict != Verdict.UNCLEAR }
            .groupBy { it.line }
        private val checked = known.mapValues { (_, own) -> own.minOf { it.verdict.rank } to own.maxOf { CheckRun.bucket(it.ms ?: 0) } }

        fun vote(entry: StrategyPoolEntry): Int = (balance[strategyHashOf(entry.sourceLine)] ?: 0).coerceIn(-1, 1)

        /** Rank of the verdict and the time to the first answer, both of the worst service. */
        fun check(entry: StrategyPoolEntry): Pair<Int, Long> = checked[strategyHashOf(entry.sourceLine)] ?: (Verdict.UNCLEAR.rank to 0L)

        /** Between lines that all fail somewhere: the one that opens more. */
        fun allServices(entry: StrategyPoolEntry): Int = known[strategyHashOf(entry.sourceLine)].orEmpty().sumOf { it.verdict.rank }
    }
}
