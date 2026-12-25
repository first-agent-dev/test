package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.ServerSocket

/** A running engine copy: its library file, its local port and the strategy it was started for. */
internal data class EnginePort(val slot: Int, val port: Int, val strategyId: String)

/** One library file with one engine in it. Native in the app, a stand-in in JVM tests. */
internal interface EngineCopy {
    /** Loads and starts the engine, waits for its port no longer than [waitMs]. [onExit] runs when it ends for any reason. */
    fun start(arguments: List<String>, waitMs: Long, onExit: () -> Unit): Boolean

    /** Asks the engine to end and returns at once. */
    fun requestStop()

    /** Ends the engine and unloads its library. False: this copy cannot be used again. */
    fun stop(waitMs: Long): Boolean
}

/**
 * CT-I07-2.1 (INV9): one engine copy per strategy line, each on a port of its own. Copy 0 works
 * without bypass, the others keep the strategies the user has been to. When all are taken, the one
 * chosen longest ago gives way. Only one copy starts at a time: libc has one getopt for all of them.
 */
internal class EnginePorts(
    copies: List<EngineCopy>,
    /** The engine under this port is about to go: close what still runs through it. */
    private val closeLinks: (EnginePort) -> Unit,
    /** The engine under this port has ended by itself. */
    private val onExit: (EnginePort) -> Unit,
    private val freePort: () -> Int = { ServerSocket(0, 1, Relay.LOOPBACK).use { it.localPort } },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Serializes copy starts across every ports instance of this process: libc has one getopt for all of them. */
    private val startGate: Any = Any(),
) : AutoCloseable {
    private class Slot(val number: Int, val copy: EngineCopy) {
        var running: EnginePort? = null
        var line: List<String> = emptyList()
        var chosen = 0L
        var loaded = false
        var broken = false
    }

    private val slots = copies.mapIndexed(::Slot)
    private var choices = 0L
    @Volatile private var closing = false

    fun openNeutral(): EnginePort? = open(NEUTRAL_ID, NEUTRAL_LINE, slots.take(1))

    /**
     * [line]: engine arguments without a port. Null: the copy did not start, the others go on as before.
     * [inUse] and every port in [pinned] never give way: a new strategy that does not start must leave
     * the present routing working. [pinned] is the set of ports the current route table references.
     */
    fun open(strategyId: String, line: List<String>, inUse: EnginePort? = null, pinned: Set<EnginePort> = emptySet()): EnginePort? {
        val kept = pinned.map { it.slot }.toSet() + listOfNotNull(inUse?.slot)
        return open(strategyId, line, slots.drop(1).filter { it.number !in kept })
    }

    @Synchronized
    fun isRunning(port: EnginePort): Boolean = slots[port.slot].running?.port == port.port

    @Synchronized
    private fun open(strategyId: String, line: List<String>, candidates: List<Slot>): EnginePort? {
        slots.firstOrNull { it.running != null && it.line == line }?.let { same ->
            same.chosen = ++choices
            return same.running?.copy(strategyId = strategyId)
        }
        val slot = candidates.filter { !it.broken }
            .minWithOrNull(compareBy({ it.running != null }, { it.chosen })) ?: return null
        val deadline = now() + OPEN_MS
        slot.running?.let(closeLinks)
        repeat(PORT_TRIES) {
            if (closing || !unload(slot, STOP_MS) || now() >= deadline) return null
            val port = try {
                EnginePort(slot.number, freePort(), strategyId)
            } catch (_: IOException) {
                return null
            }
            slot.loaded = true
            val arguments = listOf("--port", port.port.toString()) + line
            val started = synchronized(startGate) { slot.copy.start(arguments, deadline - now()) { ended(slot, port) } }
            if (started && !closing) {
                slot.running = port
                slot.line = line
                slot.chosen = ++choices
                return port
            }
        }
        unload(slot, STOP_MS)
        return null
    }

    /**
     * Runs on the thread of the copy, and for a copy that gave way only after the next one has started.
     * The same object, not an equal port number: the system may give the next engine the old number.
     */
    private fun ended(slot: Slot, port: EnginePort) {
        synchronized(this) {
            if (closing || slot.running !== port) return
            slot.running = null
        }
        onExit(port)
    }

    private fun unload(slot: Slot, waitMs: Long): Boolean {
        slot.running = null
        if (slot.loaded) {
            slot.loaded = false
            slot.broken = !slot.copy.stop(waitMs)
        }
        return !slot.broken
    }

    /** Ends all copies together. A copy that is starting right now gives up as well. */
    override fun close() {
        closing = true
        slots.forEach { it.copy.requestStop() }
        synchronized(this) {
            val deadline = now() + CLOSE_MS
            slots.forEach { unload(it, (deadline - now()).coerceAtLeast(1)) }
        }
    }

    companion object {
        const val COPIES = 6
        const val NEUTRAL_ID = "none"
        val NEUTRAL_LINE = listOf("--ip", EngineDefaults.LISTENER_HOST)
        private const val PORT_TRIES = 3

        /** Together no longer than the switch waits for its answer (3 s). */
        private const val OPEN_MS = 2_000L
        private const val STOP_MS = 500L
        private const val CLOSE_MS = 1_000L
    }
}
