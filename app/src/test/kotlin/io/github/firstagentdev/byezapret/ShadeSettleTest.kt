package io.github.firstagentdev.byezapret

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * TEST-I06-5.1: whatever Android drops, the last render of a burst ends up in the shade.
 *
 * [Shade] repeats the limit of NotificationManagerService (Android 15): an update of a shown
 * notification is dropped while the package's rate is above 5 per second, and the app is not told.
 */
class ShadeSettleTest {
    private class Shade {
        var shown: String? = null
        val accepted = mutableListOf<String>()
        private var lastAt: Long? = null
        private var interval = 1000.0

        fun update(content: String, now: Long) {
            val last = lastAt
            if (last != null) {
                val next = 0.7 * interval + 0.3 * maxOf((now - last) / 1000.0, 0.0005)
                if (1.0 / next > 5.0) return
                interval = next
            }
            lastAt = now
            shown = content
            accepted += content
        }
    }

    private class Main {
        val shade = Shade()
        var now = 0L
        var reposts = 0
        private val due = mutableListOf<Pair<Runnable, Long>>()
        val settle = ShadeSettle<String>(
            postDelayed = { task, delay -> due += task to now + delay },
            removeCallbacks = { task -> due.removeAll { it.first === task } },
            repost = {
                reposts++
                shade.update(it, now)
            },
        )

        fun render(content: String, at: Long) {
            runUntil(at)
            shade.update(content, now)
            settle.posted(content)
        }

        fun runUntil(at: Long) {
            while (true) {
                val next = due.filter { it.second <= at }.minByOrNull { it.second } ?: break
                due.remove(next)
                now = next.second
                next.first.run()
            }
            now = at
        }
    }

    /** When the app rendered in CI run 51375644894, in ms; the last nine are the engine restart. */
    private val renders = listOf<Long>(
        0, 11814, 11885, 11985, 12332, 12430, 17736, 17772, 17907, 18013, 19508, 19988, 20016, 20138, 20154, 22424,
        22857, 22878, 22964, 22987, 25260, 25479, 25511, 25558, 25578, 25590, 26005, 26011, 26025, 26101, 26128, 26148,
    )

    @Test
    fun theLastRenderOfABurstReachesTheShade() {
        val withoutRepost = Shade()
        renders.forEach { withoutRepost.update("render at $it", it) }
        assertEquals("the system drops the last render", "render at 26128", withoutRepost.shown)

        val main = Main()
        renders.forEach { main.render("render at $it", it) }
        main.runUntil(26_148 + ShadeSettle.SETTLE_MS)
        assertEquals("render at 26148", main.shade.shown)

        assertEquals("reposts: one per pause of at least a second", 6, main.reposts)
    }

    @Test
    fun aLongFastBurstGetsOneRepostAndItIsNotDropped() {
        val main = Main()
        repeat(3_000) { main.render("render $it", it.toLong()) }
        assertEquals("no repost while renders go on", 0, main.reposts)

        main.runUntil(60_000)
        assertEquals("render 2999", main.shade.shown)
        assertEquals(1, main.reposts)
    }

    @Test
    fun nothingIsPostedAfterTheNotificationIsReleased() {
        val main = Main()
        main.render("running", 0)
        main.settle.cancel()
        main.runUntil(60_000)
        assertEquals(listOf("running"), main.shade.accepted)
    }
}
