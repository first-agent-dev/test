package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgRunLifecycle
import io.github.firstagentdev.byezapret.TgRunLifecycle.StopAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc16 (D-rc16-4) — the two policy answers behind an honest Stop.
 *
 * The device ordering (Stop tapped between Start and READY) is a Level-2 question, but the decisions
 * themselves are pure: whether a stop must be delivered, and whether a run may become visible. They are
 * pinned here so a service change cannot quietly go back to `if (!isActive)` or to publishing after a
 * stop was requested.
 */
class TgRunLifecycleTest {

    @Test
    fun aStopIsDeliveredWheneverAServiceInstanceExists() {
        assertEquals(StopAction.DISPATCH, TgRunLifecycle.stopAction(serviceAlive = true))
    }

    /** Nothing to stop: answering directly is the only honest option, and it must not boot a service. */
    @Test
    fun aStopWithNoInstanceIsAnsweredDirectly() {
        assertEquals(StopAction.ANSWER_STOPPED, TgRunLifecycle.stopAction(serviceAlive = false))
    }

    /** RC18-N4: START may be requested before Android has run onCreate; that is still something to stop. */
    @Test
    fun aPendingStartIsStoppedEvenBeforeTheServiceInstanceExists() {
        assertEquals(
            StopAction.DISPATCH,
            TgRunLifecycle.stopAction(serviceAlive = false, startPending = true),
        )
    }

    @Test
    fun aRunThatStillOwnsTheTokenMayPublish() {
        assertTrue(TgRunLifecycle.mayPublish(stopRequested = false, ownsToken = true))
    }

    @Test
    fun aStoppedRunMayNotPublishEvenWhileItOwnsTheToken() {
        assertFalse(
            "Stop during STARTING: the accepting task must not mark the run active",
            TgRunLifecycle.mayPublish(stopRequested = true, ownsToken = true),
        )
    }

    @Test
    fun aSupersededRunMayNotPublish() {
        assertFalse(
            "a newer start owns the relay: this task must not announce anything",
            TgRunLifecycle.mayPublish(stopRequested = false, ownsToken = false),
        )
    }

    @Test
    fun neitherStoppedNorOwnedMeansSilence() {
        assertFalse(TgRunLifecycle.mayPublish(stopRequested = true, ownsToken = false))
    }

    @Test
    fun staleStopCannotStopANewerRun() {
        assertEquals(
            TgRunLifecycle.StopDecision.STALE,
            TgRunLifecycle.stopDecision(
                activeGeneration = 7,
                incomingGeneration = 6,
                hasActiveRun = true,
                latestRequestGeneration = 7,
            ),
        )
    }

    @Test
    fun aNewerStopMayStopTheCurrentRun() {
        assertEquals(
            TgRunLifecycle.StopDecision.STOP,
            TgRunLifecycle.stopDecision(
                activeGeneration = 7,
                incomingGeneration = 8,
                hasActiveRun = true,
                latestRequestGeneration = 8,
            ),
        )
    }

    @Test
    fun generationZeroCanStopARestoredRun() {
        assertEquals(
            TgRunLifecycle.StopDecision.STOP,
            TgRunLifecycle.stopDecision(
                activeGeneration = 0,
                incomingGeneration = 0,
                hasActiveRun = true,
                latestRequestGeneration = 0,
            ),
        )
    }

    @Test
    fun generationZeroCannotOverwriteAPositiveGenerationRun() {
        assertEquals(
            TgRunLifecycle.StopDecision.STALE,
            TgRunLifecycle.stopDecision(
                activeGeneration = 7,
                incomingGeneration = 0,
                hasActiveRun = true,
                latestRequestGeneration = 7,
            ),
        )
    }

    @Test
    fun stopWithoutALiveRunStillGetsAnAcknowledgement() {
        assertEquals(
            TgRunLifecycle.StopDecision.STOP,
            TgRunLifecycle.stopDecision(
                activeGeneration = 7,
                incomingGeneration = 1,
                hasActiveRun = false,
                latestRequestGeneration = 7,
            ),
        )
    }

    @Test
    fun generationZeroRestorationIsNotAnOrderedExplicitStart() {
        assertFalse(
            TgRunLifecycle.startRequestIsStale(
                incomingGeneration = 0,
                latestRequestGeneration = 0,
                activeGeneration = 0,
                hasActiveRun = false,
            ),
        )
        assertTrue(
            TgRunLifecycle.startRequestIsStale(
                incomingGeneration = 0,
                latestRequestGeneration = 4,
                activeGeneration = 0,
                hasActiveRun = false,
            ),
        )
    }
}
