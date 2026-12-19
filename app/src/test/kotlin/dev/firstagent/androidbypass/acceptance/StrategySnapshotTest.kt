package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.presetForSession
import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CT-I05-6.1 / TEST-I05-6.1 + Q67: owner capture binds selected strategy/hostlist to a verified run ID;
 * explicit-input capture remains the pure seam for catalog numbering and formatting tests.
 */
class StrategySnapshotTest {

    private fun entry(id: String, line: String) = StrategyPoolEntry(
        id = id,
        name = id,
        sourceLine = line,
        provenance = "test",
    )

    // Catalog deliberately diverges from StrategyPool.entries: these fake lines exist ONLY
    // here, so any seed-pool lookup yields a wrong/null number (mutation sensitivity).
    private val catalog = listOf(
        entry("user-alpha", "fake-line-alpha"),
        entry("user-beta", "fake-line-beta"),
        entry("pool-03", "fake-line-gamma"),
    )

    @Test
    fun captureRoundTripsRunInputsAndRunId() {
        val snapshot = StrategySnapshot.capture(
            line = "fake-line-beta",
            hostlistText = "a.example\nb.example",
            label = "summary-of-beta",
            arguments = listOf("--dpi", "120"),
            runId = 42L,
            catalog = catalog,
        )
        assertEquals("fake-line-beta", snapshot.line)
        assertEquals("a.example\nb.example", snapshot.hostlistText)
        assertEquals("summary-of-beta", snapshot.label)
        assertEquals(listOf("--dpi", "120"), snapshot.arguments)
        assertEquals(42L, snapshot.runId)
        assertEquals(catalog, snapshot.catalog)
    }

    /** Q67 / CT-I06-2.13: both surfaces derive one paired strategy/hostlist/run projection. */
    @Test
    fun ownerProjectionCarriesRunIdOnlyForMatchingVerifiedStrategy() {
        val running = DpiUiState(
            activeStrategy = ActiveStrategy("fake-line-beta", "Beta", listOf("--split", "2")),
            selectedHostlistDomains = listOf("a.example", "b.example"),
            activeRunId = 42L,
            stableRunId = 42L,
            attributionStatus = AttributionStatus.VERIFIED,
        )
        val verified = StrategySnapshot.capture(running, catalog)
        assertEquals("fake-line-beta", verified.line)
        assertEquals("a.example\nb.example", verified.hostlistText)
        assertEquals(42L, verified.runId)

        val staged = running.copy(
            activeStrategy = ActiveStrategy("fake-line-alpha", "Alpha", listOf("--split", "1")),
            selectedHostlistDomains = listOf("staged.example"),
            attributionStatus = AttributionStatus.PENDING,
            stableRunId = null,
        )
        val selected = StrategySnapshot.capture(staged, catalog)
        assertEquals("fake-line-alpha", selected.line)
        assertEquals("staged.example", selected.hostlistText)
        assertEquals(0L, selected.runId)
    }

    @Test
    fun activeNumberComesFromCatalogByLineNotSeed() {
        val snapshot = StrategySnapshot.capture(
            line = "fake-line-gamma", // position 3 in catalog; absent from the seed pool
            hostlistText = "",
            label = "",
            arguments = emptyList(),
            runId = 1L,
            catalog = catalog,
        )
        assertEquals(3, snapshot.activeNumber)
    }

    @Test
    fun activeNumberAndEntryIdAreNullWithoutLine() {
        val snapshot = StrategySnapshot.capture(
            line = null,
            hostlistText = "",
            label = "",
            arguments = emptyList(),
            runId = 0L,
            catalog = catalog,
        )
        assertNull(snapshot.activeNumber)
        assertNull(snapshot.entryId)
        assertEquals(3, snapshot.rows.size) // catalog still drives the list
    }

    @Test
    fun rowsRenderFromCatalogNotSeed() {
        val snapshot = StrategySnapshot.capture(
            line = null,
            hostlistText = "",
            label = "",
            arguments = emptyList(),
            runId = 0L,
            catalog = catalog,
        )
        assertEquals(
            listOf("#1 fake-line-alpha", "#2 fake-line-beta", "#3 fake-line-gamma"),
            snapshot.rows.map { it.anchor },
        )
    }

    @Test
    fun entryIdResolvesFromCatalogForVoteProvenance() {
        val snapshot = StrategySnapshot.capture(
            line = "fake-line-beta",
            hostlistText = "",
            label = "",
            arguments = emptyList(),
            runId = 7L,
            catalog = catalog,
        )
        assertEquals("user-beta", snapshot.entryId)
        // line outside the catalog → no id (caller falls back to STRATEGY_ID_CUSTOM)
        val orphan = StrategySnapshot.capture(
            line = "legacy-line-not-in-catalog",
            hostlistText = "",
            label = "",
            arguments = emptyList(),
            runId = 7L,
            catalog = catalog,
        )
        assertNull(orphan.entryId)
        assertNull(orphan.activeNumber)
    }

    /** CT-I05-6.2 (bug C2): compose-preset derives from the CURRENT session, never a cache. */
    @Test
    fun composePresetComesFromCurrentSessionNotCache() {
        val line = StrategyPool.entries.first().sourceLine
        val preset = presetForSession(SessionState(line, emptyList()))
        assertEquals(line, preset?.sourceLine)
        assertNull(presetForSession(null))
    }
}
