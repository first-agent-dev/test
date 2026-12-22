package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RankingCommitResult
import io.github.firstagentdev.byezapret.RankingSnapshot
import io.github.firstagentdev.byezapret.RankingSnapshotStore
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Workability
import io.github.firstagentdev.byezapret.WSR_PROVENANCE
import io.github.firstagentdev.byezapret.WsRankingRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * TEST-WSR-L2-06 (WS-R L2 steps 5-6; contracts 4-8, DoD-2/7): the on-device run
 * contour end to end on JVM — catalog in, per-candidate raw-socket fixture probing,
 * ground-truth ranking order, full unredacted log with the synthetic provenance, and
 * a terminal store commit. This is exactly what one tap in Diagnostics triggers.
 */
class WsRankingRunTest {

    private fun entry(id: String, line: String) =
        StrategyPoolEntry(id = id, name = "name-$id", sourceLine = line, provenance = "test")

    @Test
    fun oneSyntheticRunRanksTheCatalogInGroundTruthOrderWithFullLogAndTerminalCommit() {
        val entries = listOf(
            entry("pool-a", "-a"),
            entry("custom", "-c"),
            entry("pool-b", "-b"),
            entry("pool-c", "-c2"),
        )

        val output = WsRankingRun.run(entries, roundsPerStrategy = 3)

        // Профиль-цикл: pool-a=WORKS, pool-b=NOISY_HALF, pool-c=BROKEN → порядок ground
        // truth; custom не ранжируется (contract 2).
        assertEquals(listOf("pool-a", "pool-b", "pool-c"), output.entries.map { it.entry.id })
        assertEquals(Workability.WORKING, output.entries[0].workability)
        assertEquals(Workability.UNCONFIRMED, output.entries[1].workability)
        assertEquals(Workability.NOT_WORKING, output.entries[2].workability)

        // Contract 4/DoD-7: провенанс в шапке и в каждой строке рейтинга.
        assertTrue(output.reportText.contains("provenance=$WSR_PROVENANCE"))
        val rankedLines = output.reportText.lineSequence().filter { it.startsWith("[tier ") }.toList()
        assertEquals(3, rankedLines.size)
        assertTrue(rankedLines.all { it.endsWith(WSR_PROVENANCE) })
        // Contract 8: полный лог — каждый аттемпт видим.
        assertTrue("каждый аттемпт в полном логе", output.reportText.contains("ATTEMPT "))

        // Терминальный коммит — тот же стор, что контроллер (TEST-WSR-L2-02).
        val store = RankingSnapshotStore(MemoryPayloadPersistence(), tempDir(), maxRunLogs = 3)
        val commit = store.commit(RankingSnapshot(42L, output.entries), output.reportText)
        assertTrue("коммит терминального снапшота typed Committed", commit is RankingCommitResult.Committed)
        assertEquals(output.entries, store.load()!!.entries)
    }

    private fun tempDir(): File =
        Files.createTempDirectory("wsr-run-test").toFile()
}
