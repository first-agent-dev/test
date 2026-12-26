package io.github.firstagentdev.byezapret

/**
 * CZ-24 (batch 2): rejects have to be visible where the owner actually looks - the shade and the
 * notification - without paying a UI update per rejected socket.
 *
 * A rolling [windowMs] count of rejects, plus a rate limiter for refreshes: [takeRefresh] answers
 * "worth redrawing now?" at most once per [refreshEveryMs]. Nothing is computed for percentiles or
 * bursts here - the journal file already holds the per-second truth, this is the one number a glance
 * at the shade needs.
 */
internal class TgRejectWindow(
    private val windowMs: Long = WINDOW_MS,
    private val refreshEveryMs: Long = REFRESH_EVERY_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val stamps = ArrayDeque<Long>()
    private var total = 0L
    private var lastRefreshMs: Long? = null
    /** A storm line is currently on screen and has not been taken back yet. */
    private var announced = false

    fun record() {
        val now = clock()
        total++
        stamps.addLast(now)
        trim(now)
    }

    /** Rejects inside the rolling window. */
    fun lastMinute(): Int {
        trim(clock())
        return stamps.size
    }

    fun total(): Long = total

    /** True when the shade may be refreshed now: something happened and the last refresh is old enough. */
    fun takeRefresh(): Boolean {
        val now = clock()
        trim(now)
        if (stamps.isEmpty()) return false
        val last = lastRefreshMs
        if (last != null && now - last < refreshEveryMs) return false
        lastRefreshMs = now
        announced = true
        return true
    }

    /**
     * True once after a storm notice was shown and the window has drained: a stale "rejects: 386" in
     * the shade is worse than no line at all, the owner must see the current state, not the last one.
     */
    fun takeRestore(): Boolean {
        val now = clock()
        trim(now)
        if (!announced || stamps.isNotEmpty()) return false
        val last = lastRefreshMs
        if (last != null && now - last < refreshEveryMs) return false
        announced = false
        lastRefreshMs = now
        return true
    }

    private fun trim(now: Long) {
        while (stamps.isNotEmpty() && now - stamps.first() > windowMs) stamps.removeFirst()
    }

    companion object {
        const val WINDOW_MS = 60_000L
        const val REFRESH_EVERY_MS = 5_000L
    }
}
