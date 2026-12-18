package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.EngineAttribution
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.ShadeActionRouter
import io.github.firstagentdev.byezapret.StableAttribution
import io.github.firstagentdev.byezapret.voteConfigToken
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RED-first oracles for the shade intent router (CT-I05-3.2/3.3, STEP-I05-3.2):
 * every compact/expanded action carries the sessionRunId it was rendered for
 * and is dropped as stale when it no longer matches the active run; malformed
 * votes are dropped atomically; votes are never switch triggers.
 */
class ShadeActionRouterTest {

    @Test
    fun freshNextStrategyIsAdmitted() {
        assertEquals(
            ShadeActionRouter.Decision.NextStrategy,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_NEXT_STRATEGY,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = null,
                vote = null,
            ),
        )
    }

    @Test
    fun staleRenderedRunIdIsTypedForNextAndDroppedForVote() {
        assertEquals(
            ShadeActionRouter.Decision.StaleAction,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_NEXT_STRATEGY,
                renderedRunId = 6L,
                activeRunId = 7L,
                group = null,
                vote = null,
            ),
        )
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 6L,
                activeRunId = 7L,
                group = "youtube",
                vote = "CONFIRMED",
            ),
        )
    }

    @Test
    fun voteWithoutActiveRunIsDropped() {
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 0L,
                activeRunId = 0L,
                group = "youtube",
                vote = "CONFIRMED",
            ),
        )
    }

    /** CT-I06-1.5 / TEST-I06-1.5 regression: positive votes use a verified READY owner. */
    @Test
    fun freshVoteIsRoutedWithGroupAndKind() {
        val config = ConfigIdentity.LegacyV1("strategy", "a".repeat(64), null)
        val stable = StableAttribution(
            EngineAttribution(7L, RunRole.NORMAL, config, "b".repeat(64)),
            "dispatch-7",
        )
        assertEquals(
            ShadeActionRouter.Decision.Vote("youtube", FeedbackVote.REJECTED),
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = "youtube",
                vote = "REJECTED",
                stableAttribution = stable,
                attributionStatus = AttributionStatus.VERIFIED,
                renderedConfigToken = voteConfigToken(config),
            ),
        )
        // Missing attribution must fail closed, never bypass VoteGuard on a matching runId.
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = "youtube",
                vote = "CONFIRMED",
                stableAttribution = null,
                attributionStatus = AttributionStatus.NONE,
            ),
        )
    }

    @Test
    fun malformedVoteAndUnknownActionAreDropped() {
        // Missing group.
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = null,
                vote = "CONFIRMED",
            ),
        )
        // Unknown vote kind.
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = "youtube",
                vote = "MAYBE",
            ),
        )
        // Unknown action.
        assertEquals(
            ShadeActionRouter.Decision.Drop,
            ShadeActionRouter.decide(
                action = "io.github.firstagentdev.byezapret.action.UNKNOWN",
                renderedRunId = 7L,
                activeRunId = 7L,
                group = null,
                vote = null,
            ),
        )
    }
}
