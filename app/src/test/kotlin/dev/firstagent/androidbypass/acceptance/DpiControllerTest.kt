package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CandidateUiPhase
import io.github.firstagentdev.byezapret.DpiController
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.VpnUiPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DpiControllerTest {
    @Test
    fun viewDetachAndReattachImmediatelyReplaysLiveState() {
        val controller = DpiController()
        val firstViewStates = mutableListOf<DpiUiState>()
        val firstListener: (DpiUiState) -> Unit = { firstViewStates += it }

        controller.attachListener(firstListener)
        controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING)
        controller.onVpnStatusUpdate(VpnUiPhase.RUNNING)
        controller.detachListener(firstListener)

        // State changes while Activity is recreated / detached
        controller.onCandidatePhaseChanged(CandidateUiPhase.TESTING, "Тест кандидата активен")

        val recreatedViewStates = mutableListOf<DpiUiState>()
        controller.attachListener { recreatedViewStates += it }

        assertEquals(1, recreatedViewStates.size)
        assertEquals(ProxyUiPhase.RUNNING, recreatedViewStates.last().proxyPhase)
        assertEquals(VpnUiPhase.RUNNING, recreatedViewStates.last().vpnPhase)
        assertEquals(CandidateUiPhase.TESTING, recreatedViewStates.last().candidatePhase)
        assertTrue(recreatedViewStates.last().canReportCandidate)
        assertFalse(recreatedViewStates.last().canStartCandidate)
    }

    @Test
    fun staleGenerationAndQueryCallbacksAreRejected() {
        val controller = DpiController()
        val gen1 = controller.beginProxyStart()
        val gen2 = controller.beginProxyStart()

        assertFalse("Stale generation $gen1 must be rejected", controller.onProxyValidationResult(gen1, accepted = true))
        assertEquals(ProxyUiPhase.VALIDATING, controller.state.proxyPhase)

        assertTrue("Current generation $gen2 must be accepted", controller.onProxyValidationResult(gen2, accepted = true))
        assertEquals(ProxyUiPhase.STARTING, controller.state.proxyPhase)

        val q1 = controller.nextEngineStatusQueryId()
        val q2 = controller.nextEngineStatusQueryId()
        assertFalse("Stale queryId $q1 must be rejected", controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING, queryId = q1))
        assertTrue("Current queryId $q2 must be accepted", controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING, queryId = q2))
        assertEquals(ProxyUiPhase.RUNNING, controller.state.proxyPhase)
    }

    @Test
    fun startingOrRunningNeverOverwritesActiveStoppingTransition() {
        val controller = DpiController()
        controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING)
        controller.beginProxyStop()

        assertFalse(controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING))
        assertFalse(controller.onProxyStatusUpdate(ProxyUiPhase.STARTING))
        assertEquals(ProxyUiPhase.STOPPING, controller.state.proxyPhase)

        assertTrue(controller.onProxyStatusUpdate(ProxyUiPhase.STOPPED))
        assertEquals(ProxyUiPhase.STOPPED, controller.state.proxyPhase)
    }

    @Test
    fun candidateStateMachineBlocksOverlappingStartsAndTracksRecovery() {
        val controller = DpiController()
        // Cannot start candidate while proxy state is UNKNOWN
        assertFalse(controller.beginCandidateTest())

        controller.onProxyStatusUpdate(ProxyUiPhase.RUNNING)
        assertTrue(controller.beginCandidateTest("Остановка базового Proxy"))
        assertEquals(CandidateUiPhase.PREPARING_STOP, controller.state.candidatePhase)
        assertFalse("Overlapping candidate start must be rejected", controller.beginCandidateTest())

        controller.onCandidatePhaseChanged(CandidateUiPhase.RECOVERY_FAILED, "Ошибка восстановления")
        assertFalse("Cannot start next candidate while recovery failed", controller.beginCandidateTest())

        controller.onCandidatePhaseChanged(CandidateUiPhase.IDLE, "Восстановлено")
        assertTrue("Can start candidate once IDLE", controller.beginCandidateTest())
    }
}
