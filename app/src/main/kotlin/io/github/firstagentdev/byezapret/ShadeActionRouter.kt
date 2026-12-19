package io.github.firstagentdev.byezapret

/**
 * Pure router for shade/in-app strategy intents (CT-I05-3.2 / CT-I05-3.3,
 * STEP-I05-3.2): every compact/expanded action carries the sessionRunId it was
 * rendered for and is dropped as stale when it no longer matches the active
 * run; stale Next is typed while stale/malformed votes are dropped atomically;
 * votes are never switch triggers — only an explicit «Следующая стратегия» tap steps the ladder.
 * The Android layer extracts intent extras and applies the decision.
 */
internal object ShadeActionRouter {
    const val ACTION_NEXT_STRATEGY = "io.github.firstagentdev.byezapret.action.NEXT_STRATEGY"
    const val ACTION_FEEDBACK_VOTE = "io.github.firstagentdev.byezapret.action.FEEDBACK_VOTE"
    const val EXTRA_VOTE_GROUP = "feedback.group"
    const val EXTRA_VOTE_KIND = "feedback.vote_kind"
    const val EXTRA_RENDERED_RUN_ID = "feedback.rendered_run_id"
    const val EXTRA_RENDERED_CONFIG_TOKEN = "feedback.rendered_config_token"

    sealed interface Decision {
        /** Unknown action, missing run, or malformed/unsafe vote. */
        data object Drop : Decision

        /** A Next action carries a prior rendered run token and must not be replayed. */
        data object StaleAction : Decision

        /** Explicit «Следующая стратегия» — the single switch entry follows. */
        data object NextStrategy : Decision

        data class Vote(val group: String, val vote: FeedbackVote) : Decision
    }

    fun decide(
        action: String?,
        renderedRunId: Long,
        activeRunId: Long,
        group: String?,
        vote: String?,
        stableAttribution: StableAttribution? = null,
        attributionStatus: AttributionStatus = AttributionStatus.NONE,
        expectedGapOpen: Boolean = false,
        pendingTransition: Boolean = false,
        renderedConfigToken: String? = null,
    ): Decision {
        if (action == ACTION_FEEDBACK_VOTE) {
            val guard = VoteGuard.decide(
                VoteGuardInput(
                    renderedRunId = renderedRunId,
                    renderedConfigToken = renderedConfigToken,
                    stableAttribution = stableAttribution,
                    attributionStatus = attributionStatus,
                    expectedGapOpen = expectedGapOpen,
                    pendingTransition = pendingTransition,
                ),
            )
            if (guard is VoteGuardDecision.Reject) return Decision.Drop
        }
        if (action == ACTION_NEXT_STRATEGY &&
            (activeRunId <= 0L || renderedRunId <= 0L || renderedRunId != activeRunId)
        ) return Decision.StaleAction
        if (activeRunId <= 0L) return Decision.Drop
        if (renderedRunId != activeRunId) return Decision.Drop
        return when (action) {
            ACTION_NEXT_STRATEGY -> Decision.NextStrategy
            ACTION_FEEDBACK_VOTE -> {
                // Guard has already run above in the required pending → gap →
                // attribution → run → config order for stateful production callers.
                val voteGroup = group?.takeIf { candidate -> candidate.isNotBlank() }
                    ?: return Decision.Drop
                val voteKind = runCatching { FeedbackVote.valueOf(vote ?: "") }.getOrNull()
                    ?: return Decision.Drop
                Decision.Vote(voteGroup, voteKind)
            }
            else -> Decision.Drop
        }
    }
}
