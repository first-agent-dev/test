package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CheckSchedule
import io.github.firstagentdev.byezapret.CheckStart
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-3.1 (INV11.2): a check by itself only after traffic to a selected service, and not often. */
class CheckScheduleTest {
    private var now = 1_000_000_000L
    private var network = "wifi"
    private var ready = true
    private val starts = HashMap<String, CheckStart>()
    private val runs = ArrayList<String>()
    private val timers = ArrayList<Pair<Long, () -> Unit>>()

    /** A new one is what a restart of the VPN or of the process leaves: only [starts] survive. */
    private fun schedule(useful: Boolean = true) = CheckSchedule(
        later = { delay, action -> timers += now + delay to action },
        network = { network }, starts = { starts }, ready = { ready },
        start = {
            runs += network
            starts[network] = CheckStart(now, useful)
        },
        clock = { now },
    )

    private fun pass(ms: Long) {
        now += ms
        timers.filter { it.first <= now }.also { timers.removeAll(it) }.forEach { it.second() }
    }

    @Test
    fun startsOnSelectedTrafficOnceThenWaitsThreeHoursPerNetwork() {
        val first = schedule()
        pass(DAY)
        assertEquals("no traffic, no check", emptyList<String>(), runs)

        repeat(50) { first.traffic() }
        assertEquals("one timer for any number of connections", 1, timers.size)
        pass(59_999)
        assertEquals("the first minute belongs to the user", 0, runs.size)
        pass(1)
        assertEquals(listOf("wifi"), runs)

        network = "cellular"
        first.traffic()
        pass(MINUTE)
        assertEquals("another network has a pause of its own", listOf("wifi", "cellular"), runs)

        network = "wifi"
        val restarted = schedule()
        pass(3 * HOUR - 2 * MINUTE - 1)
        restarted.traffic()
        pass(MINUTE)
        assertEquals("a restart does not reset the pause", 2, runs.size)
        restarted.traffic()
        pass(MINUTE)
        assertEquals("three hours are over here, but not in the other network", listOf("wifi", "cellular", "wifi"), runs)
    }

    @Test
    fun aCheckThatLearnedNothingIsRepeatedInFifteenMinutes() {
        val schedule = schedule(useful = false)
        schedule.traffic()
        pass(60_000)
        schedule.traffic()
        pass(15 * MINUTE - 1)
        assertEquals(1, runs.size)
        schedule.traffic()
        pass(60_000)
        assertEquals(2, runs.size)

        assertEquals("the clock was moved back: do not wait for years", true, CheckSchedule.isDue(CheckStart(now + 1, true), now))
    }

    @Test
    fun withTheScreenOffItWaitsForTheNextTraffic() {
        val schedule = schedule()
        ready = false
        schedule.traffic()
        pass(60_000)
        ready = true
        pass(DAY)
        assertEquals(0, runs.size)
        schedule.traffic()
        pass(60_000)
        assertEquals(1, runs.size)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val DAY = 24 * HOUR
    }
}
