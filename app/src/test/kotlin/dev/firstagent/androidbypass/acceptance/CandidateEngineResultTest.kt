package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.CandidatePhase
import io.github.firstagentdev.byezapret.CandidateResultAction
import io.github.firstagentdev.byezapret.candidateEngineResultAction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F-01 contract for the unsolicited engine-callback decision table.
 *
 * The explicit pair list below is an independent oracle: every (phase, resultCode)
 * pair not listed must be IGNORE, so both the pre-existing branches and the new
 * terminal-while-ACTIVE branch are locked in place.
 */
class CandidateEngineResultTest {

    @Test
    fun candidateEngineResultTableMatchesStateMachine() {
        val nonIgnored = mapOf(
            CandidatePhase.STOPPING_BASELINE to ByedpiEngineService.RESULT_STOPPED to
                CandidateResultAction.START_CANDIDATE_ENGINE,
            CandidatePhase.STOPPING_BASELINE to ByedpiEngineService.RESULT_FAILED to
                CandidateResultAction.START_CANDIDATE_ENGINE,
            CandidatePhase.STARTING to ByedpiEngineService.RESULT_READY to
                CandidateResultAction.CANDIDATE_READY,
            CandidatePhase.STARTING to ByedpiEngineService.RESULT_FAILED to
                CandidateResultAction.FAIL_CANDIDATE_START,
            CandidatePhase.ACTIVE to ByedpiEngineService.RESULT_STOPPED to
                CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL,
            CandidatePhase.ACTIVE to ByedpiEngineService.RESULT_FAILED to
                CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL,
            CandidatePhase.RECOVERING to ByedpiEngineService.RESULT_STOPPED to
                CandidateResultAction.CONTINUE_RECOVERY,
            CandidatePhase.RECOVERING to ByedpiEngineService.RESULT_FAILED to
                CandidateResultAction.CONTINUE_RECOVERY,
            CandidatePhase.RESTORING to ByedpiEngineService.RESULT_READY to
                CandidateResultAction.FINISH_RECOVERY,
            CandidatePhase.RESTORING to ByedpiEngineService.RESULT_FAILED to
                CandidateResultAction.FAIL_RECOVERY,
        )
        val resultCodes = listOf(
            ByedpiEngineService.RESULT_READY,
            ByedpiEngineService.RESULT_FAILED,
            ByedpiEngineService.RESULT_STOPPED,
            ByedpiEngineService.RESULT_STARTING,
            ByedpiEngineService.RESULT_STOPPING,
        )
        for (phase in CandidatePhase.values()) {
            for (resultCode in resultCodes) {
                val expected = nonIgnored[phase to resultCode] ?: CandidateResultAction.IGNORE
                assertEquals(
                    "phase=$phase resultCode=$resultCode",
                    expected,
                    candidateEngineResultAction(phase, resultCode),
                )
            }
        }
    }

    /** F-01: after a real READY opens the window, a terminal callback must close it at once. */
    @Test
    fun terminalCallbackAfterReadyEndsActiveWindow() {
        var phase = CandidatePhase.STARTING
        assertEquals(
            CandidateResultAction.CANDIDATE_READY,
            candidateEngineResultAction(phase, ByedpiEngineService.RESULT_READY),
        )
        // candidateStarted() moves the flow to ACTIVE with the window timer armed.
        phase = CandidatePhase.ACTIVE
        assertEquals(
            "A terminal STOPPED after READY must enter recovery immediately",
            CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL,
            candidateEngineResultAction(phase, ByedpiEngineService.RESULT_STOPPED),
        )
        assertEquals(
            "A terminal FAILED after READY must enter recovery immediately",
            CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL,
            candidateEngineResultAction(phase, ByedpiEngineService.RESULT_FAILED),
        )
        assertEquals(
            "A non-terminal READY during ACTIVE must not disturb the open window",
            CandidateResultAction.IGNORE,
            candidateEngineResultAction(phase, ByedpiEngineService.RESULT_READY),
        )
    }
}
