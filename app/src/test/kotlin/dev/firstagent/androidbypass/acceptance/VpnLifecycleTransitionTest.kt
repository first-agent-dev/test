package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.VpnLifecyclePhase
import io.github.firstagentdev.byezapret.ProxyCascadeAction
import io.github.firstagentdev.byezapret.VpnCascadeSignal
import io.github.firstagentdev.byezapret.VpnStopDecision
import io.github.firstagentdev.byezapret.VpnStopAcknowledgement
import io.github.firstagentdev.byezapret.VpnNativeOutcome
import io.github.firstagentdev.byezapret.vpnNativeOutcome
import io.github.firstagentdev.byezapret.isCurrentVpnCallbackGeneration
import io.github.firstagentdev.byezapret.shouldApplyVpnCallback
import io.github.firstagentdev.byezapret.vpnStopAcknowledgement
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
    fun callbacksFromInvalidatedVpnRunCannotReviveNewLifecycle() {
        assertEquals(true, isCurrentVpnCallbackGeneration(4, 4))
        assertEquals(false, isCurrentVpnCallbackGeneration(5, 4))
        assertEquals(false, isCurrentVpnCallbackGeneration(4, 5))
    }

    @Test
    fun delayedStoppingCannotOverwriteTerminalVpnState() {
        assertEquals(
            false,
            shouldApplyVpnCallback(7L, true, false, 7L, VpnLifecyclePhase.STOPPING),
        )
        assertEquals(
            true,
            shouldApplyVpnCallback(7L, false, true, 7L, VpnLifecyclePhase.STOPPING),
        )
        assertEquals(
            true,
            shouldApplyVpnCallback(7L, true, true, 8L, VpnLifecyclePhase.STOPPING),
        )
        assertEquals(
            false,
            shouldApplyVpnCallback(7L, false, false, 6L, VpnLifecyclePhase.READY),
        )
    }

    @Test
    fun stopIntentDoesNotHideNativeCleanupFailure() {
        assertEquals(VpnNativeOutcome.STOPPED, vpnNativeOutcome(stopRequested = true, nativeResult = 0))
        assertEquals(VpnNativeOutcome.FAILED, vpnNativeOutcome(stopRequested = true, nativeResult = -1))
        assertEquals(VpnNativeOutcome.FAILED, vpnNativeOutcome(stopRequested = false, nativeResult = 0))
    }

    @Test
    fun everyStopGetsAResultWhileTerminalRepeatsNeverRepeatNativeCleanup() {
        assertEquals(VpnStopAcknowledgement.PENDING, vpnStopAcknowledgement(VpnLifecyclePhase.STARTING, false))
        assertEquals(VpnStopAcknowledgement.PENDING, vpnStopAcknowledgement(VpnLifecyclePhase.READY, false))
        assertEquals(VpnStopAcknowledgement.PENDING, vpnStopAcknowledgement(VpnLifecyclePhase.STOPPING, false))
        assertEquals(VpnStopAcknowledgement.STOPPED, vpnStopAcknowledgement(VpnLifecyclePhase.STOPPED, false))
        assertEquals(VpnStopAcknowledgement.STOPPED, vpnStopAcknowledgement(VpnLifecyclePhase.TERMINAL, false))
        assertEquals(VpnStopAcknowledgement.FAILED, vpnStopAcknowledgement(VpnLifecyclePhase.TERMINAL, true))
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
