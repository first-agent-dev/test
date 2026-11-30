package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.VpnLifecyclePhase
import io.github.firstagentdev.byezapret.ProxyCascadeAction
import io.github.firstagentdev.byezapret.VpnCascadeSignal
import io.github.firstagentdev.byezapret.VpnStopDecision
import io.github.firstagentdev.byezapret.proxyCascadeAction
import io.github.firstagentdev.byezapret.vpnStopDecision
import org.junit.Assert.assertEquals
import org.junit.Test

class VpnLifecycleTransitionTest {
    @Test
    fun firstStopDuringStartupOrReadyRequestsNativeStop() {
        assertEquals(VpnStopDecision.REQUEST_NATIVE_STOP, vpnStopDecision(VpnLifecyclePhase.STARTING))
        assertEquals(VpnStopDecision.REQUEST_NATIVE_STOP, vpnStopDecision(VpnLifecyclePhase.READY))
    }

    @Test
    fun repeatedStopWhileStoppingOnlyWaitsForExistingTerminalCallback() {
        assertEquals(VpnStopDecision.WAIT_FOR_TERMINAL, vpnStopDecision(VpnLifecyclePhase.STOPPING))
    }

    @Test
    fun stoppedOrTerminalLifecycleDoesNotIssueNativeStop() {
        assertEquals(VpnStopDecision.ALREADY_TERMINAL, vpnStopDecision(VpnLifecyclePhase.STOPPED))
        assertEquals(VpnStopDecision.ALREADY_TERMINAL, vpnStopDecision(VpnLifecyclePhase.TERMINAL))
    }

    @Test
    fun proxyCascadeNeverStopsEngineBeforeVpnIsTerminal() {
        assertEquals(ProxyCascadeAction.REQUEST_VPN_STOP, proxyCascadeAction(VpnCascadeSignal.READY))
        assertEquals(ProxyCascadeAction.REQUEST_VPN_STOP, proxyCascadeAction(VpnCascadeSignal.STARTING))
        assertEquals(ProxyCascadeAction.WAIT_FOR_VPN, proxyCascadeAction(VpnCascadeSignal.STOPPING))
        assertEquals(ProxyCascadeAction.STOP_PROXY, proxyCascadeAction(VpnCascadeSignal.STOPPED))
        assertEquals(ProxyCascadeAction.STOP_PROXY, proxyCascadeAction(VpnCascadeSignal.FAILED))
    }
}
