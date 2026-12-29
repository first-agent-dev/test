package io.github.firstagentdev.byezapret

/**
 * SLICE-I07-23 (INV19): the storm cost policy - a pure, thread-safe function of session outcomes.
 *
 * The defect it answers: a stale Telegram entry storms the listener at ~500 connections/s and every
 * reject cost the knocker's full rate - a journal line, a logcat line, a session thread held through
 * the whole handling. INV19 makes the price of a refusal independent of the knocker's rate: outcomes
 * in the held classes accumulate a per-class streak, and the socket's close is delayed by a ladder
 * (50 ms x 2^n, capped at 1000 ms) executed **outside** the session pool by the service's scheduler
 * (see `TgRelayService` storm wiring and `TgRelaySession`'s verdict point). At the cap the knocker
 * gets at most ~1 connection/s of completed closes while legit handshakes never wait behind it.
 *
 * Classes (INV19.1):
 *  - **parse-reject** (`BAD_INIT` / `TLS_HELLO` / `HTTP_CLIENT`): the client is waiting for our
 *    verdict - the first bytes already told us it is not presenting the current secret. One ladder.
 *  - **upstream-fail-without-attempts** (`UPSTREAM_ERROR` with an empty attempt list): the parse
 *    succeeded but nothing was dialable - the client connected to a relay that cannot move. Its
 *    own ladder, because storm B parses fine on every session: resetting it on a successful parse
 *    would pin it at the first step forever.
 *
 * Resets: **only a real connection** (traffic flowed, `transportKind != null`) zeroes both ladders
 * (CHK-6 of the rc2-rc18 re-check). An accepted parse resets nothing: in the mixed storm of journal
 * (25) the legitimate client parses successfully on every session while its upstream is dead, so a
 * parse-reset would pin the other storm's ladder at the first step and make the held cap pointless.
 * Everything else - `CLOSED_BEFORE_INIT` (the peer left), `INIT_TIMEOUT` (the peer was silent for
 * the whole window), `LOCAL_ERROR`, `CANCELLED`, upstream failures that did dial - closes
 * immediately and leaves the ladders alone.
 *
 * Thread-safety is part of the contract: [onOutcome] is called from session-pool threads at the
 * verdict, so the streaks are guarded by one lock and the ladder read+increment is atomic.
 */
class TgStormPolicy {

    private val lock = Any()
    private var parseStreak = 0
    private var upstreamStreak = 0

    /**
     * Records one finished session's outcome and returns how long its socket should be held before
     * closing (0 = close immediately). Called at the verdict, before any waiting happens, so the
     * INV18 detector counters fed from the same point are never masked by the delay (INV19.4).
     */
    fun onOutcome(summary: TgSessionSummary): Long = synchronized(lock) {
        val delayMs = when {
            summary.rejectReason == TgRejectReason.BAD_INIT ||
                summary.rejectReason == TgRejectReason.TLS_HELLO ||
                summary.rejectReason == TgRejectReason.HTTP_CLIENT -> {
                val delay = ladder(parseStreak)
                parseStreak++
                delay
            }
            summary.closedBy == TgSessionCloseCause.UPSTREAM_ERROR && summary.attempts.isEmpty() -> {
                val delay = ladder(upstreamStreak)
                upstreamStreak++
                delay
            }
            else -> 0L
        }
        // Only a connection that actually carried traffic ends the storm for both classes
        // (an accepted parse alone resets nothing - see the class doc). (A Connected
        // outcome is never in a held class above, so this cannot mask a delay computed here.)
        if (summary.transportKind != null) {
            parseStreak = 0
            upstreamStreak = 0
        }
        delayMs
    }

    /** 50 ms x 2^n capped at 1000 ms; the cap branch also bounds the shift for huge streaks. */
    private fun ladder(streak: Int): Long =
        if (streak >= CAP_SHIFT) CAP_MS else BASE_MS shl streak

    companion object {
        const val BASE_MS = 50L
        const val CAP_MS = 1_000L

        /** First shift whose uncapped value (50 << 5 = 1600) exceeds [CAP_MS]. */
        private const val CAP_SHIFT = 5
    }
}
