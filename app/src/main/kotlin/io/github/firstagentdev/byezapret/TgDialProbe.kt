package io.github.firstagentdev.byezapret

/**
 * CZ-25: measuring whether our own 2.5 s WebSocket budget is the thing that kills an otherwise viable
 * dial. The owner's question cannot be answered from `attempts[]` - a dial cut by our budget records
 * nothing but our deadline - so a small, strictly rate-limited probe lets the dial continue past the
 * budget and records how long it really took and whether it opened at all.
 *
 * Rate limit is the price: at most one probe per [PROBE_EVERY_MS], so a storm can never turn three
 * measured dials into a hundred lingering sockets.
 */
class TgDialProbe(
    private val everyMs: Long = PROBE_EVERY_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var lastStartMs: Long? = null

    /** True when this dial may continue past the budget for measurement purposes. */
    fun shouldProbe(): Boolean {
        val now = clock()
        val last = lastStartMs
        if (last != null && now - last < everyMs) return false
        lastStartMs = now
        return true
    }

    companion object {
        /** One measurement per half minute: enough for a release comparison, cheap under a storm. */
        const val PROBE_EVERY_MS = 30_000L

        /** How long past the budget a probe waits before giving up and closing the socket. */
        const val PROBE_EXTRA_MS = 10_000L
    }
}
