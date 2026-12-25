package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DpiFeedbackStore
import io.github.firstagentdev.byezapret.FeedbackHistoryLog
import io.github.firstagentdev.byezapret.FeedbackPersistence
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.feedbackRecordFor
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I06-6.3 (INV13): every accepted vote is one line of the shareable history; votes are never rewritten. */
class FeedbackHistoryLogTest {
    private class FakePersistence(var fail: Boolean = false) : FeedbackPersistence {
        private var raw: String? = null
        override fun read(): String? = raw
        override fun write(rawJson: String): Boolean {
            if (!fail) raw = rawJson
            return !fail
        }
    }

    private val dir: File = Files.createTempDirectory("feedback-history").toFile()
    private val file = File(dir, "sub/history.tsv")
    private val line = "-o1 -r-6+se -s3+s"

    // CT-I07-17.3 (H-06): these tests assert post-prune state, so they inject a direct executor;
    // the off-caller-thread queueing contract itself is proven by pruneRunsOffTheCallerThread.
    private fun log(maxBytes: Long = FeedbackHistoryLog.MAX_BYTES) =
        FeedbackHistoryLog(file, ZoneId.of("Europe/Moscow"), maxBytes) { it.run() }

    private fun record(vote: FeedbackVote, second: Long = 0, group: String = "youtube") = feedbackRecordFor(
        sessionRunId = 7L,
        timestamp = Instant.parse("2026-12-23T18:40:00Z").toEpochMilli() + second * 1000,
        strategyLine = line,
        entryId = "pool-11",
        group = group,
        vote = vote,
        networkType = NetworkType.CELLULAR,
        activeDomainSetHash = "scope",
        engineRevision = "rev",
    )

    private fun rows() = log().text().orEmpty().lines().filter { it.isNotBlank() }.drop(1).map { it.split("\t") }

    @Test
    fun eachTapIsOneLineWithTimeNetworkGroupStrategyAndVote() {
        val store = DpiFeedbackStore(FakePersistence())
        assertNull("no votes yet: nothing to share", log().text())
        assertTrue(log().accept(store, record(FeedbackVote.CONFIRMED), line).historySaved)
        assertTrue(log().accept(store, record(FeedbackVote.REJECTED, 60), line).historySaved)
        assertTrue(log().accept(store, record(FeedbackVote.REJECTED, 120), line).historySaved)
        assertEquals(
            listOf(
                listOf("2026-12-23 21:40:00 +03:00", "LTE", "youtube", "pool-11", line, "👍"),
                listOf("2026-12-23 21:41:00 +03:00", "LTE", "youtube", "pool-11", line, "👎"),
                listOf("2026-12-23 21:42:00 +03:00", "LTE", "youtube", "pool-11", line, "снята"),
            ),
            rows(),
        )
    }

    /** CT-I07-3.4: an offer is not a vote, but the two must be comparable. */
    @Test
    fun whatTheShadeOffersStandsNextToTheVotes() {
        val offered = StrategyPool.entries.first { it.id == "pool-11" }
        assertTrue(log().proposed(record(FeedbackVote.CONFIRMED).timestamp, NetworkType.CELLULAR, "youtube", offered))
        assertEquals(listOf(listOf("2026-12-23 21:40:00 +03:00", "LTE", "youtube", "pool-11", line, "предложена")), rows())
    }

    @Test
    fun voteThatWasNotSavedIsNotInTheHistory() {
        val result = log().accept(DpiFeedbackStore(FakePersistence(fail = true)), record(FeedbackVote.CONFIRMED), line)
        assertFalse(result.vote.persisted)
        assertFalse(result.historySaved)
        assertNull(log().text())
    }

    @Test
    fun historyFailureIsReportedAndTheVoteStays() {
        file.mkdirs() // a directory in place of the file: writing must fail
        val store = DpiFeedbackStore(FakePersistence())
        val result = log().accept(store, record(FeedbackVote.CONFIRMED), line)
        assertTrue(result.vote.persisted)
        assertFalse(result.historySaved)
    }

    @Test
    fun oversizedHistoryKeepsTheNewestWholeLines() {
        val store = DpiFeedbackStore(FakePersistence())
        repeat(200) { log(4_000).accept(store, record(FeedbackVote.CONFIRMED, it.toLong(), "g$it"), line) }
        assertTrue("size ${file.length()}", file.length() <= 4_000)
        assertEquals("g199", rows().last()[2])
        assertTrue(rows().all { it.size == 6 })
        assertTrue("header survives", log().text().orEmpty().startsWith("время\t"))
    }
    /**
     * CT-I07-17.3 (INV14.4, hardening H-06): pruning is queued on the executor, not run on the
     * caller's thread — a vote tap must not pay for reading and rewriting the whole history file.
     */
    @Test
    fun pruneRunsOffTheCallerThread() {
        val queued = mutableListOf<Runnable>()
        val capturing = FeedbackHistoryLog(file, ZoneId.of("Europe/Moscow"), maxBytes = 200) { queued += it }
        val store = DpiFeedbackStore(FakePersistence())
        capturing.accept(store, record(FeedbackVote.CONFIRMED, second = 1), line)
        capturing.accept(store, record(FeedbackVote.CONFIRMED, second = 2), line)
        capturing.accept(store, record(FeedbackVote.CONFIRMED, second = 3), line)
        assertTrue("prune must be queued, not run inline", queued.isNotEmpty())
        assertTrue("the file is still over the limit before the queued prune runs", file.length() > 200)
        queued.forEach { it.run() }
        assertTrue("after the queued prune the file fits again", file.length() <= 200)
    }

}
