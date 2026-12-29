package io.github.firstagentdev.byezapret

import java.util.concurrent.ConcurrentHashMap

/**
 * CZ-25 (партия 3, решение владельца): a route that is **proven** dead is parked for 5 minutes instead
 * of being re-dialled in every session.
 *
 * The proof is consecutive failures of the same route class on the same DC: the first two failures only
 * cost the existing short backoff, the third one is evidence ("совсем не работает"), and from then on the
 * route is skipped until [COOLDOWN_MS] passes. After the cooldown exactly one attempt is allowed - it is
 * the probe: a success clears the record, a failure re-proves it and starts a fresh 5-minute cooldown.
 *
 * rc17 (RC14-11): "exactly one" is enforced, not hoped for. [allow] used to read `coolingUntilMs` with
 * no lock while [onFailure] wrote it under one, and an expired cooldown admitted **every** concurrent
 * caller at once - a fleet of probes instead of one. Admission now happens inside the same
 * `synchronized(entry)` as the write, and the probe is reserved for [PROBE_LEASE_MS] so a probe that
 * dies without reporting cannot park the route for a whole cooldown window.
 *
 * Shape-only keys ("ws:2", "tcp:2"): no domain, no address ever enters this class (INV3).
 */
class TgRouteCooldown(
    private val proofFailures: Int = PROOF_FAILURES,
    private val cooldownMs: Long = COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** What the caller should say out loud; nothing here is a guess - a proven route says so. */
    data class Verdict(
        val cooling: Boolean,
        val proven: Boolean,
        val failures: Int,
        val coolingUntilMs: Long,
    ) {
        val isProbe: Boolean get() = proven && !cooling
    }

    private class Entry(
        var failures: Int = 0,
        var coolingUntilMs: Long = 0L,
        var proven: Boolean = false,
        /** rc17 (RC14-11): until when the single post-cooldown probe is already claimed. */
        var probeUntilMs: Long = 0L,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /**
     * CT-I07-23.15: the per-DC early-probe slot (key = the DC part after `ws:`/`tcp:`), guarded by
     * its own lock so the check-and-grant is atomic across sessions.
     */
    private val earlyProbeLock = Any()
    private val earlyProbeUntilByDc = mutableMapOf<String, Long>()

    /**
     * False while the route is cooling, and false after the cooldown while its single probe is claimed.
     *
     * **A query, not a claim.** `TgUpstreamTransport` asks this twice for one decision (the dial and the
     * diagnostic), and asking must never consume the probe - a query with a side effect would spend the
     * one allowed attempt on a route that was skipped for another reason. Dialling reserves the probe
     * with [claimProbe].
     */
    fun allow(key: String): Boolean {
        val entry = entries[key] ?: return true
        synchronized(entry) {
            val now = clock()
            if (now < entry.coolingUntilMs) return false
            if (!entry.proven) return true
            return now >= entry.probeUntilMs
        }
    }

    /**
     * Reserves the single post-cooldown probe for a dial that is about to happen. False when another
     * session is already probing: the caller falls through to the next route instead of piling on.
     */
    fun claimProbe(key: String): Boolean {
        val entry = entries[key] ?: return true
        synchronized(entry) {
            val now = clock()
            if (now < entry.coolingUntilMs) return false
            if (!entry.proven) return true
            if (now < entry.probeUntilMs) return false
            entry.probeUntilMs = now + PROBE_LEASE_MS
            return true
        }
    }

    /**
     * CT-I07-23.15 (INV9, gated STEP-23.6) + adversarial F1 fix: the early probe, claimed by the
     * route that is about to dial. When EVERY cooldown route of a DC is parked, sessions would
     * otherwise fail with zero dial attempts until the earliest cooldown expires. Exactly one
     * early probe per [EARLY_PROBE_LEASE_MS] across the DC's keys is allowed, against the key
     * with the earliest `coolingUntilMs`.
     *
     * **Claim-only-if-mine (F1):** the caller names its own key; if the earliest parked key is a
     * DIFFERENT route, this returns false WITHOUT consuming the DC slot or reserving anything -
     * the chain tries routes in order, and an early WS gate must never burn the lease on a TCP
     * target it is not going to dial (that starved TCP probes outright). A failed probe does not
     * clear the lease - the cadence holds at one try per lease window however the probe ended -
     * unless the caller reports success via [onSuccess], which clears the route (and its slot).
     * Keys outside the cooldown shapes are never probed early.
     */
    fun claimEarlyProbeFor(keys: List<String>, myKey: String, nowMs: Long = clock()): Boolean {
        val shaped = keys.filter { EARLY_PROBE_KEY.matches(it) }
        if (myKey !in shaped) return false
        val candidates = shaped.mapNotNull { key ->
            val entry = entries[key] ?: return@mapNotNull null
            synchronized(entry) {
                if (entry.proven && nowMs < entry.coolingUntilMs) key to entry.coolingUntilMs else null
            }
        }
        if (candidates.size != shaped.size) return false
        val target = candidates.minByOrNull { it.second }!!.first
        if (target != myKey) return false
        synchronized(earlyProbeLock) {
            val slot = earlySlotKey(target)
            val grantedUntil = earlyProbeUntilByDc[slot] ?: 0L
            if (nowMs < grantedUntil) return false
            // Reserve the route's probe slot for the lease window (claimProbe itself refuses
            // while cooling by design - the early probe is the one sanctioned exception).
            val entry = entries[target] ?: return false
            synchronized(entry) {
                if (!entry.proven || nowMs >= entry.coolingUntilMs) return false
                entry.probeUntilMs = maxOf(entry.probeUntilMs, nowMs + EARLY_PROBE_LEASE_MS)
            }
            earlyProbeUntilByDc[slot] = nowMs + EARLY_PROBE_LEASE_MS
        }
        return true
    }

    /** The DC part of a cooldown key, sign-normalized: `ws:-2` and `tcp:2` share one DC slot. */
    private fun earlySlotKey(key: String): String = key.substringAfter(':').removePrefix("-")

    fun onFailure(key: String): Verdict {
        val entry = entries.computeIfAbsent(key) { Entry() }
        synchronized(entry) {
            entry.failures++
            if (entry.failures >= proofFailures) {
                entry.proven = true
                entry.coolingUntilMs = clock() + cooldownMs
                // A new cooldown starts clean: the next probe is claimed again once it expires.
                entry.probeUntilMs = 0L
            }
            return Verdict(
                cooling = entry.proven,
                proven = entry.proven,
                failures = entry.failures,
                coolingUntilMs = entry.coolingUntilMs,
            )
        }
    }

    fun onSuccess(key: String) {
        entries.remove(key)
        // CT-I07-23.15: a proven-again-working route frees its DC's early-probe slot as well.
        synchronized(earlyProbeLock) {
            earlyProbeUntilByDc.remove(earlySlotKey(key))
        }
    }

    fun verdict(key: String): Verdict {
        val entry = entries[key] ?: return Verdict(cooling = false, proven = false, failures = 0, coolingUntilMs = 0L)
        synchronized(entry) {
            return Verdict(
                cooling = entry.proven && clock() < entry.coolingUntilMs,
                proven = entry.proven,
                failures = entry.failures,
                coolingUntilMs = entry.coolingUntilMs,
            )
        }
    }

    fun reset() {
        entries.clear()
        synchronized(earlyProbeLock) {
            earlyProbeUntilByDc.clear()
        }
    }

    companion object {
        /** Three consecutive failures on the same route/DC is the owner's "совсем не работает". */
        const val PROOF_FAILURES = 3

        /** Owner's decision: 5 minutes of silence for a proven-dead route, then one probe. */
        const val COOLDOWN_MS = 5 * 60 * 1000L

        /**
         * rc17 (RC14-11): how long the single probe is reserved. Longer than a dial budget, far shorter
         * than [COOLDOWN_MS] - a probe that dies without reporting must not park the route for 5 minutes.
         */
        const val PROBE_LEASE_MS = 30_000L

        /**
         * CT-I07-23.15 [допущение каденса]: how long one early probe per DC suppresses the next.
         * Calibrate against the storm-B journal rhythm; the fail-safe direction is longer.
         */
        const val EARLY_PROBE_LEASE_MS = 30_000L

        /** Only the cooldown shapes (`ws:<dc>`, `tcp:<dc>`) may be probed early - never CF/H2. */
        private val EARLY_PROBE_KEY = Regex("^(ws|tcp):-?\\d+$")
    }
}
