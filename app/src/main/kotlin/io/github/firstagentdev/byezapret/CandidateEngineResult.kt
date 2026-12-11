package io.github.firstagentdev.byezapret

/**
 * Candidate-flow phases of the MainActivity state machine.
 *
 * Top-level (was a private nested enum) so the decision table below is a pure,
 * JVM-testable seam: the Activity only renders state and dispatches actions.
 */
internal enum class CandidatePhase {
    IDLE,
    VALIDATING,
    STOPPING_BASELINE,
    STARTING,
    ACTIVE,
    RECOVERING,
    RECOVERY_HELD,
    RECOVERY_FAILED,
    JOURNAL_CLEAR_FAILED,
    JOURNAL_CORRUPT,
    RESTORING,
}

/** The single side effect MainActivity must perform for one engine callback. */
internal enum class CandidateResultAction {
    START_CANDIDATE_ENGINE,
    CANDIDATE_READY,
    FAIL_CANDIDATE_START,
    ENTER_RECOVERY_ON_TERMINAL,
    CONTINUE_RECOVERY,
    FINISH_RECOVERY,
    FAIL_RECOVERY,
    IGNORE,
}

/**
 * Pure decision table for unsolicited engine callbacks in the candidate flow
 * (callbacks with `queryId == null`, see MainActivity.handleEngineResult).
 *
 * F-01: a terminal RESULT_STOPPED/RESULT_FAILED while the candidate window is
 * open (phase ACTIVE) must end the window immediately and enter the existing
 * recovery path; previously the table silently fell through, so the UI kept
 * showing a live candidate until the window timer fired.
 */
internal fun candidateEngineResultAction(phase: CandidatePhase, resultCode: Int): CandidateResultAction =
    when (phase) {
        CandidatePhase.STOPPING_BASELINE ->
            if (resultCode == ByedpiEngineService.RESULT_STOPPED || resultCode == ByedpiEngineService.RESULT_FAILED) {
                // A failed Stop response may describe an already-dead owner. Do not
                // assume the engine is gone: startCandidateEngine waits for process exit.
                CandidateResultAction.START_CANDIDATE_ENGINE
            } else {
                CandidateResultAction.IGNORE
            }
        CandidatePhase.STARTING ->
            when (resultCode) {
                ByedpiEngineService.RESULT_READY -> CandidateResultAction.CANDIDATE_READY
                ByedpiEngineService.RESULT_FAILED -> CandidateResultAction.FAIL_CANDIDATE_START
                else -> CandidateResultAction.IGNORE
            }
        CandidatePhase.ACTIVE ->
            if (resultCode == ByedpiEngineService.RESULT_STOPPED || resultCode == ByedpiEngineService.RESULT_FAILED) {
                CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL
            } else {
                CandidateResultAction.IGNORE
            }
        CandidatePhase.RECOVERING ->
            if (resultCode == ByedpiEngineService.RESULT_STOPPED || resultCode == ByedpiEngineService.RESULT_FAILED) {
                // After process death, a new service instance can truthfully report the
                // persisted READY owner as failed. Recovery must still wait for that
                // service process to exit, then restore the durable pre-candidate snapshot.
                CandidateResultAction.CONTINUE_RECOVERY
            } else {
                CandidateResultAction.IGNORE
            }
        CandidatePhase.RESTORING ->
            when (resultCode) {
                ByedpiEngineService.RESULT_READY -> CandidateResultAction.FINISH_RECOVERY
                ByedpiEngineService.RESULT_FAILED -> CandidateResultAction.FAIL_RECOVERY
                else -> CandidateResultAction.IGNORE
            }
        else -> CandidateResultAction.IGNORE
    }
