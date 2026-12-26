package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ControlEndpoints
import io.github.firstagentdev.byezapret.ControlStats
import io.github.firstagentdev.byezapret.ControlTargetStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlEndpointsTest {

    /**
     * CT-I07-20.1 (INV11.22, A1-1): an exact answer is status + body as the endpoint promises.
     * Any 2xx is not enough — a captive portal's 200 HTML must not pass as a live network.
     */
    @Test
    fun generate204NeedsEmptyBodyExactTextNeedsMarker() {
        val byId = ControlEndpoints.ALL.associateBy { it.id }
        val empty = ByteArray(0)
        assertTrue(ControlEndpoints.exact(byId.getValue("gstatic"), 204, empty))
        assertTrue("a proxy may turn 204 into an empty 200", ControlEndpoints.exact(byId.getValue("gstatic"), 200, empty))
        assertFalse(ControlEndpoints.exact(byId.getValue("gstatic"), 200, "ok".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("gstatic"), 204, "x".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("gstatic"), 301, empty))
        assertTrue(ControlEndpoints.exact(byId.getValue("msft"), 200, "Microsoft Connect Test\n".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("msft"), 200, "Microsoft Connect Test!".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("msft"), 404, "Microsoft Connect Test".encodeToByteArray()))
        assertTrue(ControlEndpoints.exact(byId.getValue("firefox"), 200, "success\n".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("firefox"), 200, "Success".encodeToByteArray()))
        assertTrue(ControlEndpoints.exact(byId.getValue("apple"), 200, "<HTML><HEAD><TITLE>Success</TITLE></HEAD><BODY>Success</BODY></HTML>".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("apple"), 200, "<HTML><BODY>welcome</BODY></HTML>".encodeToByteArray()))
        assertFalse(ControlEndpoints.exact(byId.getValue("apple"), 302, "<TITLE>Success</TITLE>".encodeToByteArray()))
    }

    /**
     * CT-I07-20.3 (INV11.26, A1-1): two counted failures demote an endpoint for this network;
     * it is re-probed once five probe steps have passed since the demotion.
     */
    @Test
    fun twoCountedFailuresDemoteTargetUntilReprobeWindow() {
        var stats = ControlEndpoints.record(ControlStats(), "cellular/1", seq = 1, mapOf("gstatic" to false, "msft" to true))
        assertTrue(ControlEndpoints.active(stats, "cellular/1", seq = 1).any { it.id == "gstatic" })
        stats = ControlEndpoints.record(stats, "cellular/1", seq = 2, mapOf("gstatic" to false, "msft" to true))
        assertFalse(ControlEndpoints.active(stats, "cellular/1", seq = 2).any { it.id == "gstatic" })
        assertFalse(ControlEndpoints.active(stats, "cellular/1", seq = 6).any { it.id == "gstatic" })
        assertTrue(ControlEndpoints.active(stats, "cellular/1", seq = 7).any { it.id == "gstatic" })
    }

    /** CT-I07-20.3 (INV11.26): a fully dead network counts no failures against any endpoint. */
    @Test
    fun deadNetworkCountsNoFailures() {
        val allFalse = ControlEndpoints.ALL.associate { it.id to false }
        var stats = ControlEndpoints.record(ControlStats(), "cellular/1", seq = 1, results = allFalse)
        stats = ControlEndpoints.record(stats, "cellular/1", seq = 2, results = allFalse)
        assertEquals(ControlEndpoints.ALL, ControlEndpoints.active(stats, "cellular/1", seq = 2))
        assertEquals(0, stats.networks.getValue("cellular/1").values.maxOf { it.consecutiveFails })
    }

    /** CT-I07-20.3 (INV11.26): the active set is never empty — all demoted means all asked. */
    @Test
    fun allDemotedFallsBackToTheFullSet() {
        val per = ControlEndpoints.ALL.associate { it.id to ControlTargetStat(consecutiveFails = 2, demotedAtSeq = 9) }
        val stats = ControlStats(seq = 10, networks = mapOf("cellular/1" to per))
        assertEquals(ControlEndpoints.ALL, ControlEndpoints.active(stats, "cellular/1", seq = 10))
        assertEquals(ControlEndpoints.ALL, ControlEndpoints.active(ControlStats(), "brand-new-net", seq = 1))
    }

    /** CT-I07-20.3 (INV11.26): an exact success clears the failure streak and the demotion. */
    @Test
    fun exactSuccessResetsTheFailureStreak() {
        var stats = ControlEndpoints.record(ControlStats(), "n", seq = 1, mapOf("gstatic" to false, "msft" to true))
        stats = ControlEndpoints.record(stats, "n", seq = 2, mapOf("gstatic" to true))
        val stat = stats.networks.getValue("n").getValue("gstatic")
        assertEquals(0, stat.consecutiveFails)
        assertEquals(-1L, stat.demotedAtSeq)
    }
}
