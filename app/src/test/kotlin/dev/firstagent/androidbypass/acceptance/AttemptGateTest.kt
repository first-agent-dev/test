package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.AttemptGate
import io.github.firstagentdev.byezapret.LabSettings
import io.github.firstagentdev.byezapret.Outcome
import org.junit.Assert.assertEquals
import org.junit.Test

/** The lab pacing gate (2026-12-25): window per name, cooldown after a streak of fast successes. */
class AttemptGateTest {
    private var now = 0L
    private val settings = LabSettings(windowLimit = 2, windowMs = 5_000, cooldownMs = 2_000, fastStreak = 3, fastThresholdMs = 200, answerMs = 1_900)
    private val gate = AttemptGate(settings) { now }

    private fun ok(ms: Long) = Attempt("s1", "192.0.2.1", Outcome.OK, ms)
    private fun failed(ms: Long = 4_000) = Attempt("s1", "192.0.2.1", Outcome.HELLO_LOST, ms)

    @Test
    fun windowAdmitsTheLimitThenWaitsForTheOldestDispatch() {
        assertEquals(0L, gate.tryAcquire("a.example"))
        now += 100
        assertEquals(0L, gate.tryAcquire("a.example"))
        now += 100
        assertEquals(4_800L, gate.tryAcquire("a.example"))
        // Another name has its own budget.
        assertEquals(0L, gate.tryAcquire("b.example"))
        now = 5_000
        assertEquals(0L, gate.tryAcquire("a.example"))
    }

    @Test
    fun cooldownFollowsAStreakOfFastSuccesses() {
        val gate = AttemptGate(settings.copy(windowLimit = 10)) { now }
        repeat(3) {
            assertEquals(0L, gate.tryAcquire("a.example"))
            gate.completed("a.example", ok(40))
            now += 100
        }
        // Third fast success finished at now=200: the next dispatch waits out the cooldown.
        assertEquals(1_900L, gate.tryAcquire("a.example"))
        now = 2_200
        assertEquals(0L, gate.tryAcquire("a.example"))
        // The streak was consumed: two more fast successes do not cool down again.
        gate.completed("a.example", ok(40))
        assertEquals(0L, gate.tryAcquire("a.example"))
        gate.completed("a.example", ok(40))
        assertEquals(0L, gate.tryAcquire("a.example"))
    }

    @Test
    fun slowOrFailedAnswersResetTheStreak() {
        gate.tryAcquire("a.example"); gate.completed("a.example", ok(40)); now += 100
        gate.tryAcquire("a.example"); gate.completed("a.example", ok(250)); now += 100
        gate.completed("a.example", ok(40)); now += 100
        gate.completed("a.example", failed()); now += 100
        gate.completed("a.example", ok(40))
        // Never three in a row, so no cooldown: the window (2 dispatches) is the only wait left, and it has expired.
        now = 10_000
        assertEquals(0L, gate.tryAcquire("a.example"))
        gate.completed("a.example", null)
        assertEquals(0L, gate.tryAcquire("a.example"))
    }
}
