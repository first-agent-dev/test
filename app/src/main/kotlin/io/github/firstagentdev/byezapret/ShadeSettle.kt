package io.github.firstagentdev.byezapret

/**
 * Posts the last render of the shared notification once more when the renders stop.
 *
 * Android drops updates of a shown notification above about 5 per second and does not tell the
 * app. An engine restart renders faster than that, so the shade could keep the old «Next» button,
 * which is bound to the previous run and does nothing.
 *
 * Renders themselves are never delayed. Call from one thread.
 */
class ShadeSettle<T : Any>(
    private val postDelayed: (Runnable, Long) -> Unit,
    private val removeCallbacks: (Runnable) -> Unit,
    private val repost: (T) -> Unit,
) {
    private var last: T? = null

    private val settled = Runnable {
        val item = last
        last = null
        if (item != null) repost(item)
    }

    fun posted(item: T) {
        last = item
        removeCallbacks(settled)
        postDelayed(settled, SETTLE_MS)
    }

    fun cancel() {
        last = null
        removeCallbacks(settled)
    }

    companion object {
        /** After 0.67 s without an update Android accepts the next one, whatever came before. */
        const val SETTLE_MS = 1_000L
    }
}
