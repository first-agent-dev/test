package io.github.firstagentdev.byezapret

/** Service-owned VPN lifecycle phases used to serialize native stop and terminal callbacks. */
internal enum class VpnLifecyclePhase { STOPPED, STARTING, READY, STOPPING, TERMINAL }

internal enum class VpnStopDecision { REQUEST_NATIVE_STOP, WAIT_FOR_TERMINAL, ALREADY_TERMINAL }
internal enum class VpnStopAcknowledgement { PENDING, STOPPED, FAILED }
internal enum class VpnNativeOutcome { STOPPED, FAILED }

internal fun isCurrentVpnCallbackGeneration(activeGeneration: Int, callbackGeneration: Int): Boolean =
    activeGeneration == callbackGeneration

/** Reject stale same-run progress after a terminal VPN callback without blocking fresh runs. */
internal fun shouldApplyVpnCallback(
    activeRunId: Long,
    terminalObserved: Boolean,
    stopRequested: Boolean,
    callbackRunId: Long,
    callbackPhase: VpnLifecyclePhase,
): Boolean {
    if (callbackRunId < activeRunId) return false
    if (callbackRunId > activeRunId) return true
    if (terminalObserved && callbackPhase !in setOf(VpnLifecyclePhase.STOPPED, VpnLifecyclePhase.TERMINAL)) {
        return false
    }
    if (stopRequested && callbackPhase in setOf(VpnLifecyclePhase.STARTING, VpnLifecyclePhase.READY)) {
        return false
    }
    return true
}

/** HEV returns 0 for completed shutdown; a Stop request cannot hide a native error. */
internal fun vpnNativeOutcome(stopRequested: Boolean, nativeResult: Int): VpnNativeOutcome =
    if (stopRequested && nativeResult == 0) VpnNativeOutcome.STOPPED else VpnNativeOutcome.FAILED

/** A terminal repeat gets an answer but never re-enters native cleanup. */
internal fun vpnStopAcknowledgement(phase: VpnLifecyclePhase, hasFailure: Boolean): VpnStopAcknowledgement = when {
    phase == VpnLifecyclePhase.TERMINAL && hasFailure -> VpnStopAcknowledgement.FAILED
    phase == VpnLifecyclePhase.STOPPED || phase == VpnLifecyclePhase.TERMINAL -> VpnStopAcknowledgement.STOPPED
    else -> VpnStopAcknowledgement.PENDING
}

/** Only the first stop of a live lifecycle may call nativeStop; later Stops only await completion. */
internal fun vpnStopDecision(phase: VpnLifecyclePhase): VpnStopDecision = when (phase) {
    VpnLifecyclePhase.STARTING, VpnLifecyclePhase.READY -> VpnStopDecision.REQUEST_NATIVE_STOP
    VpnLifecyclePhase.STOPPING -> VpnStopDecision.WAIT_FOR_TERMINAL
    VpnLifecyclePhase.STOPPED, VpnLifecyclePhase.TERMINAL -> VpnStopDecision.ALREADY_TERMINAL
}

internal enum class VpnCascadeSignal { READY, STARTING, STOPPING, STOPPED, FAILED }
internal enum class ProxyCascadeAction { REQUEST_VPN_STOP, WAIT_FOR_VPN, STOP_PROXY }

/** Proxy teardown is legal only after VPN reports a terminal outcome. */
internal fun proxyCascadeAction(signal: VpnCascadeSignal): ProxyCascadeAction = when (signal) {
    VpnCascadeSignal.READY, VpnCascadeSignal.STARTING -> ProxyCascadeAction.REQUEST_VPN_STOP
    VpnCascadeSignal.STOPPING -> ProxyCascadeAction.WAIT_FOR_VPN
    VpnCascadeSignal.STOPPED, VpnCascadeSignal.FAILED -> ProxyCascadeAction.STOP_PROXY
}
