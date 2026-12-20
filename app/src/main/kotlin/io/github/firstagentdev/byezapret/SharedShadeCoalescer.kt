package io.github.firstagentdev.byezapret

/**
 * SLICE-I06-5.2: the shared-shade posting band extracted verbatim from VpnModeService.
 *
 * Contract (pinned by [SharedShadeCoalescerTest]):
 * - a post is dispatched IMMEDIATELY (un-deferred) when it is `immediate`, `urgent`,
 *   the first post ever, or the quiet window since the last actual post has elapsed;
 * - otherwise it becomes the single PENDING item: the newest render wins (older pending
 *   content is dropped — each newer render already carries the burst's merged feedback),
 *   and exactly one deferred flush fires when the bounded quiet window ends;
 * - an urgent one-shot (the Busy notice) bypasses the quiet window even while an item is
 *   pending, so NotificationManager cannot coalesce it away;
 * - [cancel] drops the pending item and its scheduled flush.
 *
 * Deliberately pure Kotlin: scheduling is injected as lambdas over [Runnable], the clock
 * is injected, and deferred dispatch is gated by [deferredEligible] (the host's
 * notificationVisible/!finishStarted gate lives there). No policy/admission/handoff logic.
 * Callers serialize access themselves (VpnModeService hops to the main thread before
 * [post], exactly as the pre-extraction band did).
 */
class SharedShadeCoalescer<T>(
    private val minUpdateIntervalMs: Long,
    private val nowMs: () -> Long,
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val deferredEligible: () -> Boolean = { true },
    private val onPost: (item: T, forceMainForeground: Boolean, deferred: Boolean) -> Unit,
) {
    private var lastPostAtMs = 0L
    private var pending: T? = null

    private val pendingPost = Runnable {
        val latest = pending
        pending = null
        if (latest != null && deferredEligible()) {
            lastPostAtMs = nowMs()
            onPost(latest, false, true)
        }
    }

    fun post(item: T, immediate: Boolean = false, urgent: Boolean = false) {
        val waitMs = minUpdateIntervalMs - (nowMs() - lastPostAtMs)
        if (immediate || urgent || lastPostAtMs == 0L || waitMs <= 0L) {
            removeCallbacks(pendingPost)
            pending = null
            lastPostAtMs = nowMs()
            onPost(item, immediate, false)
            return
        }
        // Bursts while the engine restarts: keep only the newest rendered state and post
        // it after a bounded quiet window (anchored to the last actual post).
        pending = item
        removeCallbacks(pendingPost)
        postDelayed(pendingPost, waitMs)
    }

    fun cancel() {
        pending = null
        removeCallbacks(pendingPost)
    }
}
