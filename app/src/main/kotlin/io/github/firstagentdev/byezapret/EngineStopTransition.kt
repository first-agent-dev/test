package io.github.firstagentdev.byezapret

/** State shared by the engine Service and its deterministic lifecycle regression test. */
internal enum class EngineLifecycleState { IDLE, STARTING, READY, STOPPING, TERMINAL }

internal enum class EngineStopTransition { REQUESTED, ALREADY_STOPPING, IDLE, TERMINAL }

internal enum class EngineTerminalOutcome { STOPPED, FAILED }

/** Rejects out-of-order callbacks from older runs and READY after a newer stop/terminal. */
internal fun shouldApplyEngineCallback(
    activeRunId: Long,
    terminalObserved: Boolean,
    stopRequested: Boolean,
    callbackRunId: Long,
    callbackState: EngineLifecycleState,
): Boolean {
    if (callbackRunId < activeRunId) return false
    if (callbackRunId > activeRunId) return true
    // Once this run is terminal, no delayed nonterminal callback—including STOPPING—
    // may roll the Activity's visible state back. Fresh run IDs remain admissible.
    if (terminalObserved && callbackState != EngineLifecycleState.TERMINAL) return false
    if (callbackState == EngineLifecycleState.STARTING || callbackState == EngineLifecycleState.READY) {
        return !stopRequested
    }
    return true
}

/** A readiness deadline is not terminal until cleanup returns, then it remains a failure. */
internal fun engineTerminalOutcome(stopRequested: Boolean, readinessTimedOut: Boolean): EngineTerminalOutcome = when {
    readinessTimedOut -> EngineTerminalOutcome.FAILED
    stopRequested -> EngineTerminalOutcome.STOPPED
    else -> EngineTerminalOutcome.FAILED
}

/**
 * Atomically moves an active engine to STOPPING, retrying if readiness won the observed CAS.
 * The small function seam lets the unit test force that exact interleaving without timing stress.
 */
internal fun retryEngineStopTransition(
    readState: () -> EngineLifecycleState,
    compareAndSet: (EngineLifecycleState, EngineLifecycleState) -> Boolean,
    beforeAttempt: () -> Unit = {},
): EngineStopTransition {
    while (true) {
        when (val current = readState()) {
            EngineLifecycleState.STARTING, EngineLifecycleState.READY -> {
                beforeAttempt()
                if (compareAndSet(current, EngineLifecycleState.STOPPING)) {
                    return EngineStopTransition.REQUESTED
                }
                // Another lifecycle event won. Re-read rather than dropping the Stop request.
            }
            EngineLifecycleState.STOPPING -> return EngineStopTransition.ALREADY_STOPPING
            EngineLifecycleState.IDLE -> return EngineStopTransition.IDLE
            EngineLifecycleState.TERMINAL -> return EngineStopTransition.TERMINAL
        }
    }
}
