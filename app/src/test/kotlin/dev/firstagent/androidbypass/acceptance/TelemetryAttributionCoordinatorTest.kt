package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.EngineAttribution
import io.github.firstagentdev.byezapret.HevTelemetryDelta
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.TelemetrySegmentCoordinator
import io.github.firstagentdev.byezapret.TunnelEpoch
import io.github.firstagentdev.byezapret.VoteGuard
import io.github.firstagentdev.byezapret.VoteGuardDecision
import io.github.firstagentdev.byezapret.VoteRejectReason
import io.github.firstagentdev.byezapret.strategyHashOf
import io.github.firstagentdev.byezapret.voteConfigToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.5 / TEST-I06-1.5: STARTING with the old line never becomes stable attribution;
 * switch/network/scheduling gaps close clean segments; rollback gets a new run/segment;
 * the shared pure vote guard rejects stale/gap votes and accepts only the exact
 * rendered `runId + configIdentity` of the committed READY run.
 */
class TelemetryAttributionCoordinatorTest {

    private fun attribution(runId: Long, line: String, strategyId: String = "pool-01") = EngineAttribution(
        runId = runId,
        role = RunRole.NORMAL,
        config = ConfigIdentity.LegacyV1(
            strategyId = strategyId,
            strategyHash = strategyHashOf(line),
            profileKey = PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test"),
        ),
        argsDigest = "a".repeat(64),
    )

