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

    private class Entry(var failures: Int = 0, var coolingUntilMs: Long = 0L, var proven: Boolean = false)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** False while the route is cooling: the caller must skip the dial instead of paying its timeout. */
    fun allow(key: String): Boolean {
        val entry = entries[key] ?: return true
        return clock() >= entry.coolingUntilMs
    }

    fun onFailure(key: String): Verdict {
        val entry = entries.computeIfAbsent(key) { Entry() }
        synchronized(entry) {
            entry.failures++
            if (entry.failures >= proofFailures) {
                entry.proven = true
                entry.coolingUntilMs = clock() + cooldownMs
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
    }

    companion object {
        /** Three consecutive failures on the same route/DC is the owner's "совсем не работает". */
        const val PROOF_FAILURES = 3

        /** Owner's decision: 5 minutes of silence for a proven-dead route, then one probe. */
        const val COOLDOWN_MS = 5 * 60 * 1000L
    }
}
