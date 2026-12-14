package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunJournal
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RunResult
import io.github.firstagentdev.byezapret.STRATEGY_ID_CUSTOM
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.strategyHashOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I05-6.4 / TEST-I05-6.4 (STEP-I05-6.3 Phase C): append-only RunJournal —
 * bounded ring, profile-keyed derivation from the last READY catalog line,
 * identity resolved at write, fail-closed corruption handling.
 */
class RunJournalTest {

    private class FakePersistence(
        var payload: String? = null,
        var failWrites: Boolean = false,
    ) : JsonPayloadPersistence {
        override fun read(): String? = payload

        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            payload = rawJson
            return true
        }
    }

    private val profile = PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test")
    private val otherProfile = PoolProfileKey(NetworkType.CELLULAR, "scope-hash", "rev-test")

    private val catalog = listOf(
        StrategyPoolEntry(id = "pool-01", name = "One", sourceLine = "-d1 -s1+s", provenance = "test"),
        StrategyPoolEntry(id = "pool-02", name = "Two", sourceLine = "-d3 -s3+s", provenance = "test"),
    )

    private fun record(
        journal: RunJournal,
        runId: Long,
        line: String,
        profileKey: PoolProfileKey = profile,
        result: RunResult = RunResult.READY,
    ) = journal.record(runId = runId, line = line, profileKey = profileKey, startedAt = runId * 10, result = result)

    @Test
    fun journalAppendsAndDerivesLastReadyCatalogLine() {
        val journal = RunJournal(FakePersistence())
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s"))
        assertEquals("-d1 -s1+s", journal.lastReadyCatalogLine(profile, catalog))
        val entry = journal.entries().single()
        assertEquals(1L, entry.runId)
        assertEquals(10L, entry.startedAt)
        assertTrue("endedAt >= startedAt", entry.endedAt >= entry.startedAt)
        assertEquals(RunResult.READY, entry.result)
        assertEquals(profile, entry.profileKey)
        assertEquals(STRATEGY_ID_CUSTOM, entry.strategyId)
        assertEquals(strategyHashOf("-d1 -s1+s"), entry.strategyHash)
    }

    @Test
    fun derivationMatchesCurrentProfileOnly() {
        val journal = RunJournal(FakePersistence())
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s", profileKey = otherProfile))
        assertNull("foreign profile must not leak into derivation", journal.lastReadyCatalogLine(profile, catalog))
        assertEquals("-d1 -s1+s", journal.lastReadyCatalogLine(otherProfile, catalog))
    }

    @Test
    fun derivationSkipsFailedResultsAndLinesOutsideCatalog() {
        val journal = RunJournal(FakePersistence())
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s"))
        assertTrue(record(journal, runId = 2, line = "-d3 -s3+s", result = RunResult.FAILED))
        assertTrue(record(journal, runId = 3, line = "-custom -imported"))
        assertEquals(
            "FAILED results and non-catalog lines never derive position",
            "-d1 -s1+s",
            journal.lastReadyCatalogLine(profile, catalog),
        )
    }

    @Test
    fun journalEvictsOldestBeyondBound() {
        val journal = RunJournal(FakePersistence())
        val total = RunJournal.MAX_ENTRIES + 5
        for (runId in 1..total) {
            assertTrue(record(journal, runId = runId.toLong(), line = "-d1 -s1+s"))
        }
        val entries = journal.entries()
        assertEquals(RunJournal.MAX_ENTRIES, entries.size)
        assertEquals("oldest entries evicted first", 6L, entries.first().runId)
        assertEquals(total.toLong(), entries.last().runId)
    }

    @Test
    fun corruptPayloadFailsClosedAndAppendRecovers() {
        val persistence = FakePersistence(payload = "{ not json")
        val journal = RunJournal(persistence)
        assertTrue(journal.entries().isEmpty())
        assertNull(journal.lastReadyCatalogLine(profile, catalog))
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s"))
        assertEquals(1, journal.entries().size)
        assertEquals("-d1 -s1+s", journal.lastReadyCatalogLine(profile, catalog))
    }

    @Test
    fun identityResolvedFromCatalogAtWriteWithCustomFallback() {
        val journal = RunJournal(
            FakePersistence(),
            strategyIdOf = { line -> if (line == "-d1 -s1+s") "pool-01" else STRATEGY_ID_CUSTOM },
        )
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s"))
        assertTrue(record(journal, runId = 2, line = "-d3 -s3+s"))
        val entries = journal.entries()
        assertEquals("pool-01", entries[0].strategyId)
        assertEquals(STRATEGY_ID_CUSTOM, entries[1].strategyId)
    }

    @Test
    fun writeFailureReturnsFalseAndKeepsEntries() {
        val persistence = FakePersistence()
        val journal = RunJournal(persistence)
        assertTrue(record(journal, runId = 1, line = "-d1 -s1+s"))
        persistence.failWrites = true
        assertFalse("commit-checked write must report failure", record(journal, runId = 2, line = "-d3 -s3+s"))
        persistence.failWrites = false
        assertEquals("failed write must not clobber committed entries", 1, journal.entries().size)
        assertEquals("-d1 -s1+s", journal.entries().single().line)
    }
}
