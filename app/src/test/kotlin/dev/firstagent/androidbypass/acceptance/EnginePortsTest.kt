package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.EngineCopy
import io.github.firstagentdev.byezapret.EnginePort
import io.github.firstagentdev.byezapret.EnginePorts
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-2.1 (INV9): one engine copy per strategy line, each on a port of its own. */
class EnginePortsTest {
    private val events = ArrayList<String>()
    private val exits = ArrayList<EnginePort>()
    private var clock = 0L
    private var nextPort = 40_000

    private inner class FakeCopy(private val slot: Int) : EngineCopy {
        var refuses: (List<String>) -> Boolean = { false }
        var unloads = true
        var startMs = 0L
        var reportsLater: ((() -> Unit) -> Unit)? = null
        var arguments: List<String>? = null
        private var onExit: () -> Unit = {}

        override fun start(arguments: List<String>, waitMs: Long, onExit: () -> Unit): Boolean {
            events += "start $slot"
            clock += startMs.coerceAtMost(waitMs)
            if (refuses(arguments)) return false
            this.arguments = arguments
            this.onExit = onExit
            return true
        }

        override fun requestStop() {
            events += "ask $slot"
            end()
        }

        /** Like the native copy: the engine ends, so its exit is reported too. */
        override fun stop(waitMs: Long): Boolean {
            events += "stop $slot"
            end()
            return unloads
        }

        fun end() {
            arguments = null
            val report = onExit
            onExit = {}
            reportsLater?.invoke(report) ?: report()
        }
    }

    private val copies = List(EnginePorts.COPIES) { FakeCopy(it) }
    private val ports = EnginePorts(
        copies = copies,
        closeLinks = { events += "links ${it.slot}" },
        onExit = { exits += it },
        freePort = { nextPort++ },
        now = { clock },
    )

    private fun open(id: String, line: String = "--$id"): EnginePort? = ports.open(id, listOf(line))

    @Test
    fun oneStrategyPerPortAndAFailedCopyDisablesOnlyItself() {
        val neutral = checkNotNull(ports.openNeutral())
        val first = checkNotNull(open("pool-11"))
        assertEquals("the copy without bypass has no strategy operations", EnginePorts.NEUTRAL_LINE, copies[0].arguments?.drop(2))
        assertEquals(listOf("--port", first.port.toString(), "--pool-11"), copies[first.slot].arguments)
        assertEquals("different files", 2, setOf(neutral.slot, first.slot).size)
        assertNotEquals("different ports", neutral.port, first.port)

        copies.forEach { it.refuses = { line -> "--broken" in line } }
        events.clear()
        assertEquals("a copy that does not start is not offered", null, open("broken"))
        assertEquals("a busy port is worth two more tries", 3, events.count { it.startsWith("start") })
        assertTrue("the other copies are not touched", events.none { it.endsWith(" ${neutral.slot}") || it.endsWith(" ${first.slot}") })
        assertEquals("its failure is not an exit of a working copy", emptyList<EnginePort>(), exits)

        events.clear()
        assertEquals("the running copy serves its line again", first, open("pool-11"))
        assertEquals("the same line under another id is the same copy", first.copy(strategyId = "custom-1"), open("custom-1", "--pool-11"))
        assertEquals("nothing was started twice", emptyList<String>(), events)
    }

    @Test
    fun theStrategyChosenLongestAgoGivesWay() {
        ports.openNeutral()
        val taken = (1..5).map { checkNotNull(open("s$it")) }
        assertEquals("five strategies and the neutral copy live together", 5, taken.map { it.slot }.toSet().size)
        open("s1")
        events.clear()
        val sixth = checkNotNull(open("s6"))
        assertEquals("s2 is the oldest choice now", taken[1].slot, sixth.slot)
        assertNotEquals(taken[1].port, sixth.port)
        assertEquals("connections go first, then the engine", listOf("links ${sixth.slot}", "stop ${sixth.slot}", "start ${sixth.slot}"), events)
        assertEquals("our own stop is not an exit", emptyList<EnginePort>(), exits)
        assertEquals("a copy without strategies never gives way", 0, events.count { it.endsWith(" 0") })
    }

