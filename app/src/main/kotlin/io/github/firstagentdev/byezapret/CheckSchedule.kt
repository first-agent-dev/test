package io.github.firstagentdev.byezapret

import java.util.concurrent.atomic.AtomicBoolean

/**
 * CT-I07-3.1 (INV11.2): when a check starts by itself. Only traffic to a selected service can cause it, so a
 * phone nobody watches YouTube on checks nothing. The pause is counted from what `:lab` has written down, so
 * neither a restart of the VPN nor of the process resets it.
 */
internal class CheckSchedule(
    private val later: (delayMs: Long, action: () -> Unit) -> Unit,
    private val network: () -> String,
    private val starts: () -> Map<String, CheckStart>,
    /** The screen is on and the engine works. */
    private val ready: () -> Boolean,
    private val start: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val waiting = AtomicBoolean()

    /** A connection to a selected service. From any thread, never blocks. */
    fun traffic() {
        if (!waiting.compareAndSet(false, true)) return
        later(SETTLE_MS) {
            waiting.set(false)
            if (ready() && isDue(starts()[network()], clock())) start()
        }
    }

    companion object {
        /** The first minute belongs to the app the user has just opened. */
        const val SETTLE_MS = 60_000L
        private const val PAUSE_MS = 3L * 60 * 60 * 1000
        private const val RETRY_MS = 15L * 60 * 1000

        fun isDue(last: CheckStart?, now: Long): Boolean =
            last == null || now - last.time !in 0 until (if (last.useful) PAUSE_MS else RETRY_MS)
    }
}
