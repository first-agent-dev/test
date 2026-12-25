package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.presetForSession
import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CT-I05-6.1 / TEST-I05-6.1 (SLICE-I05-6): one pure capture — every view-facing field comes
 * from the same explicit inputs; #N/entryId derive from the CATALOG (never the seed pool);
 * runId passes through untouched.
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

    /** CT-I07-4.1 (INV9.11, дефект D1): no session yet on a fresh install — the fallback line composes the preset. */
    @Test
    fun presetFallsBackToTheGivenLineWhenThereIsNoSession() {
        val first = StrategyPool.entries.first().sourceLine
        val second = StrategyPool.entries[1].sourceLine
        assertEquals(first, presetForSession(null, first)?.sourceLine)
        // A live session still wins over the fallback (CT-I05-6.2, no stale-cache regression).
        assertEquals(first, presetForSession(SessionState(first, emptyList()), second)?.sourceLine)
        // A broken fallback line is rejected quietly: no preset, no crash.
        assertNull(presetForSession(null, "not-a-strategy {{{"))
    }

    /** F-I: the shared assembly seam prefers the staged selection projection. */
    @Test
    fun fromUiStatePrefersStagedHostlistOverPersistedFallback() {
        val state = DpiUiState(
            activeStrategy = ActiveStrategy(line = "--dpi auto -q1", label = "DPI: auto", arguments = listOf("--dpi", "auto")),
            activeRunId = 9L,
            selectedHostlistDomains = listOf("staged.example", "staged-two.example"),
        )
        val snapshot = StrategySnapshot.fromUiState(
            state = state,
            persistedHostlistText = "persisted.example",
            catalog = listOf(StrategyPoolEntry(id = "s1", name = "DPI: auto", sourceLine = "--dpi auto -q1", provenance = "STRATEGY_JSON")),
        )
        assertEquals("staged.example\nstaged-two.example", snapshot.hostlistText)
        assertEquals("--dpi auto -q1", snapshot.line)
        assertEquals(9L, snapshot.runId)
    }

    /** F-I: persisted hostlist is the boot/restore fallback only. */
    @Test
    fun fromUiStateFallsBackToPersistedHostlistWhenNoStagedSelection() {
        val state = DpiUiState(
            activeStrategy = ActiveStrategy(line = "--dpi auto -q1", label = "DPI: auto", arguments = listOf("--dpi", "auto")),
            activeRunId = 2L,
            selectedHostlistDomains = null,
        )
        val snapshot = StrategySnapshot.fromUiState(
            state = state,
            persistedHostlistText = "persisted.example",
            catalog = emptyList(),
        )
        assertEquals("persisted.example", snapshot.hostlistText)
    }
    /**
     * CT-I07-16.10 (INV9.13, adversarial CZ-10): the live line (staged or running, as reported by
     * the switch owner) wins over the persisted session when composing the domain preset — saving
     * domains must never silently cancel a staged strategy choice. Without a live line the old
     * chain (session, then fallback) is unchanged.
     */
    @Test
    fun liveLineWinsOverPersistedSessionForDomainPreset() {
        val persisted = StrategyPool.entries[0].sourceLine
        val live = StrategyPool.entries[1].sourceLine
        assertEquals(
            live,
            presetForSession(SessionState(persisted, emptyList()), persisted, liveLine = live)?.sourceLine,
        )
        assertEquals(
            persisted,
            presetForSession(SessionState(persisted, emptyList()), live)?.sourceLine,
        )
    }

}
