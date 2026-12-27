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
}
