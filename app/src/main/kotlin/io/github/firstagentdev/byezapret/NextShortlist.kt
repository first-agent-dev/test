package io.github.firstagentdev.byezapret

/** Everything "Next" knows. [checks] and [live] are about the selected services only. */
internal class NextFacts(
    val votes: List<FeedbackRecord>,
    val network: NetworkType,
    val nowMs: Long,
    val checks: List<StrategyCheck> = emptyList(),
    val live: LiveReport = LiveReport(),
) {
    /** As the journal and the checks write it. */
    val networkName: String = network.name.lowercase()
}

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
 * The user's own connections know better than a check (CT-I07-3.6): what has served him goes before
 * what has only passed, and what has not is as good as refused until a later check says otherwise.
 */
internal object NextShortlist {
    const val SIZE = 5

    /** With fewer "Next" would have nowhere to go. */
    private const val ENOUGH = 2

    /** The user's own connections were answered: better than any verdict of a check. */
    private val SERVED = Verdict.WORKS.rank + 1

    /** DPI rules change: an old vote must neither ban nor promote a strategy for good. Starting value. */
    const val VOTE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun pick(entries: List<StrategyPoolEntry>, facts: NextFacts): List<StrategyPoolEntry> {
        val ranks = Ranks(facts)
        val ordered = ordered(entries, ranks)
        val worthTrying = ordered.filter { ranks.vote(it) > 0 || !ranks.failsSomewhere(it) }
        return (if (worthTrying.size >= ENOUGH) worthTrying else ordered).take(SIZE)
    }

    /**
     * The lines serving one service, in the usual global order (walking skeleton, seam 9 —
     * 2026-12-25): votes, then the worst-service check (maximin), then the sum over services,
     * then the worst answer time, then place in method. What this adds is only the separation:
     * [replacement] and [pick] lay their cross-service safety filter on top of this list, while
     * per-service application (B-full) will take it without the filter. Order today is unchanged.
     */
    fun rankedFor(service: String, entries: List<StrategyPoolEntry>, facts: NextFacts): List<StrategyPoolEntry> =
        rankedFor(service, entries, Ranks(facts))

    private fun rankedFor(service: String, entries: List<StrategyPoolEntry>, ranks: Ranks): List<StrategyPoolEntry> =
        ordered(entries, ranks).filter { ranks.serves(it, service) }

    /** The whole list in the same order: a check goes through it from the most promising line on. */
    fun ordered(entries: List<StrategyPoolEntry>, facts: NextFacts): List<StrategyPoolEntry> = ordered(entries, Ranks(facts))

    /** CT-I07-3.4: the best line that is known to serve [service], breaks no other one, and was not refused by the user. */
    fun replacement(service: String, entries: List<StrategyPoolEntry>, facts: NextFacts, excludeHash: String? = null): StrategyPoolEntry? {
        val ranks = Ranks(facts)
        // CT-I07-16.5 (INV13.13, CZ-06): the excluded (active) line is never its own replacement.
        return rankedFor(service, entries, ranks).firstOrNull {
            (excludeHash == null || strategyHashOf(it.sourceLine) != excludeHash) && !ranks.failsSomewhere(it) && ranks.vote(it) >= 0
        }
    }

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

    /** What is known about one strategy and one service. */
    private class Known(val service: String, val rank: Int, val ms: Long)

    private class Ranks(facts: NextFacts) {
        // CT-I07-16.8 (INV13.4, CZ-08): a future-stamped vote is inert until its time comes.
        private val balance = facts.votes
            .filter { it.networkType == facts.network && it.timestamp <= facts.nowMs && facts.nowMs - it.timestamp <= VOTE_TTL_MS }
            .groupBy { it.strategyHash }
            .mapValues { (_, own) -> own.sumOf { vote -> (if (vote.vote == FeedbackVote.CONFIRMED) 1 else -1).toInt() } }
        private val known: Map<String, List<Known>> = run {
            val checked = facts.checks.filter { it.network == facts.networkName && it.verdict != Verdict.UNCLEAR }.associateBy { it.line to it.service }
            val used = facts.live.results.filter { it.network == facts.networkName }.associateBy { it.line to it.service }
            (checked.keys + used.keys).groupBy({ it.first }) { key ->
                val check = checked[key]
                val own = used[key]
                when {
                    own?.works == true -> Known(key.second, SERVED, own.ms ?: 0)
                    check != null && (own == null || check.time > own.time) -> Known(key.second, check.verdict.rank, check.ms ?: 0)
                    else -> Known(key.second, Verdict.FAILS.rank, 0)
                }
            }
        }
        private val worst = known.mapValues { (_, own) -> own.minOf { it.rank } to own.maxOf { CheckRun.bucket(it.ms) } }

        fun vote(entry: StrategyPoolEntry): Int = (balance[strategyHashOf(entry.sourceLine)] ?: 0).coerceIn(-1, 1)

        /** Rank of the verdict and the time to the first answer, both of the worst service. */
        fun check(entry: StrategyPoolEntry): Pair<Int, Long> = worst[strategyHashOf(entry.sourceLine)] ?: (Verdict.UNCLEAR.rank to 0L)

        fun failsSomewhere(entry: StrategyPoolEntry): Boolean = check(entry).first == Verdict.FAILS.rank

        fun serves(entry: StrategyPoolEntry, service: String): Boolean =
            known[strategyHashOf(entry.sourceLine)].orEmpty().any { it.service == service && it.rank >= Verdict.WORKS.rank }

        /** Between lines that all fail somewhere: the one that opens more. */
        fun allServices(entry: StrategyPoolEntry): Int = known[strategyHashOf(entry.sourceLine)].orEmpty().sumOf { it.rank }
    }
}
