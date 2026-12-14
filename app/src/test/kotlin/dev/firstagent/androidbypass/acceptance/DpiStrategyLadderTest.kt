package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.DpiStrategyLadder
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.RuntimeScope
import io.github.firstagentdev.byezapret.VpnUpstreamHealthAction
import io.github.firstagentdev.byezapret.VpnUpstreamHealthTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I05-3.2: ladder stepping semantics (pool match, forward wrap, custom-line
 * cursor), the step-time white-SNI conflict re-check against the active blocked
 * scope, and the guard-window test matrix (1)-(5) for the gap-epoch monitor
 * contract (SWITCH_GAP_TIMEOUT_MS wiring lives in VpnModeService; the tracker
 * itself is pure).
 */
class DpiStrategyLadderTest {
    private fun scopeWith(vararg domains: String): RuntimeScope {
        val hostlist = when (val result = ByedpiHostlist.parse(domains.joinToString("\n"))) {
            is HostlistResult.Accepted -> result.hostlist
            is HostlistResult.Rejected -> throw AssertionError("bad scope fixture: ${result.reason}")
        }
        return RuntimeScope(
            hostlist = hostlist,
            activeDomainSetHash = "scope-hash",
            effectiveDomains = domains.toList(),
            excludesApplied = emptyList(),
        )
    }

    // ---------- stepping semantics (CT-I05-3.2) ----------

    @Test
    fun poolIndexMatchesExactLineAndNullForCustom() {
        assertEquals(0, DpiStrategyLadder.poolIndexFor(DpiStrategyLadder.lineAt(0, StrategyPool.entries), StrategyPool.entries))
        val last = DpiStrategyLadder.poolSize - 1
        assertEquals(last, DpiStrategyLadder.poolIndexFor(DpiStrategyLadder.lineAt(last, StrategyPool.entries), StrategyPool.entries))
        // A user-imported line outside the pool and blank input are not pool members.
        assertNull(DpiStrategyLadder.poolIndexFor("-f-1 -Qr -r1+s -d8+s -imported", StrategyPool.entries))
        assertNull(DpiStrategyLadder.poolIndexFor("", StrategyPool.entries))
    }

    @Test
    fun nextTargetStepsForwardWrapsAndCustomUsesPersistedCursor() {
        val n = DpiStrategyLadder.poolSize
        assertEquals(1, DpiStrategyLadder.nextTarget(0, 7))
        assertEquals(0, DpiStrategyLadder.nextTarget(n - 1, 7)) // wrapping continues
        // Active strategy outside the pool: next step = persisted position (default pool[0]).
        assertEquals(0, DpiStrategyLadder.nextTarget(null, 0))
        assertEquals(4, DpiStrategyLadder.nextTarget(null, 4))
    }

    @Test
    fun cursorAdvanceWrapsWithinPool() {
        val n = DpiStrategyLadder.poolSize
        assertEquals(1, DpiStrategyLadder.cursorAfter(0, StrategyPool.entries))
        assertEquals(0, DpiStrategyLadder.cursorAfter(n - 1, StrategyPool.entries))
    }

    @Test
    fun whiteSniConflictRejectsScopeBlockedHostsOnly() {
        val scope = scopeWith("youtube.com", "example.com")
        // A literal white-SNI host blocked by the active scope conflicts (skip at step time).
        assertTrue(DpiStrategyLadder.whiteSniConflict("-n youtube.com -f1", scope))
        // Suffix coverage: a blocked parent domain covers its subdomains.
        assertTrue(DpiStrategyLadder.whiteSniConflict("-n a.example.com -f1", scope))
        // Unrelated hosts and lines without white-SNI never conflict.
        assertFalse(DpiStrategyLadder.whiteSniConflict("-n google.com -f1", scope))
        assertFalse(DpiStrategyLadder.whiteSniConflict("-f-1 -Qr -r1+s", scope))
        // An empty (all-traffic) scope blocks nothing → no conflict.
        assertFalse(DpiStrategyLadder.whiteSniConflict("-n youtube.com -f1", scopeWith()))
    }

    // ---------- guard-window matrix (CT-I05-3.2 (1)-(5)) ----------

    @Test
    fun guardWindowListenerGapNeverStopsVpn() {
        val tracker = VpnUpstreamHealthTracker()
        tracker.beginExpectedGap("switch-1")
        // A listener gap spanning at least two monitor intervals must not stop the VPN.
        repeat(4) {
            assertEquals(
                VpnUpstreamHealthAction.TRANSIENT_FAILURE,
                tracker.recordProbe(false, tracker.currentEpoch),
            )
        }
        assertTrue(tracker.expectedGapOpen)
        tracker.closeExpectedGap("switch-1")
        assertFalse(tracker.expectedGapOpen)
    }

