package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.LiveReport
import io.github.firstagentdev.byezapret.LiveResult
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.NextFacts
import io.github.firstagentdev.byezapret.NextShortlist
import io.github.firstagentdev.byezapret.StrategyCheck
import io.github.firstagentdev.byezapret.StrategyMethod
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Verdict
import io.github.firstagentdev.byezapret.strategyHashOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I06-6.2 (INV13): the five strategies behind "Next" follow the user's fresh votes on this network. */
class NextShortlistTest {
    private val list = (1..8).map { StrategyPoolEntry("s$it", "S$it", "-s$it", "test") }
    private val now = 100L * NextShortlist.VOTE_TTL_MS

    private fun vote(line: String, vote: FeedbackVote, group: String = "youtube", network: NetworkType = NetworkType.CELLULAR, age: Long = 1_000L) =
        FeedbackRecord(1L, now - age, group, vote, "id", strategyHashOf(line), network, "scope", "rev")

    private fun pick(vararg votes: FeedbackRecord) =
        NextShortlist.pick(list, NextFacts(votes.toList(), NetworkType.CELLULAR, now)).map { it.id }

    @Test
    fun withoutVotesItIsTheTopOfTheMainList() {
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), pick())
    }

    /** CT-I07-2.6 (INV12): the list is grouped by method, but five lines of one method would fail together. */
    @Test
    fun withoutVotesItTakesTheBestLineOfEachMethodFirst() {
        val standard = StrategyPool.entries.groupBy { StrategyPool.methodOf(it.sourceLine) }
        val five = NextShortlist.pick(StrategyPool.entries, NextFacts(emptyList(), NetworkType.CELLULAR, now))
        assertEquals(standard.values.map { it.first() }.take(NextShortlist.SIZE), five)
        val two = standard.values.take(2).flatten()
        val fromTwo = NextShortlist.pick(two, NextFacts(emptyList(), NetworkType.CELLULAR, now))
        assertEquals("then the second lines", standard.values.take(2).flatMap { it.take(2) }.toSet(), fromTwo.take(4).toSet())

        // The user's own lines are not one method: each keeps its place.
        val own = list.take(3)
        assertEquals(List(3) { StrategyMethod.OWN }, own.map { StrategyPool.methodOf(it.sourceLine) })
        assertEquals(own, NextShortlist.pick(own + StrategyPool.entries, NextFacts(emptyList(), NetworkType.CELLULAR, now)).take(3))
    }

    @Test
    fun rejectedLeavesAndConfirmedGoesFirst() {
        assertEquals(
            listOf("s7", "s2", "s3", "s4", "s5"),
            pick(vote("-s1", FeedbackVote.REJECTED), vote("-s7", FeedbackVote.CONFIRMED)),
        )
    }

    @Test
    fun votesOfAnotherNetworkAndStaleVotesDoNotCount() {
        assertEquals(
            listOf("s1", "s2", "s3", "s4", "s5"),
            pick(
                vote("-s1", FeedbackVote.REJECTED, network = NetworkType.WIFI),
                vote("-s2", FeedbackVote.REJECTED, age = NextShortlist.VOTE_TTL_MS + 1),
            ),
        )
    }

    @Test
    fun mixedGroupsAreSummed() {
        // s1 works for one service and fails for another: it keeps its place.
        assertEquals(
            listOf("s1", "s2", "s3", "s4", "s5"),
            pick(vote("-s1", FeedbackVote.CONFIRMED, "youtube"), vote("-s1", FeedbackVote.REJECTED, "discord")),
        )
    }

    private fun check(line: String, verdict: Verdict, ms: Long? = null, service: String = "youtube", network: String = "cellular") =
        StrategyCheck(network, service, "id", strategyHashOf(line), verdict, ms, now)

    /** CT-I07-3.3 (INV13.3). */
    @Test
    fun voteBeatsTheCheckAndTheFasterOfTheWorkingOnesGoesFirst() {
        val checks = listOf(
            check("-s1", Verdict.FAILS),
            check("-s2", Verdict.PASSED, 20),
            check("-s4", Verdict.WORKS, 390),
            check("-s5", Verdict.WORKS, 180),
            check("-s6", Verdict.WORKS, 110),
            check("-s7", Verdict.FAILS),
            check("-s3", Verdict.WORKS, 10, network = "wifi"),
        )
        fun pick(vararg votes: FeedbackRecord) = NextShortlist.pick(list, NextFacts(votes.toList(), NetworkType.CELLULAR, now, checks)).map { it.id }
        assertEquals("180 and 110 ms are the same", listOf("s5", "s6", "s4", "s2", "s3"), pick())
        assertEquals(
            "the user knows better than the check",
            listOf("s7", "s6", "s4", "s2", "s3"),
            pick(vote("-s7", FeedbackVote.CONFIRMED), vote("-s5", FeedbackVote.REJECTED)),
        )
    }

    @Test
    fun aStrategyIsAsGoodAsForItsWorstServiceAndTheRefusedOnesLeave() {
        val checks = listOf(
            check("-s1", Verdict.WORKS, 10), check("-s1", Verdict.FAILS, service = "instagram"),
            check("-s2", Verdict.WORKS, 10), check("-s2", Verdict.WORKS, 900, service = "instagram"),
            check("-s3", Verdict.WORKS, 300), check("-s3", Verdict.UNCLEAR, service = "instagram"),
        )
        val three = list.take(3)
        fun pick(entries: List<StrategyPoolEntry>) = NextShortlist.pick(entries, NextFacts(emptyList(), NetworkType.CELLULAR, now, checks)).map { it.id }
        assertEquals("s1 opens only one of two services", listOf("s2", "s3"), pick(three))
        assertEquals("but Next needs somewhere to go", listOf("s2", "s1"), pick(list.take(2)))
        val nobody = listOf(
            check("-s1", Verdict.FAILS), check("-s1", Verdict.FAILS, service = "instagram"),
            check("-s2", Verdict.FAILS), check("-s2", Verdict.WORKS, 10, service = "instagram"),
        )
        assertEquals(
            "nobody opens both: first the one that opens at least one",
            listOf("s2", "s1"),
            NextShortlist.pick(list.take(2), NextFacts(emptyList(), NetworkType.CELLULAR, now, nobody)).map { it.id },
        )
        assertEquals("a check goes through all of them, refused ones too", 3, NextShortlist.ordered(three, NextFacts(emptyList(), NetworkType.CELLULAR, now, checks)).size)
    }

    /** CT-I07-3.6 (INV13.3): the user's own connections say more than a check, his vote says more than both. */
    @Test
    fun liveTrafficGoesBeforeTheChecksAndAfterTheVotes() {
        fun live(line: String, works: Boolean, time: Long = now, ms: Long = 40, network: String = "cellular") =
            LiveResult(network, "youtube", strategyHashOf(line), works, 0, 9, ms, time)
        val checks = listOf(check("-s1", Verdict.WORKS, 10), check("-s2", Verdict.WORKS, 10), check("-s3", Verdict.FAILS), check("-s4", Verdict.WORKS, 10))
        val results = listOf(
            live("-s1", works = false), live("-s3", works = true, ms = 500), live("-s6", works = true),
            live("-s4", works = false, time = now - 1), live("-s2", works = false, network = "wifi"), live("-s7", works = false),
        )
        fun pick(vararg votes: FeedbackRecord) =
            NextShortlist.pick(list, NextFacts(votes.toList(), NetworkType.CELLULAR, now, checks, LiveReport(results = results))).map { it.id }
        // s1 and s7 failed the user; s4 did too, but a later check says it works.
        assertEquals(listOf("s6", "s3", "s2", "s4", "s5"), pick())
        assertEquals(listOf("s8", "s6", "s3", "s4", "s5"), pick(vote("-s8", FeedbackVote.CONFIRMED), vote("-s2", FeedbackVote.REJECTED)))
    }

    /**
     * Walking skeleton, seam 9 (2026-12-25): serving one service is ranked on its own, and the
     * cross-service safety filter is a separate step. s1 opens YouTube but fails Instagram: it
     * stays in the YouTube ranking (behind s2, whose worst service is better), while the global
     * replacement for YouTube must still skip it. Behavior of the shade is unchanged.
     */
    @Test
    fun perServiceRankingIgnoresTheOtherServicesButReplacementDoesNot() {
        val checks = listOf(
            check("-s1", Verdict.WORKS, 90), check("-s1", Verdict.FAILS, service = "instagram"),
            check("-s2", Verdict.WORKS, 300), check("-s2", Verdict.WORKS, 300, service = "instagram"),
        )
        val facts = NextFacts(emptyList(), NetworkType.CELLULAR, now, checks)
        assertEquals(
            "ranked for YouTube alone, the cross-service failure does not exclude s1 (order is the global one)",
            listOf("s2", "s1"),
            NextShortlist.rankedFor("youtube", list.take(2), facts).map { it.id },
        )
        assertEquals(
            "but the replacement must not break Instagram",
            "s2",
            NextShortlist.replacement("youtube", list.take(2), facts)?.id,
        )
        assertEquals(
            "and for Instagram only s2 serves at all",
            listOf("s2"),
            NextShortlist.rankedFor("instagram", list.take(2), facts).map { it.id },
        )
    }

    @Test
    fun everythingRejectedStillGivesFive() {
        val all = list.map { vote(it.sourceLine, FeedbackVote.REJECTED) }.toTypedArray()
        assertEquals(5, pick(*all).size)
        assertEquals(emptyList<StrategyPoolEntry>(), NextShortlist.pick(emptyList(), NextFacts(emptyList(), NetworkType.WIFI, now)))
    }
    /**
     * CT-I07-16.8 (INV13.4, adversarial CZ-08): a vote stamped in the future (device clock moved
     * forward) must not act now — and must not outlive the TTL simply by starting ahead of it.
     */
    @Test
    fun votesFromTheFutureDoNotCountYet() {
        assertEquals(
            "future vote is inert",
            pick(),
            pick(vote("-s8", FeedbackVote.CONFIRMED, age = -60_000L)),
        )
        assertEquals(
            "a vote whose time has come still counts",
            "s8",
            pick(vote("-s8", FeedbackVote.CONFIRMED, age = 60_000L)).first(),
        )
    }

}
