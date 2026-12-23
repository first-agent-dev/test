package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.StrategyMethod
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

    // ---------- CT-I05-3.1 (moved from the legacy stepping-store test) ----------

    /** CT-I06-6.1 (INV12): strategy-line rules, the part that needs no bench (the rest: tools/dpi-bench/strategies.py). */
    private fun lineProblems(line: String): List<String> {
        val options = line.split(Regex("\\s+"))
        fun count(vararg names: String) = options.count { option -> names.any { option.startsWith(it) } }
        return listOfNotNull(
            "two OOB bytes corrupt the server stream".takeIf { count("-o", "-q") > 1 },
            "fake without its own TTL can reach the server".takeIf { count("-f") > 0 && count("-t") == 0 },
            "fallback group, MD5SIG or domains inside a line".takeIf { count("-A", "-S", "-H", "-j", "-u", "-y", "-L") > 0 },
        )
    }

    @Test
    fun lineRulesCatchTheRevision1Defects() {
        assertEquals(1, lineProblems("-o2 -O4 -s5 -o1+s -r20+s").size)
        assertEquals(1, lineProblems("-f-1 -Qr -r1+s -d8+s").size)
        assertEquals(1, lineProblems("-o1 -At,r,s,c -r1+s").size)
        assertEquals(emptyList<String>(), lineProblems("-o1 -r-6+se -s3+s"))
    }

    @Test
    fun standardListFollowsTheLineRulesAndImportsCleanly() {
        val entries = StrategyPool.entries
        assertTrue("standard list is capped at 30, got ${entries.size}", entries.size in 5..StrategyPool.MAX_ENTRIES)
        assertEquals(30, StrategyPool.MAX_ENTRIES)
        assertEquals("ids must be unique", entries.size, entries.map { it.id }.toSet().size)
        assertEquals("lines must be unique", entries.size, entries.map { it.sourceLine }.toSet().size)
        entries.forEach { entry ->
            assertTrue("provenance required for ${entry.id}", entry.provenance.isNotBlank())
            assertEquals("${entry.id} ${entry.sourceLine}", emptyList<String>(), lineProblems(entry.sourceLine))
            assertFalse("${entry.id} was retired", entry.sourceLine in StrategyPool.retiredLines)
            when (val result = ByedpiCliImporter.parse(entry.sourceLine)) {
                is ImportResult.Rejected -> throw AssertionError("${entry.id} must import: ${result.message}")
                is ImportResult.Accepted -> assertEquals(entry.id, emptyList<String>(), result.preset.warnings)
            }
        }
    }

    @Test
    fun ownerStrategiesAreInTheStandardList() {
        val lines = StrategyPool.entries.map { it.sourceLine }
        assertTrue("-o1 -r-6+se -s3+s" in lines)
        assertTrue("-d1 -s1+s -s3+s -s6+s -s9+s -s12+s -s15+s -s20+s -s30+s -a1" in lines)
    }

    /** CT-I07-2.6 (E498, E502): one TLS record border inside `youtubei`, one inside `googlevideo`. */
    @Test
    fun methodsWithARecordCutShareTheCutOfBothYoutubeNames() {
        val withCut = StrategyPool.entries.filter {
            StrategyPool.methodOf(it.sourceLine).name.endsWith("_AND_RECORD") ||
                StrategyPool.methodOf(it.sourceLine) == StrategyMethod.COMBINED
        }.map { it.sourceLine }
        // Older lines that make the same two cuts in their own way (strategies.py prints `whole: none`).
        val ownWay = setOf("-o1 -r-6+se -s3+s", "-q1 -r-6+se -s3+s", "-o1 -r2:8:4+s")
        assertEquals(emptyList<String>(), withCut.filterNot { it.endsWith(" -r3+s -r-6+se") || it in ownWay })
        assertTrue("more methods than lines per method", StrategyPool.entries.groupBy { StrategyPool.methodOf(it.sourceLine) }.size >= 9)
    }

    /** Votes and journal rows are keyed by id: the lines that kept their revision 1 id must not change. */
    @Test
    fun strategyIdNeverMovesToAnotherLine() {
        val byId = StrategyPool.entries.associate { it.id to it.sourceLine }
        assertEquals("-f-1 -n google.com -Qr -r3 -t4", byId["pool-09"])
        (listOf("pool-01", "pool-02", "pool-03", "pool-04", "pool-05", "pool-07", "pool-08", "pool-10") +
            listOf("pool-14", "pool-15", "pool-20", "pool-23") +
            listOf("pool-06", "pool-13", "pool-16", "pool-17", "pool-19", "pool-24", "pool-25", "pool-27", "pool-29"))
            .forEach { assertNull("retired id $it must not come back", byId[it]) }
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
