package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.NextShortlist
import io.github.firstagentdev.byezapret.StrategyMethod
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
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
        NextShortlist.pick(list, votes.toList(), NetworkType.CELLULAR, now).map { it.id }

    @Test
    fun withoutVotesItIsTheTopOfTheMainList() {
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), pick())
    }

    /** CT-I07-2.6 (INV12): the list is grouped by method, but five lines of one method would fail together. */
    @Test
    fun withoutVotesItTakesTheBestLineOfEachMethodFirst() {
        val standard = StrategyPool.entries.groupBy { StrategyPool.methodOf(it.sourceLine) }
        val five = NextShortlist.pick(StrategyPool.entries, emptyList(), NetworkType.CELLULAR, now)
        assertEquals(standard.values.map { it.first() }.take(NextShortlist.SIZE), five)
        val two = standard.values.take(2).flatten()
        val fromTwo = NextShortlist.pick(two, emptyList(), NetworkType.CELLULAR, now)
        assertEquals("then the second lines", standard.values.take(2).flatMap { it.take(2) }.toSet(), fromTwo.take(4).toSet())

        // The user's own lines are not one method: each keeps its place.
        val own = list.take(3)
        assertEquals(List(3) { StrategyMethod.OWN }, own.map { StrategyPool.methodOf(it.sourceLine) })
        assertEquals(own, NextShortlist.pick(own + StrategyPool.entries, emptyList(), NetworkType.CELLULAR, now).take(3))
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

    @Test
    fun everythingRejectedStillGivesFive() {
        val all = list.map { vote(it.sourceLine, FeedbackVote.REJECTED) }.toTypedArray()
        assertEquals(5, pick(*all).size)
        assertEquals(emptyList<StrategyPoolEntry>(), NextShortlist.pick(emptyList(), emptyList(), NetworkType.WIFI, now))
    }
}
