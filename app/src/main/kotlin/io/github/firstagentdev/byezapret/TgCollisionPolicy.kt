package io.github.firstagentdev.byezapret

/**
 * SLICE-I07-23 (INV18): endpoint-collision detection and the make-before-break rotation, as a
 * pure core. The service feeds it verdicts and executes the effects; this class owns the rules.
 *
 * Why detection instead of a registry: after a reinstall the history of ports an old build handed
 * to Telegram is unknowable, and two saved entries on one `127.0.0.1:port` are indistinguishable
 * until the 64-byte init is read. A collision therefore announces itself - a storm of obf2
 * BAD_INIT from the stale entry while nothing ever parses - and the fix is mechanical:
 *
 * 1. **The gate (INV18.2/18.4).** Rotation is permitted only when all four hold: zero accepted
 *    parses since the last reset, at least [BAD_INIT_THRESHOLD] obf2 BAD_INIT verdicts, at least
 *    [WINDOW_MS] elapsed since the first of them, and fewer than [MAX_ROTATIONS_PER_RUN] rotations
 *    in this run. Any single accepted parse disables detection until the next reset: a working
 *    entry exists, and the storm from the stale one is INV19's noise, not a reason to move the port
 *    out from under the working link (journal (25) is exactly this case).
 * 2. **Rotation moves only the port (INV18.3).** [rotate] tries candidate ports n+1, n+2, ...:
 *    bind the candidate, persist it with read-back, and only then close the current listener. The
 *    secret never changes - the entry holding it works again on the new port by itself. Any failed
 *    step aborts: a bound-but-unpersisted candidate is handed to `abortCandidate`, the current
 *    listener is never touched, and the detector counters are NOT reset (a retry stays possible).
 *    Counters reset only on a successful rotation.
 * 3. **The notice (INV18.5).** A successful rotation sets [noticePending]; the first accepted
 *    parse afterwards clears it. The service renders it (shade text + the connect action); this
 *    class owns only the timing.
 *
 * Thresholds are [допущение] per INV18.2 - the structure (zero accepts + count + window + cap) is
 * the contract, the numbers calibrate on the device. Thread-safe: verdicts arrive from
 * session-pool threads, rotation runs on the service's dedicated executor.
 */
class TgCollisionPolicy(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBindAttempts: Int = DEFAULT_MAX_BIND_ATTEMPTS,
) {
    private val lock = Any()

    private var acceptedSinceReset = 0
    private var badInitSinceReset = 0
    private var windowStartMs: Long? = null
    private var rotationsThisRun = 0

    /**
     * True from a successful rotation until the first accepted parse after it (INV18.5). Written
     * under [lock], read from the shade/header threads - hence @Volatile.
     */
    @Volatile
    var noticePending: Boolean = false
        private set

    /**
     * Records one verdict, fed at the verdict point before any tarpit delay (INV19.4).
     * [acceptedParse] is a summary whose init parsed for the current secret; [badInit] is an
     * obf2-shaped BAD_INIT reject specifically (TLS/HTTP shapes do not count - INV18.2).
     */
    fun onVerdict(acceptedParse: Boolean, badInit: Boolean) {
        synchronized(lock) {
            if (acceptedParse) {
                acceptedSinceReset++
                if (noticePending) noticePending = false
            }
            if (badInit) {
                if (windowStartMs == null) windowStartMs = clock()
                badInitSinceReset++
            }
        }
    }

    /** The four INV18.2 conditions, conjunctively. */
    fun rotationAllowed(nowMs: Long = clock()): Boolean = synchronized(lock) {
        rotationAllowedLocked(nowMs)
    }

    private fun rotationAllowedLocked(nowMs: Long): Boolean {
        val start = windowStartMs ?: return false
        return acceptedSinceReset == 0 &&
            badInitSinceReset >= BAD_INIT_THRESHOLD &&
            nowMs - start >= WINDOW_MS &&
            rotationsThisRun < MAX_ROTATIONS_PER_RUN
    }

    /**
     * One make-before-break rotation attempt (INV18.3). Effects are injected so the ordering is
     * JVM-witnessable: [bindCandidate] must claim the candidate port (a bound socket stays the
     * caller's problem until [closeCurrent] adopts it or [abortCandidate] releases it),
     * [persistPort] must confirm the new port durably (the store's save read-back), and
     * [closeCurrent] runs only after both succeeded. Adversarial F3 fix: [closeCurrent] reports
     * whether the swap was actually adopted (false when the run was stopped/superseded between
     * bind and swap) - a refusal aborts the rotation exactly like a failed bind/persist, with the
     * counters untouched; the policy must never call a refused swap a success. Returns the new
     * port, or null when the
     * rotation was refused or aborted - in which case the current listener/port are untouched
     * and the detector counters survive for a retry.
     */
    fun rotate(
        currentPort: Int,
        bindCandidate: (Int) -> Boolean,
        persistPort: (Int) -> Boolean,
        closeCurrent: () -> Boolean,
        abortCandidate: () -> Unit,
    ): Int? = synchronized(lock) {
        if (!rotationAllowedLocked(clock())) return null
        var candidate = currentPort + 1
        var attempts = 0
        while (attempts < maxBindAttempts) {
            attempts++
            // Adversarial PR-2 hardening: never step past the port range. A candidate of 65536
            // would make InetSocketAddress throw IllegalArgumentException (not the IOException
            // the binder expects) in production, and in the pure core it would be persisted as
            // an unbindable port. Refuse at the range edge; counters stay untouched.
            if (candidate > MAX_PORT) return null
            if (bindCandidate(candidate)) {
                if (!persistPort(candidate)) {
                    abortCandidate()
                    return null
                }
                if (!closeCurrent()) {
                    // The swap was refused (run stopped/superseded): the candidate is closed
                    // unadopted by the swap itself; abortCandidate is then a no-op safety net.
                    // Counters and notice stay untouched - this rotation never happened.
                    abortCandidate()
                    return null
                }
                acceptedSinceReset = 0
                badInitSinceReset = 0
                windowStartMs = null
                rotationsThisRun++
                noticePending = true
                return candidate
            }
            candidate++
        }
        null
    }

    /** A new run starts from zero (H1 run-scoping): counters, rotation budget and notice alike. */
    fun resetRun() {
        synchronized(lock) {
            acceptedSinceReset = 0
            badInitSinceReset = 0
            windowStartMs = null
            rotationsThisRun = 0
            noticePending = false
        }
    }

    companion object {
        /** obf2 BAD_INIT verdicts required before a rotation is even considered [допущение]. */
        const val BAD_INIT_THRESHOLD = 500

        /** The counted verdicts must span at least this long [допущение]. */
        const val WINDOW_MS = 60_000L

        /** Rotations per run, hard cap: repeated collisions step n+1, n+2, ... but never forever. */
        const val MAX_ROTATIONS_PER_RUN = 10

        /** Consecutive candidate ports tried per rotation before giving up (busy → next). */
        const val DEFAULT_MAX_BIND_ATTEMPTS = 8

        /** Adversarial PR-2 hardening: the top of the IPv4/TCP port range. */
        const val MAX_PORT = 65535
    }
}
