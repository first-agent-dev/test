package io.github.firstagentdev.byezapret

/**
 * CZ-24 (batch 2): rejects have to be visible where the owner actually looks - the shade and the
 * notification - without paying a UI update per rejected socket.
 *
 * A rolling [windowMs] count of rejects with the reason each of them carried, plus rate limiters for
 * the shade refresh ([takeRefresh]), the storm-owner journal line ([takeOwnerReport]) and the
 * "the storm is over" line ([takeRestore]).
 *
 * **rc13 - the crash this class caused.** Until rc12 the window was an `ArrayDeque<Long>` written
 * from every `tg-relay-session` thread at once and read from a different one: `record()` appended,
 * `trim()` popped from the head, and nothing was synchronized. At the ~470 rejects/s the owner's
 * 2026-12-27 journal measured, that is a data race on a deque, not a counter. `first()` then observed
 * a slot another thread had already cleared - a null `Long` inside the boxed deque - and the unboxing
 * in `now - stamps.first()` threw `NullPointerException` on the session thread. The exception escaped
 * the session lambda, no `try` in the accept loop covers it, the thread died with the process:
 * * three `fatal` lines in that journal carry exactly those frames (`trim` from `record` at :424,
 *   from `takeRefresh` at :426 and from `takeRestore` at :440), one per ~30 s restart.
 *
 * A counter of rejects must not be able to kill the relay, so the window is now a fixed ring of
 * per-second counters behind one lock: no boxing, no allocation per reject, O(1) per reject, O(slots)
 * per read, and no reader can ever see a half-updated slot.
 */
internal class TgRejectWindow(
    private val windowMs: Long = WINDOW_MS,
    private val refreshEveryMs: Long = REFRESH_EVERY_MS,
    private val ownerEveryMs: Long = OWNER_EVERY_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    init {
        // The ring is sized for the default window; a longer one would need more slots than exist.
        require(windowMs <= WINDOW_MS) { "windowMs=$windowMs exceeds the ${WINDOW_MS}ms ring" }
    }

    /** The second each ring slot currently counts; [UNSET] when the slot has never been used. */
    private val slotSecond = LongArray(SLOTS) { UNSET }
    private val slotTotal = LongArray(SLOTS)

    /** `slot * REASONS + reason.ordinal` - the per-reason count of that slot. */
    private val slotReasons = LongArray(SLOTS * REASONS)

    private var total = 0L
    private var lastRefreshMs = Long.MIN_VALUE
    private var lastOwnerMs = Long.MIN_VALUE

    /** A storm line is currently on screen and has not been taken back yet. */
    private var announced = false

    /** One rejected socket. Costs an increment; never allocates. */
    fun record(reason: TgRejectReason) {
        val now = clock()
        synchronized(lock) {
            total++
            val second = now / 1000
            val raw = (second % SLOTS).toInt()
            val slot = if (raw < 0) raw + SLOTS else raw
            if (slotSecond[slot] != second) {
                slotSecond[slot] = second
                slotTotal[slot] = 0
                val from = slot * REASONS
                for (index in from until from + REASONS) slotReasons[index] = 0
            }
            slotTotal[slot]++
            slotReasons[slot * REASONS + reason.ordinal]++
        }
    }

    /** Rejects inside the rolling window. */
    fun lastMinute(): Int {
        val now = clock()
        return synchronized(lock) { windowCount(now) }
    }

    /** Every reject ever recorded by this instance; survives the window rolling over on purpose. */
    fun total(): Long = synchronized(lock) { total }

    /** Rejects by reason inside the rolling window - the input of the shade's hint. */
    fun reasons(): Map<TgRejectReason, Int> {
        val now = clock()
        return synchronized(lock) {
            if (windowCount(now) == 0) return emptyMap()
            val seconds = now / 1000
            val result = LinkedHashMap<TgRejectReason, Int>()
            for (slot in 0 until SLOTS) {
                if (!isLive(slot, seconds)) continue
                val from = slot * REASONS
                for (ordinal in 0 until REASONS) {
                    val count = slotReasons[from + ordinal]
                    if (count <= 0L) continue
                    val reason = REASONS_BY_ORDINAL[ordinal]
                    result[reason] = (result[reason] ?: 0) + count.toInt()
                }
            }
            result
        }
    }

    /** True when the shade may be refreshed now: something happened and the last refresh is old enough. */
    fun takeRefresh(): Boolean {
        val now = clock()
        return synchronized(lock) {
            if (windowCount(now) == 0) return false
            if (lastRefreshMs != Long.MIN_VALUE && now - lastRefreshMs < refreshEveryMs) return false
            lastRefreshMs = now
            announced = true
            true
        }
    }

    /**
     * True once after a storm notice was shown and the window has drained: a stale "rejects: 386" in
     * the shade is worse than no line at all, the owner must see the current state, not the last one.
     */
    fun takeRestore(): Boolean {
        val now = clock()
        return synchronized(lock) {
            if (!announced || windowCount(now) != 0) return false
            if (lastRefreshMs != Long.MIN_VALUE && now - lastRefreshMs < refreshEveryMs) return false
            announced = false
            lastRefreshMs = now
            true
        }
    }

    /**
     * rc13: the storm-owner line goes to the journal at most once per [ownerEveryMs], whatever the
     * reject rate is. rc12 gated the *sample* of the owner but not the *write*, so a 470 rejects/s
     * storm wrote 43 654 lines (3.8 MB) in two minutes and pushed every other instrument out of the
     * file - the log that was supposed to explain the storm was the storm's own victim.
     */
    fun takeOwnerReport(): Boolean {
        val now = clock()
        return synchronized(lock) {
            if (lastOwnerMs != Long.MIN_VALUE && now - lastOwnerMs < ownerEveryMs) return false
            lastOwnerMs = now
            true
        }
    }

    private fun isLive(slot: Int, second: Long): Boolean {
        val stamped = slotSecond[slot]
        if (stamped == UNSET) return false
        // A clock that jumped backwards must not resurrect a future slot.
        return second - stamped in 0L..WINDOW_SECONDS.toLong()
    }

    private fun windowCount(now: Long): Int {
        val second = now / 1000
        var sum = 0L
        for (slot in 0 until SLOTS) {
            if (isLive(slot, second)) sum += slotTotal[slot]
        }
        return if (sum > Int.MAX_VALUE) Int.MAX_VALUE else sum.toInt()
    }

    companion object {
        const val WINDOW_MS = 60_000L
        const val REFRESH_EVERY_MS = 5_000L
        const val OWNER_EVERY_MS = 30_000L
        /** `WINDOW_MS / 1000`, as a literal: a `const val` cannot call `toInt()` on a Long. */
        private const val WINDOW_SECONDS = 60
        private const val SLOTS = WINDOW_SECONDS + 1

        /** The reasons are a closed enum, so a fixed table is enough - and impossible to rescan. */
        private val REASONS_BY_ORDINAL = TgRejectReason.values()
        private val REASONS = REASONS_BY_ORDINAL.size
        private const val UNSET = Long.MIN_VALUE
    }
}
