package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyMethod
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * STEP-I05-5.3 (UX-L1/UX-L2): панель стратегий — нумерация с единицы, anchor
 * вместо name/engine-текста, active-строка по строке сессии, тап = SessionState.
 */
class StrategyPoolUiTest {
    private fun entry(id: String, line: String) =
        StrategyPoolEntry(id = id, name = "name-$id", sourceLine = line, provenance = "test")

    @Test
    fun numbersRowsFromOneAndAnchorsSourceLines() {
        val rows = StrategyPoolUi.rowsFrom(listOf(entry("a", "-f-1"), entry("b", "-d1 -s1+s")))
        assertEquals(listOf(1, 2), rows.map { it.number })
        assertEquals("#1 -f-1", rows[0].anchor)
        assertEquals("#2 -d1 -s1+s", rows[1].anchor)
        // реальный пул: нумерация с единицы, anchor = sourceLine (не id/name)
        val poolRows = StrategyPoolUi.rowsFrom(StrategyPool.entries)
        assertEquals(StrategyPool.entries.size, poolRows.size)
        assertEquals(1, poolRows.first().number)
        assertEquals("#1 " + StrategyPool.entries.first().sourceLine, poolRows.first().anchor)
        assertEquals(StrategyPool.entries.size, poolRows.last().number)
    }

    /** CT-I07-2.6 (INV12): every method has one heading, above its first line. */
    @Test
    fun eachMethodHasOneHeadingAboveItsFirstLine() {
        val own = listOf(entry("a", "-s7"), entry("b", "-s8"))
        val rows = StrategyPoolUi.rowsFrom(StrategyPool.entries + own)
        assertEquals("one heading per method, own lines last (INV12.7)", StrategyMethod.entries, rows.mapNotNull { it.opensMethod })
        rows.filter { it.opensMethod != null }.forEach { row ->
            assertEquals(row.anchor, row.opensMethod, StrategyPool.methodOf(row.entry.sourceLine))
        }
        assertEquals("the standard list opens the screen", StrategyMethod.OOB_AND_RECORD, rows.first().opensMethod)
        assertNull(rows[1].opensMethod)
        assertEquals("the user's own block closes it", StrategyMethod.OWN, rows.last { it.opensMethod != null }.opensMethod)
    }

    @Test
    fun marksExactlyTheActiveRowAndAnchorsItsStatus() {
        val entries = listOf(entry("a", "-f-1"), entry("b", "-d1"), entry("c", "-o1"))
        assertEquals(1, StrategyPoolUi.activeRow(entries, "-d1"))
        assertEquals("#2 -d1", StrategyPoolUi.statusAnchor(entries, "-d1"))
        // ровно одна активная строка: единственный индекс, равный activeRow для активной line
        val activeLine = "-d1"
        val matches = entries.indices.filter { StrategyPoolUi.activeRow(entries, activeLine) == it }
        assertEquals(listOf(1), matches)
    }

    @Test
    fun unknownOrAbsentActiveLineLeavesNoHighlightAndBlankStatus() {
        val entries = listOf(entry("a", "-f-1"))
        assertNull(StrategyPoolUi.activeRow(entries, null))
        assertEquals("", StrategyPoolUi.statusAnchor(entries, null))
        assertNull(StrategyPoolUi.activeRow(entries, "-нет-такой-строки"))
        assertEquals("", StrategyPoolUi.statusAnchor(entries, "-нет-такой-строки"))
    }

    @Test
    fun tapBuildsSessionStateCarryingCurrentHostlistAndBoundsIndex() {
        val entries = listOf(entry("a", "-f-1"), entry("b", "-d1"))
        val state = StrategyPoolUi.stateForTap(entries, 1, listOf("d.example"))
        assertEquals(SessionState("-d1", listOf("d.example")), state)
        assertEquals(listOf("d.example"), state!!.hostlistDomains)
        assertNull(StrategyPoolUi.stateForTap(entries, -1, emptyList()))
        assertNull(StrategyPoolUi.stateForTap(entries, 2, emptyList()))
        var called = false
        StrategyPoolUi.requestNextStrategy { called = true }
        assertTrue(called)
    }
}
