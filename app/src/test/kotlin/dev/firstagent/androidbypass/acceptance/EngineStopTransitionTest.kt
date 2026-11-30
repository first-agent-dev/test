package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.EngineLifecycleState
import io.github.firstagentdev.byezapret.EngineStopTransition
import io.github.firstagentdev.byezapret.shouldApplyEngineCallback
import io.github.firstagentdev.byezapret.EngineTerminalOutcome
import io.github.firstagentdev.byezapret.engineTerminalOutcome
import io.github.firstagentdev.byezapret.retryEngineStopTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineStopTransitionTest {
    @Test
    fun retriesStopWhenReadinessWinsTheInitialCompareAndSet() {
        var state = EngineLifecycleState.STARTING
        var readinessWinsOnce = true
        var stopRequested = false
        var attempts = 0

        val transition = retryEngineStopTransition(
            readState = { state },
            compareAndSet = { expected, update ->
                assertTrue("Stop intent must be recorded before attempting the CAS", stopRequested)
                attempts++
                if (readinessWinsOnce) {
                    readinessWinsOnce = false
                    state = EngineLifecycleState.READY
                    false
                } else if (state == expected) {
                    state = update
                    true
                } else {
                    false
                }
            },
            beforeAttempt = { stopRequested = true },
        )

        assertEquals(EngineStopTransition.REQUESTED, transition)
        assertEquals(2, attempts)
        assertEquals(EngineLifecycleState.STOPPING, state)
    }

    @Test
    fun readinessTimeoutRemainsFailureButOnlyAsTerminalOutcome() {
        assertEquals(EngineTerminalOutcome.FAILED, engineTerminalOutcome(stopRequested = true, readinessTimedOut = true))
        assertEquals(EngineTerminalOutcome.STOPPED, engineTerminalOutcome(stopRequested = true, readinessTimedOut = false))
        assertEquals(EngineTerminalOutcome.FAILED, engineTerminalOutcome(stopRequested = false, readinessTimedOut = false))
    }

    @Test
    fun staleReadyCannotSupersedeStopOrTerminalButFreshRunCanBecomeReady() {
        assertTrue(
            shouldApplyEngineCallback(7L, false, true, 7L, EngineLifecycleState.STOPPING),
        )
        assertTrue(
            !shouldApplyEngineCallback(7L, false, true, 7L, EngineLifecycleState.READY),
        )
        assertTrue(
            !shouldApplyEngineCallback(7L, true, false, 7L, EngineLifecycleState.READY),
        )
        assertTrue(
            !shouldApplyEngineCallback(8L, false, false, 7L, EngineLifecycleState.READY),
        )
        assertTrue(
            shouldApplyEngineCallback(7L, true, true, 8L, EngineLifecycleState.READY),
        )
    }

    @Test
    fun delayedStoppingCannotOverwriteTerminalEngineState() {
        assertTrue(
            !shouldApplyEngineCallback(7L, true, false, 7L, EngineLifecycleState.STOPPING),
        )
        assertTrue(
            shouldApplyEngineCallback(7L, false, true, 7L, EngineLifecycleState.STOPPING),
        )
        assertTrue(
            shouldApplyEngineCallback(7L, true, true, 8L, EngineLifecycleState.STOPPING),
        )
    }

    @Test
    fun stopAgainstAlreadyStoppingStateDoesNotAttemptAnotherTransition() {
        var compareAndSetCalls = 0
        var beforeAttemptCalls = 0
        val transition = retryEngineStopTransition(
            readState = { EngineLifecycleState.STOPPING },
            compareAndSet = { _, _ ->
                compareAndSetCalls++
                false
            },
            beforeAttempt = { beforeAttemptCalls++ },
        )

        assertEquals(EngineStopTransition.ALREADY_STOPPING, transition)
        assertEquals(0, compareAndSetCalls)
        assertEquals(0, beforeAttemptCalls)
    }
}
