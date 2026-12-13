package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyPoolUiTest {
    private val entries = listOf(
        StrategyPoolEntry("t-1", "First", "-f-1 -Qr", "test"),
        StrategyPoolEntry("t-2", "Second", "-d1 -s1+s", "test"),
        StrategyPoolEntry("t-3", "Third", "-t8 -f-1", "test"),
    )

    @Test
    fun numbersRowsFromOneAndAnchorsSourceLines() {
        val rows = StrategyPoolUi.rows(entries, activeLine = null)
        assertEquals(listOf(1, 2, 3), rows.map { it.number })
        assertEquals(entries, rows.map { it.entry })
        assertEquals("#1 -f-1 -Qr", rows[0].anchor)
        assertEquals("#2 -d1 -s1+s", rows[1].anchor)
        assertEquals("#3 -t8 -f-1", rows[2].anchor)
    }

    @Test
    fun marksExactlyTheActiveRowAndAnchorsItsStatus() {
        val rows = StrategyPoolUi.rows(entries, activeLine = "-d1 -s1+s")
        assertEquals(listOf(false, true, false), rows.map { it.isActive })
        assertEquals("#2 -d1 -s1+s", StrategyPoolUi.statusAnchor(entries, "-d1 -s1+s"))
    }

    @Test
    fun unknownOrAbsentActiveLineLeavesNoHighlightAndBlankStatus() {
        assertTrue(StrategyPoolUi.rows(entries, activeLine = null).none { it.isActive })
        assertEquals("", StrategyPoolUi.statusAnchor(entries, null))
        assertTrue(StrategyPoolUi.rows(entries, activeLine = "-not-in-pool").none { it.isActive })
        assertEquals("", StrategyPoolUi.statusAnchor(entries, "-not-in-pool"))
    }

    @Test
    fun tapBuildsSessionStateCarryingCurrentHostlistAndBoundsIndex() {
        val carried = StrategyPoolUi.stateForTap(entries, 1, listOf("session.example"))
        assertEquals(SessionState("-d1 -s1+s", listOf("session.example")), carried)
        val fresh = StrategyPoolUi.stateForTap(entries, 0, emptyList())
        assertEquals(SessionState("-f-1 -Qr", emptyList()), fresh)
        assertNull(StrategyPoolUi.stateForTap(entries, -1, emptyList()))
        assertNull(StrategyPoolUi.stateForTap(entries, 3, emptyList()))
    }
}
