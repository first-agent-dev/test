package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RankedStrategy
import io.github.firstagentdev.byezapret.RankingCommitResult
import io.github.firstagentdev.byezapret.RankingSnapshot
import io.github.firstagentdev.byezapret.RankingSnapshotStore
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyScore
import io.github.firstagentdev.byezapret.Workability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** In-memory [JsonPayloadPersistence] fake with injectable write failures. */
internal class MemoryPayloadPersistence : JsonPayloadPersistence {
    var payload: String? = null
    var failWrites = false

    override fun read(): String? = payload

    override fun write(rawJson: String): Boolean {
        if (failWrites) return false
        payload = rawJson
        return true
    }
}

/**
 * TEST-WSR-L2-02 (WS-R L2 step 2; contracts 6 and 8): snapshot round-trip is
 * fail-closed, the terminal commit is evidence-first (full log before payload),
 * the run-log sequence is capped, and every storage failure is typed — a failed
 * payload write keeps prior state intact and keeps the evidence log.
 */
class RankingSnapshotStoreTest {

    private fun tempDir(): File =
        Files.createTempDirectory("wsr-store-test").toFile()

    private fun ranked(id: String, score: Double, tier: Int = 0, workability: Workability = Workability.WORKING): RankedStrategy {
        val entry = StrategyPoolEntry(id, "name-$id", "-line-$id", "ws-r-fixture")
        return RankedStrategy(
            entry = entry,
            score = StrategyScore(
                strategyId = id,
                name = entry.name,
                validRounds = 6,
                candidatePasses = 5,
                neutralPasses = 0,
                passRate = 0.833,
                uplift = 0.833,
                passRateLower = 0.75,
                upliftLower = 0.75,
                score = score,
            ),
            workability = workability,
            tier = tier,
        )
    }

    private fun snapshot(createdAtMs: Long = 1234L): RankingSnapshot = RankingSnapshot(
        createdAtMs = createdAtMs,
        entries = listOf(
            ranked("s-b", 41.7, tier = 1, workability = Workability.UNCONFIRMED),
            ranked("s-a", 91.7),
        ),
    )

    @Test
    fun commitThenLoadRoundTripsTheRankedSnapshotAndWritesTheRunLog() {
        val persistence = MemoryPayloadPersistence()
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir, maxRunLogs = 3)

        val result = store.commit(snapshot(), "FULL LOG\nATTEMPT line")

        assertTrue("commit must be typed Committed", result is RankingCommitResult.Committed)
        assertEquals(snapshot(), store.load())
        val logFile = File(dir, "ws-r-run-1.log")
        assertTrue("the full run log must exist before the payload commit", logFile.isFile)
        assertEquals("FULL LOG\nATTEMPT line", logFile.readText(Charsets.UTF_8))
    }

    @Test
    fun corruptOrForeignSnapshotPayloadFailsClosedToNoSnapshot() {
        val persistence = MemoryPayloadPersistence()
        val store = RankingSnapshotStore(persistence, tempDir(), maxRunLogs = 3)

        persistence.payload = "{not-json"
        assertEquals(null, store.load())

        persistence.payload = "{\"wsrVersion\":99,\"entries\":[]}"
        assertEquals(null, store.load())
    }

    @Test
    fun runLogSequenceIsCappedAndOldestLogsAreDeleted() {
        val persistence = MemoryPayloadPersistence()
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir, maxRunLogs = 3)

        for (i in 1..5) {
            val result = store.commit(snapshot(createdAtMs = i.toLong()), "log-$i")
            assertTrue("commit $i must succeed", result is RankingCommitResult.Committed)
        }

        assertEquals(
            "only the newest maxRunLogs logs may remain",
            setOf("ws-r-run-3.log", "ws-r-run-4.log", "ws-r-run-5.log"),
            dir.list()!!.toSet(),
        )
        val next = store.commit(snapshot(createdAtMs = 6L), "log-6")
        assertTrue(next is RankingCommitResult.Committed)
        assertEquals(6, (next as RankingCommitResult.Committed).logSeq)
        assertEquals(
            setOf("ws-r-run-4.log", "ws-r-run-5.log", "ws-r-run-6.log"),
            dir.list()!!.toSet(),
        )
    }

    @Test
    fun commitIsTypedFailedWhenTheLogDirectoryIsUnavailable() {
        val persistence = MemoryPayloadPersistence()
        val notADirectory = File(tempDir(), "plain-file")
        notADirectory.writeText("x")
        val store = RankingSnapshotStore(persistence, notADirectory, maxRunLogs = 3)

        val result = store.commit(snapshot(), "log")

        assertTrue("an unwritable log dir must surface as typed Failed", result is RankingCommitResult.Failed)
        assertEquals(null, store.load())
    }

    @Test
    fun failedPayloadWriteKeepsPriorStateIntactAndKeepsTheEvidenceLog() {
        val persistence = MemoryPayloadPersistence()
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir, maxRunLogs = 3)

        assertTrue(store.commit(snapshot(createdAtMs = 1L), "log-a") is RankingCommitResult.Committed)
        persistence.failWrites = true

        val result = store.commit(snapshot(createdAtMs = 2L), "log-b")

        assertTrue("a failed payload write must be typed Failed", result is RankingCommitResult.Failed)
        assertEquals("prior committed state must stay intact", snapshot(createdAtMs = 1L), store.load())
        val evidenceLog = File(dir, "ws-r-run-2.log")
        assertTrue("the evidence log of the real run must be kept", evidenceLog.isFile)
        assertEquals("log-b", evidenceLog.readText(Charsets.UTF_8))
    }
}