    @Test
    fun staleEpochProbeIsDiscardedAndFreshProbesCountAfterClose() {
        val tracker = VpnUpstreamHealthTracker()
        val staleEpoch = tracker.currentEpoch
        tracker.beginExpectedGap("switch-1")
        tracker.closeExpectedGap("switch-1")
        // A probe started before beginExpectedGap is discarded (matrix 2).
        assertEquals(VpnUpstreamHealthAction.DISCARDED, tracker.recordProbe(false, staleEpoch))
        // Fresh probes (current epoch) count normally after the window closes (matrix 4).
        assertEquals(
            VpnUpstreamHealthAction.TRANSIENT_FAILURE,
            tracker.recordProbe(false, tracker.currentEpoch),
        )
        assertEquals(VpnUpstreamHealthAction.UPSTREAM_LOST, tracker.recordProbe(false, tracker.currentEpoch))
    }

    @Test
    fun outsideWindowTwoRealMissesStopVpn() {
        val tracker = VpnUpstreamHealthTracker()
        assertEquals(
            VpnUpstreamHealthAction.TRANSIENT_FAILURE,
            tracker.recordProbe(false, tracker.currentEpoch),
        )
        assertEquals(VpnUpstreamHealthAction.UPSTREAM_LOST, tracker.recordProbe(false, tracker.currentEpoch))
    }

    @Test
    fun closeExpectedGapIgnoresForeignOpIdAndLeavesMonitorConsistent() {
        val tracker = VpnUpstreamHealthTracker()
        tracker.beginExpectedGap("switch-1")
        // A stale close from a different operation must not close the active window (matrix 5).
        tracker.closeExpectedGap("other-op")
        assertTrue(tracker.expectedGapOpen)
        assertEquals(
            VpnUpstreamHealthAction.TRANSIENT_FAILURE,
            tracker.recordProbe(false, tracker.currentEpoch),
        )
        tracker.closeExpectedGap("switch-1")
        assertFalse(tracker.expectedGapOpen)
        // Monitor state stays consistent: counting continues after the window closes.
        assertEquals(VpnUpstreamHealthAction.UPSTREAM_LOST, tracker.recordProbe(false, tracker.currentEpoch))
    }

    private fun curationBanned(token: String): Boolean = when {
        token == "-A" || token.startsWith("-A") || token == "--auto" -> true
        token == "-a" || Regex("-a\\d*").matches(token) || token.startsWith("--udp-fake") -> true
        token == "-S" || token == "--md5sig" ||
            token == "-u" || token == "-y" || token == "-L" ||
            token == "-j" || token == "--ipset" -> true
        else -> false
    }

    // ---------- CT-I05-3.1 (moved from the deleted StrategyPoolStoreTest) ----------

    @Test
    fun poolShipsEightToTwelveAuditedPresetsThatAllImportCleanly() {
        val entries = StrategyPool.entries
        assertTrue("pool size must be 8..12, got ${entries.size}", entries.size in 8..12)
        assertEquals("ids must be unique", entries.size, entries.map { it.id }.toSet().size)
        assertEquals("lines must be unique", entries.size, entries.map { it.sourceLine }.toSet().size)
        entries.forEachIndexed { index, entry ->
            assertEquals("pool id must be pool-NN in order", "pool-%02d".format(index + 1), entry.id)
            assertTrue("provenance required for ${entry.id}", entry.provenance.isNotBlank())
            val banned = entry.sourceLine.split(Regex("\\s+")).filter(::curationBanned)
            assertTrue("curation bans (TCP-only, single group) violated in ${entry.id}: $banned", banned.isEmpty())
            when (val result = ByedpiCliImporter.parse(entry.sourceLine)) {
                is ImportResult.Rejected ->
                    throw AssertionError("pool ${entry.id} must import cleanly: ${result.message}")
                is ImportResult.Accepted ->
                    assertTrue(
                        "pool ${entry.id} must import without cap warnings: ${result.preset.warnings}",
                        result.preset.warnings.isEmpty(),
                    )
            }
        }
    }

    @Test
    fun networkTypeClassifiesTransportListsDeterministically() {
        // Pure transport-list classification (CT-I05-3.1): wifi wins, else cellular, else OTHER.
        assertEquals(NetworkType.WIFI, NetworkType.classify(listOf("wifi", "cellular")))
        assertEquals(NetworkType.CELLULAR, NetworkType.classify(listOf("cellular")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(listOf("ethernet")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(emptyList()))
        // VPN-active callers pass the *underlying* transports; the VPN transport
        // itself never classifies — an unknown-only list falls back to OTHER.
        assertEquals(NetworkType.WIFI, NetworkType.classify(listOf("vpn", "wifi")))
        assertEquals(NetworkType.OTHER, NetworkType.classify(listOf("vpn")))
    }
}
}
