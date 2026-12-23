package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.EngineAttribution
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.StableAttribution
import io.github.firstagentdev.byezapret.VoteGuard
import io.github.firstagentdev.byezapret.VoteGuardDecision
import io.github.firstagentdev.byezapret.VoteGuardInput
import io.github.firstagentdev.byezapret.VoteRejectReason
import io.github.firstagentdev.byezapret.voteConfigToken
import org.junit.Assert.assertEquals
import org.junit.Test

class VoteGuardTest {
    private val config = ConfigIdentity.LegacyV1("pool-11", "line-hash", profileKey = null)
    private val running = VoteGuardInput(
        renderedRunId = 2,
        renderedConfigToken = voteConfigToken(config),
        stableAttribution = StableAttribution(EngineAttribution(2, RunRole.NORMAL, config, "a".repeat(64)), "dispatch-2"),
        attributionStatus = AttributionStatus.VERIFIED,
        expectedGapOpen = false,
        pendingTransition = false,
    )

    /** CT-I06-1.5 / TEST-I06-1.5: a vote belongs to the strategy the user saw running, or it is refused. */
    @Test
    fun votesOnlyForTheRunningStrategyTheUserSaw() {
        assertEquals(VoteGuardDecision.Accept, VoteGuard.decide(running))
        assertRejected(VoteRejectReason.PENDING_TRANSITION, running.copy(pendingTransition = true))
        assertRejected(VoteRejectReason.GAP_OPEN, running.copy(expectedGapOpen = true))
        assertRejected(VoteRejectReason.ATTRIBUTION_UNVERIFIED, running.copy(attributionStatus = AttributionStatus.UNVERIFIED))
        assertRejected(VoteRejectReason.NO_STABLE_ATTRIBUTION, running.copy(attributionStatus = AttributionStatus.PENDING))
        assertRejected(VoteRejectReason.RUN_MISMATCH, running.copy(renderedRunId = 1))
        assertRejected(VoteRejectReason.CONFIG_MISMATCH, running.copy(renderedConfigToken = voteConfigToken("pool-12", "other")))
    }

    private fun assertRejected(reason: VoteRejectReason, input: VoteGuardInput) =
        assertEquals(VoteGuardDecision.Reject(reason), VoteGuard.decide(input))
}