    @Test
    fun neverMixesStartingRunOldLineOrSwitchGapVotes() {
        val coordinator = TelemetrySegmentCoordinator()
        val tunnel = TunnelEpoch("svc-1", 3L)
        val oldLine = attribution(runId = 1L, line = "old-line")
        val newLine = attribution(runId = 2L, line = "new-line", strategyId = "pool-02")

        // STARTING for the new run must not publish stable attribution for the old line.
        coordinator.onRunStarting(newLine)
        assertNull(coordinator.stableAttribution)
        assertEquals(AttributionStatus.PENDING, coordinator.attributionStatus)
        assertTrue(coordinator.pendingTransition)
        val startingVote = VoteGuard.decide(coordinator.voteInput(renderedRunId = 1L, renderedConfigToken = voteConfigToken(oldLine.config)))
        assertEquals(VoteGuardDecision.Reject(VoteRejectReason.PENDING_TRANSITION), startingVote)

        // Committed READY publishes stable attribution and opens a clean segment.
        coordinator.onRunReady(newLine, dispatchId = "dispatch-2", tunnelEpoch = tunnel, networkEpoch = 5L, nowMs = 1_000L)
        assertEquals(AttributionStatus.VERIFIED, coordinator.attributionStatus)
        assertEquals(2L, coordinator.stableAttribution!!.engine.runId)
        val firstSegment = coordinator.currentKey!!
        assertEquals(tunnel, firstSegment.tunnelEpoch)
        assertEquals(5L, firstSegment.networkEpoch)
        coordinator.recordHevDelta(
            HevTelemetryDelta(2L, 200L, 1L, 100L, 5_000L, emptySet()),
            expectedSegmentId = firstSegment.segmentId,
        )
        coordinator.recordHevDelta(
            HevTelemetryDelta(3L, 300L, 2L, 250L, 5_000L, emptySet()),
            expectedSegmentId = firstSegment.segmentId,
        )
        // Late data stamped for an earlier segment is discarded rather than relabeled.
        coordinator.recordHevDelta(
            HevTelemetryDelta(100L, 1_000L, 100L, 1_000L, 5_000L, emptySet()),
            expectedSegmentId = firstSegment.segmentId + 1L,
        )

        // A vote rendered for the old run/config is rejected as a run mismatch.
        val staleVote = VoteGuard.decide(coordinator.voteInput(renderedRunId = 1L, renderedConfigToken = voteConfigToken(oldLine.config)))
        assertEquals(VoteGuardDecision.Reject(VoteRejectReason.RUN_MISMATCH), staleVote)
        // The exact rendered run + config is accepted.
        assertEquals(
            VoteGuardDecision.Accept,
            VoteGuard.decide(coordinator.voteInput(renderedRunId = 2L, renderedConfigToken = voteConfigToken(newLine.config))),
        )

        // Opening the switch gap closes the segment and rejects votes while open.
        coordinator.onSwitchGap(open = true, nowMs = 2_000L)
        assertTrue(coordinator.expectedGapOpen)
        assertNull(coordinator.currentKey)
        val closedTotals = coordinator.takeClosedTotals(firstSegment)
        assertEquals(5L, closedTotals.txPackets)
        assertEquals(500L, closedTotals.txBytes)
        assertEquals(3L, closedTotals.rxPackets)
        assertEquals(350L, closedTotals.rxBytes)
        assertEquals(2, closedTotals.sampleCount)
        val gapVote = VoteGuard.decide(coordinator.voteInput(renderedRunId = 2L, renderedConfigToken = voteConfigToken(newLine.config)))
        assertEquals(VoteGuardDecision.Reject(VoteRejectReason.GAP_OPEN), gapVote)

        // Closing the gap does not resurrect the old segment; the rollback run gets a new one.
        coordinator.onSwitchGap(open = false, nowMs = 3_000L)
        val rollback = attribution(runId = 3L, line = "old-line")
        coordinator.onRunReady(rollback, dispatchId = "dispatch-3", tunnelEpoch = tunnel, networkEpoch = 5L, nowMs = 3_100L)
        val rollbackSegment = coordinator.currentKey!!
        assertNotEquals(firstSegment.segmentId, rollbackSegment.segmentId)
        assertEquals(3L, coordinator.stableAttribution!!.engine.runId)

        // A network change closes the segment and moves the network epoch.
        coordinator.onNetworkChanged(networkEpoch = 6L, nowMs = 4_000L)
        assertNull(coordinator.currentKey)
        coordinator.onRunReady(rollback, dispatchId = "dispatch-3", tunnelEpoch = tunnel, networkEpoch = 6L, nowMs = 4_100L)
        assertEquals(6L, coordinator.currentKey!!.networkEpoch)
        assertNotEquals(rollbackSegment.segmentId, coordinator.currentKey!!.segmentId)

        // CT-I06-1.5 (adversarial F1): a repeated committed READY for the already-open
        // run/epochs is NOT a segment boundary — it must keep the open segment and its
        // accumulated totals intact (no re-open, no silent total loss).
        val openSegment = coordinator.currentKey!!
        coordinator.onRunReady(rollback, dispatchId = "dispatch-3", tunnelEpoch = tunnel, networkEpoch = 6L, nowMs = 4_500L)
        assertEquals(
            "repeated READY for the same run must not re-open the clean segment",
            openSegment.segmentId,
            coordinator.currentKey!!.segmentId,
        )
        coordinator.recordHevDelta(
            HevTelemetryDelta(4L, 400L, 2L, 200L, 5_000L, emptySet()),
            expectedSegmentId = openSegment.segmentId,
        )
        coordinator.onSwitchGap(open = true, nowMs = 4_600L)
        val totalsAfterRepeat = coordinator.takeClosedTotals(openSegment)
        assertEquals(
            "totals accumulated before and after the repeated READY seal into the same segment",
            4L,
            totalsAfterRepeat.txPackets,
        )
        assertEquals(400L, totalsAfterRepeat.txBytes)
        assertEquals(1, totalsAfterRepeat.sampleCount)

        // CT-I06-1.5 (adversarial F2): READY before a clean network/tunnel context must
        // still commit attribution (ADR §8.3 — ticket/receipt only) and DEFER the clean
        // segment; the settle path then opens it with the settled network epoch.
        val deferred = TelemetrySegmentCoordinator()
        deferred.onRunStarting(newLine)
        val deferredClosed = deferred.onRunReady(
            newLine,
            dispatchId = "dispatch-4",
            tunnelEpoch = null,
            networkEpoch = null,
            nowMs = 5_000L,
        )
        assertNull("deferred READY replaces no open segment", deferredClosed)
        assertEquals(AttributionStatus.VERIFIED, deferred.attributionStatus)
        assertNull("no clean segment may open before the context settles", deferred.currentKey)
        assertEquals(
            "the committed run stays votable while the segment is deferred (mirrors production uiState input)",
            VoteGuardDecision.Accept,
            VoteGuard.decide(deferred.voteInput(renderedRunId = 2L, renderedConfigToken = voteConfigToken(newLine.config))),
        )
        val settledSegment = deferred.onNetworkSettled(tunnelEpoch = tunnel, networkEpoch = 9L)
        assertNotNull("settle must open the deferred clean segment", settledSegment)
        assertEquals(9L, deferred.currentKey!!.networkEpoch)
        assertEquals(2L, deferred.currentKey!!.engine!!.runId)
        assertEquals(settledSegment, deferred.currentKey)
        // A later repeated READY for the settled run keeps that same segment (F1 holds on the deferred path too).
        deferred.onRunReady(newLine, dispatchId = "dispatch-4", tunnelEpoch = tunnel, networkEpoch = 9L, nowMs = 5_500L)
        assertEquals(settledSegment, deferred.currentKey)
        // Terminal for the committed run closes the settled segment exactly once.
        val terminalClose = deferred.onRunTerminal(runId = 2L)
        assertEquals(settledSegment, terminalClose)
        assertNull(deferred.currentKey)
        assertEquals(AttributionStatus.NONE, deferred.attributionStatus)

        // CT-I06-1.5: a scheduling/suspend gap (out-of-band sampler interval) seals the
        // clean segment with its totals — the window is never extrapolated across the gap.
        val scheduled = TelemetrySegmentCoordinator()
        scheduled.onRunStarting(newLine)
        scheduled.onRunReady(newLine, dispatchId = "dispatch-5", tunnelEpoch = tunnel, networkEpoch = 7L, nowMs = 6_000L)
        val schedSegment = scheduled.currentKey!!
        scheduled.recordHevDelta(
            HevTelemetryDelta(1L, 50L, 1L, 25L, 5_000L, emptySet()),
            expectedSegmentId = schedSegment.segmentId,
        )
        val schedulingClose = scheduled.onSchedulingGap(nowMs = 6_500L)
        assertEquals("the out-of-band probe closes exactly the open segment", schedSegment, schedulingClose)
        assertNull(scheduled.currentKey)
        assertEquals("closed totals seal into the row, never extrapolated", 1, scheduled.takeClosedTotals(schedSegment).sampleCount)
        assertEquals("a scheduling gap is not a switch gap: attribution stays votable", AttributionStatus.VERIFIED, scheduled.attributionStatus)
        assertNull("repeated scheduling gaps close nothing", scheduled.onSchedulingGap(nowMs = 7_000L))
    }
}