    @Test
    fun aCopyThatDoesNotUnloadIsNotUsedAgain() {
        (1..5).forEach { open("s$it") }
        copies[1].unloads = false
        assertEquals("its library is stuck in memory", null, open("s6"))
        events.clear()
        assertEquals("the next choice takes another file", 2, checkNotNull(open("s7")).slot)
        assertTrue(events.none { it.endsWith(" 1") })
        val present = checkNotNull(open("present"))
        copies.forEachIndexed { slot, copy -> copy.unloads = slot == present.slot }
        repeat(3) { open("t$it", "--t$it") }
        repeat(3) { ports.open("u$it", listOf("--u$it"), inUse = present) }
        assertEquals("the strategy in use does not give way even to the last one", null, ports.open("last", listOf("--last"), inUse = present))
        assertTrue(ports.isRunning(present))
        copies.forEach { it.unloads = false }
        repeat(4) { open("t$it") }
        assertEquals("no copies are left", null, open("last"))
    }

    @Test
    fun pinnedCopiesNeverGiveWay() {
        val taken = (1..5).map { checkNotNull(open("s$it")) }
        val pinned = taken[2]
        val next = checkNotNull(ports.open("next", listOf("--next"), pinned = setOf(pinned)))
        assertNotEquals(pinned.slot, next.slot)
        assertTrue("the pinned copy keeps serving", ports.isRunning(pinned))
    }

    @Test
    fun aCopyThatEndsByItselfIsReportedOnceAndItsFileIsUsedAgain() {
        val taken = (1..5).map { checkNotNull(open("s$it")) }
        val dead = taken[3]
        events.clear()
        copies[dead.slot].end()
        assertEquals(listOf(dead), exits)
        val next = checkNotNull(open("s4"))
        assertEquals("a dead copy goes before a working one", dead.slot, next.slot)
        assertNotEquals("its old port is not offered", dead.port, next.port)
        assertEquals("unloaded, then loaded again", listOf("stop ${dead.slot}", "start ${dead.slot}"), events)
        assertEquals(listOf(dead), exits)
    }

    @Test
    fun aLateReportOfOurOwnStopDoesNotTouchTheNextEngineOnTheSamePort() {
        val late = ArrayList<() -> Unit>()
        copies.forEach { it.reportsLater = { report -> late += report } }
        val samePort = EnginePorts(copies, { events += "links ${it.slot}" }, { exits += it }, freePort = { 41_000 })
        (1..5).forEach { samePort.open("s$it", listOf("--s$it")) }
        val sixth = checkNotNull(samePort.open("s6", listOf("--s6")))
        assertEquals("the stopped engine reports only now", 1, late.size)
        late.single()()
        assertEquals("it is not the engine that works there now", emptyList<EnginePort>(), exits)
        events.clear()
        assertEquals("which still serves its strategy", sixth, samePort.open("s6", listOf("--s6")))
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun slowCopyDoesNotOutliveThePatienceOfTheSwitch() {
        copies.forEach { copy ->
            copy.startMs = 60_000
            copy.refuses = { true }
        }
        assertEquals(null, open("slow"))
        assertTrue("$clock ms", clock <= 2_500)
        assertEquals("no time is left for another port", 1, events.count { it.startsWith("start") })
    }

    @Test
    fun closeEndsAllCopiesAndNothingStartsLater() {
        assertNotNull(ports.openNeutral())
        assertNotNull(open("s1"))
        events.clear()
        ports.close()
        assertEquals("all are asked before the first one is waited for", List(6) { "ask $it" }, events.take(6))
        assertEquals(listOf("stop 0", "stop 1"), events.drop(6))
        assertEquals(null, open("s2"))
        assertEquals(emptyList<EnginePort>(), exits)
    }

    @Test
    fun noFreePortIsAFailureOfThatStrategyOnly() {
        val broken = EnginePorts(copies, closeLinks = {}, onExit = {}, freePort = { throw IOException("no descriptors") })
        assertEquals(null, broken.open("s1", listOf("--s1")))
        assertEquals(emptyList<String>(), events)
    }
}
