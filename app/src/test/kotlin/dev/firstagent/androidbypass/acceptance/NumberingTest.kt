package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.ConnectionSummary
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.PathSummary
import io.github.firstagentdev.byezapret.SettingsMergeUi
import io.github.firstagentdev.byezapret.Stall
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolUi
import io.github.firstagentdev.byezapret.UserStrategyListStore
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV12.7 (owner 2026-12-24): одна нумерация. Номер в главном списке, в шторке и в диагностике —
 * одно и то же число. Свои стратегии пользователя идут ПОСЛЕ стандартных, поэтому номера
 * стандартных не съезжают, когда пользователь добавил свою строку.
 *
 * Owner's words: "в странице диагностики пишет про стратегии в стиле: pool-32, pool-46 — странная
 * нумерация … было бы логично считать пользовательские, как номера после основных стандартных."
 */
class NumberingTest {
    private class FakePersistence(var payload: String? = null) : JsonPayloadPersistence {
        override fun read(): String? = payload
        override fun write(rawJson: String): Boolean {
            payload = rawJson
            return true
        }
    }

    private val mine = StrategyPoolEntry(id = "user-1", name = "Mine", sourceLine = "-s2 -d5", provenance = "clipboard")

    @Test
    fun ownStrategiesAreNumberedAfterTheStandardOnes() {
        val store = UserStrategyListStore(FakePersistence())
        store.save(listOf(mine) + StrategyPool.entries)
        val loaded = store.load()

        assertEquals("the standard list keeps its own order first", StrategyPool.entries.map { it.sourceLine }, loaded.take(StrategyPool.entries.size).map { it.sourceLine })
        assertEquals("then the user's own, in his order", listOf("-s2 -d5"), loaded.drop(StrategyPool.entries.size).map { it.sourceLine })

        val rows = StrategyPoolUi.rowsFrom(loaded)
        assertEquals("№1 stays the first standard line whatever the user adds", "#1 " + StrategyPool.entries.first().sourceLine, rows.first().anchor)
        assertEquals("the own line is numbered after all the standard ones", StrategyPool.entries.size + 1, rows.last().number)
        assertEquals("#${StrategyPool.entries.size + 1} -s2 -d5", rows.last().anchor)
    }

    /** The clipboard import is the second place that used to push the standard numbers down. */
    @Test
    fun importedLinesGoToTheEndOfTheListToo() {
        val import = SettingsMergeUi.addFromClipboard(StrategyPool.entries, "-s2 -d5\n-s3 -d6")
        val lines = import.entries.map { it.sourceLine }

        assertEquals("nothing standard moved", StrategyPool.entries.map { it.sourceLine }, lines.take(StrategyPool.entries.size))
        assertEquals("the pasted lines follow, in the pasted order", listOf("-s2 -d5", "-s3 -d6"), lines.drop(StrategyPool.entries.size))
        val rows = StrategyPoolUi.rowsFrom(import.entries)
        assertEquals("#1 " + StrategyPool.entries.first().sourceLine, rows.first().anchor)
        assertEquals("#${StrategyPool.entries.size + 1} -s2 -d5", rows[StrategyPool.entries.size].anchor)
    }

    /** The diagnostics page must speak the same numbers as the main list. */
    @Test
    fun diagnosticsShowTheNumberOfTheStrategyNotItsId() {
        val directory = Files.createTempDirectory("numbering").toFile()
        val journal = ConnectionJournal(directory, clock = { 100_000 })
        journal.start()
        listOf(
            record(strategy = "pool-32"),
            record(strategy = "pool-46"),
            record(strategy = "user-1"),
            record(strategy = "gone-long-ago"),
        ).forEach { journal.selected(it.copy(time = 100_000)) }
        journal.close()

        val entries = StrategyPool.entries + mine
        val numbers = StrategyPoolUi.rowsFrom(entries).associate { it.entry.id to it.number }
        val summary = ConnectionSummary.of(ConnectionJournal.read(directory), since = 50_000) { id -> numbers[id] }

        val paths = summary.single().paths.associateBy { it.strategy }
        assertEquals("pool-32 is the fourth standard line", 4, paths.getValue("pool-32").strategyNumber)
        assertEquals("pool-46 is the twenty fifth standard line", 25, paths.getValue("pool-46").strategyNumber)
        assertEquals("the own line is numbered after the standard ones", entries.size, paths.getValue("user-1").strategyNumber)
        assertEquals("a strategy that is no longer in the list has no number, and gets none invented", null, paths.getValue("gone-long-ago").strategyNumber)
    }

    /** Identity is still the id and the exact line: a number is only how we show it (INV12.2). */
    @Test
    fun theJournalAndTheVotesStillHoldTheIdentity() {
        val directory = Files.createTempDirectory("identity").toFile()
        val journal = ConnectionJournal(directory, clock = { 100_000 })
        journal.start()
        journal.selected(record(strategy = "pool-32").copy(time = 100_000))
        journal.close()

        val summary = ConnectionSummary.of(ConnectionJournal.read(directory), since = 50_000) { 4 }
        val path: PathSummary = summary.single().paths.single()
        assertEquals("the row still says which strategy it was", "pool-32", path.strategy)
        assertEquals(4, path.strategyNumber)
    }

    private fun record(strategy: String) = ConnectionRecord(
        time = 0, network = "cellular", service = "youtube", host = "example.com", proto = "tcp", helloBytes = 517,
        attempts = listOf(Attempt(strategy, "10.0.0.1", Outcome.OK, ms = 5)),
        firstByteMs = null, up = 0, down = 0, stall = Stall.IDLE, pauseMs = 0, end = ConnectionEnd.APP,
    )
}
