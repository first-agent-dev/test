package io.github.firstagentdev.byezapret

/**
 * Pacing of the lab's own requests, shared by every run (and, later, every parallel lane) of one check:
 * at most [LabSettings.windowLimit] dispatches to one name per window, plus a cooldown after a streak of
 * fast successes. Live traffic never goes through here.
 *
 * [tryAcquire] is the reservation: it either records the dispatch and returns 0, or returns how long the
 * caller should sleep before asking again. The sleep itself stays with the caller, which rechecks the
 * stop button, the network and the run budget between attempts. [completed] is reported by the caller
 * with the attempt that just finished; a fast success is an `ok` answer under the settings threshold.
 */
internal class AttemptGate(
    private val settings: LabSettings,
    private val clock: () -> Long,
) {
    private class State {
        val sent = ArrayDeque<Long>()
        var fastStreak = 0
        var cooldownUntil = Long.MIN_VALUE
    }

    private val states = HashMap<String, State>()

    @Synchronized
    fun tryAcquire(host: String): Long {
        val now = clock()
        val state = states.getOrPut(host) { State() }
        while (state.sent.isNotEmpty() && now - state.sent.first() >= settings.windowMs) state.sent.removeFirst()
        if (now < state.cooldownUntil) return state.cooldownUntil - now
        if (state.sent.size < settings.windowLimit) {
            state.sent.addLast(now)
            return 0L
        }
        return state.sent.first() + settings.windowMs - now
    }

    @Synchronized
    fun completed(host: String, attempt: Attempt?) {
        val state = states.getOrPut(host) { State() }
        val fast = attempt?.outcome == Outcome.OK && attempt.ms < settings.fastThresholdMs
        if (!fast) {
            state.fastStreak = 0
            return
        }
        state.fastStreak++
        if (state.fastStreak >= settings.fastStreak) {
            state.cooldownUntil = maxOf(state.cooldownUntil, clock() + settings.cooldownMs)
            state.fastStreak = 0
        }
    }
}
