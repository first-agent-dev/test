package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.ShadeActionRouter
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
    fun staleRenderedRunIdIsDroppedForStepAndVote() {
        assertEquals(
            ShadeActionRouter.Decision.Drop,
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

    @Test
    fun freshVoteIsRoutedWithGroupAndKind() {
        assertEquals(
            ShadeActionRouter.Decision.Vote("youtube", FeedbackVote.REJECTED),
            ShadeActionRouter.decide(
                action = ShadeActionRouter.ACTION_FEEDBACK_VOTE,
                renderedRunId = 7L,
                activeRunId = 7L,
                group = "youtube",
                vote = "REJECTED",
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
