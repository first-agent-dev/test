package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.awaitEngineServing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineReadinessTest {

    /**
     * CT-I07-22.1 (INV11.28, A1-2): readiness is reached exactly when the engines serve —
     * not by deadline, not by leaving STARTING, not by an interrupted sleep.
     */
    @Test
    fun servingWithinDeadlineIsReady() {
        var now = 0L
        var serving = false
        var sleeps = 0
        val ready = awaitEngineServing(
            isServing = { serving },
            stillStarting = { true },
            sleepRetry = {
                sleeps++
                now += 1_000_000L
                if (sleeps == 2) serving = true
                true
            },
            nowNanos = { now },
            timeoutMs = 8_000,
        )
        assertTrue(ready)
        assertEquals(2, sleeps)
    }

    @Test
    fun timeoutWithoutServingIsNotReady() {
        var now = 0L
        val ready = awaitEngineServing(
            isServing = { false },
            stillStarting = { true },
            sleepRetry = {
                now += 1_000_000_000L
                true
            },
            nowNanos = { now },
            timeoutMs = 8_000,
        )
        assertFalse(ready)
    }

    @Test
    fun leavingStartingStopsWaiting() {
        var starts = 0
        var sleeps = 0
        val ready = awaitEngineServing(
            isServing = { false },
            stillStarting = { starts++ < 2 },
            sleepRetry = {
                sleeps++
                true
            },
            nowNanos = { 0L },
            timeoutMs = 8_000,
        )
        assertFalse(ready)
        assertEquals(2, sleeps)
    }

    @Test
    fun interruptedSleepIsNotReady() {
        var sleeps = 0
        val ready = awaitEngineServing(
            isServing = { false },
            stillStarting = { true },
            sleepRetry = {
                sleeps++
                false
            },
            nowNanos = { 0L },
            timeoutMs = 8_000,
        )
        assertFalse(ready)
        assertEquals(1, sleeps)
    }
}
