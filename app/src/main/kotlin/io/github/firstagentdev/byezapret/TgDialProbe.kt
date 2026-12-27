package io.github.firstagentdev.byezapret

import java.util.concurrent.atomic.AtomicLong

/**
 * CZ-25: measuring whether our own 2.5 s WebSocket budget is the thing that kills an otherwise viable
 * dial. The owner's question cannot be answered from `attempts[]` - a dial cut by our budget records
 * nothing but our deadline - so a small, strictly rate-limited probe lets the dial continue past the
 * budget and records how long it really took and whether it opened at all.
 *
 * Rate limit is the price: at most one probe per [PROBE_EVERY_MS], so a storm can never turn three
 * measured dials into a hundred lingering sockets.
 *
 * rc17 (RC14-10): the limit is a claim, not a read. Dials reach this from several session threads, and
 * the old read-check-write let two of them both see the same expired window and both be admitted - the
 * bound was advisory. A single CAS makes "this dial is the measured one" an atomic fact; a loser simply
 * sees the fresh timestamp and is not measured.
 */
class TgDialProbe(
    private val everyMs: Long = PROBE_EVERY_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** [NEVER] instead of 0 so a clock starting at 0 still admits the first probe. */
    private val lastStartMs = AtomicLong(NEVER)

    /** True when this dial may continue past the budget for measurement purposes - granted once. */
    fun shouldProbe(): Boolean {
        val now = clock()
        while (true) {
            val last = lastStartMs.get()
            if (last != NEVER && now - last < everyMs) return false
            if (lastStartMs.compareAndSet(last, now)) return true
        }
    }

    companion object {
        /** One measurement per half minute: enough for a release comparison, cheap under a storm. */
        const val PROBE_EVERY_MS = 30_000L

        /** How long past the budget a probe waits before giving up and closing the socket. */
        const val PROBE_EXTRA_MS = 10_000L

        /** No measurement has happened yet. */
        private const val NEVER = Long.MIN_VALUE
    }
}
