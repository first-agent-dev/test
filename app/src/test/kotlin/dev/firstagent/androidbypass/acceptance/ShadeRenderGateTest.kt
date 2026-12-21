package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ShadeRenderGate
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F2 (adversarial review 2026-12-21): the shade render gate is atomic latest-wins —
 * a stale attempt can never overwrite a fresher render, identical content re-renders
 * never, and the entry-order sequence defines "newest" for concurrent emitters.
 */
class ShadeRenderGateTest {

    @Test
    fun staleAttemptCannotOverwriteNewerRender() {
        val gate = ShadeRenderGate<String>()
        val stale = gate.begin()
        val fresh = gate.begin()
        assertTrue(gate.shouldRender(fresh, "fresh-content"))
        assertFalse(
            "a stale attempt must not overwrite the newer render",
            gate.shouldRender(stale, "stale-content"),
        )
    }

    @Test
    fun identicalContentRendersOnlyOnce() {
        val gate = ShadeRenderGate<String>()
        assertTrue(gate.shouldRender(gate.begin(), "content"))
        assertFalse(
            "change-driven renders suppress identical content",
            gate.shouldRender(gate.begin(), "content"),
        )
        assertTrue("a changed input re-renders", gate.shouldRender(gate.begin(), "changed"))
    }

    @Test
    fun concurrentInterleavingKeepsOnlyTheNewestRender() {
        val gate = ShadeRenderGate<String>()
        val staleEntered = CountDownLatch(1)
        val freshRendered = CountDownLatch(1)
        val staleWon = BooleanArray(1)

        // The stale attempt enters first (older intent) but commits after the fresher
        // attempt has already rendered — the exact lost-update window of the old
        // compare-then-act. The gate must drop it.
        val staleThread = Thread {
            val attempt = gate.begin()
            staleEntered.countDown()
            freshRendered.await()
            staleWon[0] = gate.shouldRender(attempt, "stale-content")
        }
        val freshThread = Thread {
            staleEntered.await()
            val attempt = gate.begin()
            assertTrue("the fresher attempt wins the gate", gate.shouldRender(attempt, "fresh-content"))
            freshRendered.countDown()
        }
        staleThread.start()
        freshThread.start()
        staleThread.join()
        freshThread.join()
        assertFalse("the stale attempt must lose even when it commits later", staleWon[0])
    }

    @Test
    fun resetForcesTheNextAttemptToRenderAgain() {
        val gate = ShadeRenderGate<String>()
        assertTrue(gate.shouldRender(gate.begin(), "content"))
        gate.reset()
        assertTrue("after an imperative post the projection re-renders", gate.shouldRender(gate.begin(), "content"))
    }
}
