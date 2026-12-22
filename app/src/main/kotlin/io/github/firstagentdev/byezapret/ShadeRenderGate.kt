package io.github.firstagentdev.byezapret

/**
 * F2 (adversarial review 2026-12-21): atomic latest-wins gate for change-driven shade
 * renders. Two emitter threads (main-handler callbacks and the engine-events thread)
 * previously raced a plain `if (fingerprint == last) return … last = fingerprint`
 * compare-then-act, so a stale render could overwrite a fresher one in steady state.
 *
 * Semantics (JVM-tested in ShadeRenderGateTest):
 *  - [begin] stamps each attempt with a monotonic sequence at ENTRY — the later entry
 *    is by definition the fresher intent, so "newest wins" is well-defined even when
 *    the attempts interleave;
 *  - [shouldRender] atomically drops stale attempts (a newer attempt already rendered),
 *    duplicate content (change-driven re-render suppression), and records the winner;
 *  - [reset] forgets the last rendered key so the next attempt must re-render (used
 *    when the notification surface is re-created).
 *
 * Pure Kotlin: no Android types — the JVM-class diagnostic closure compiles it.
 */
internal class ShadeRenderGate<K : Any> {
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    private var lastRenderedSequence = 0L
    private var lastRenderedKey: K? = null

    /** Stamp this render attempt at entry; pass the returned token to [shouldRender]. */
    fun begin(): Long = sequence.incrementAndGet()

    /**
     * Atomically decide whether this attempt may render. Exactly one attempt of a
     * concurrent batch wins — the one entered last ([begin] order) — and only when its
     * key differs from the currently recorded one.
     */
    @Synchronized
    fun shouldRender(attempt: Long, key: K): Boolean {
        if (attempt <= lastRenderedSequence) return false
        if (key == lastRenderedKey) return false
        lastRenderedSequence = attempt
        lastRenderedKey = key
        return true
    }

    /** Forget the recorded key — the next attempt re-renders unconditionally. */
    @Synchronized
    fun reset() {
        lastRenderedKey = null
    }

    /**
     * Re-record [key] after a post ran through [reset] — the poster records what it
     * ACTUALLY rendered so identical follow-up renders stay suppressed (device-20261222T090554Z:
     * unrecorded imperative posts left the gate empty and each state change burst-posted
     * duplicate enqueues until the NMS rate limiter shed one and froze the stale content).
     */
    @Synchronized
    fun markRendered(key: K) {
        lastRenderedKey = key
    }
}
