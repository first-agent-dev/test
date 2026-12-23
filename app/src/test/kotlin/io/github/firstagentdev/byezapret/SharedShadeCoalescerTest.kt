package io.github.firstagentdev.byezapret

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-I06-5.1 JVM-primary pin (SLICE-I06-5.2): the shared-shade posting band extracted
 * from VpnModeService. Contract: an urgent one-shot (the Busy notice) bypasses the quiet
 * window even while an item is pending; while pending, the newest rendered state wins —
 * content with its merged feedback — and exactly one deferred flush fires when the bounded
 * quiet window (anchored to the last actual post) ends. No Android types: the Scheduler
 * surface is plain lambdas over Runnable, the clock is injected.
 */
class SharedShadeCoalescerTest {

    private data class Post(val content: String, val feedback: List<String>)

    private class Harness(val windowMs: Long = 1_000L, val deferredEligible: () -> Boolean = { true }) {
        var clock = 0L
        val scheduled = ArrayDeque<Pair<Runnable, Long>>()
        val posts = mutableListOf<Triple<Post, Boolean, Boolean>>() // item, forceMainForeground, deferred

        val coalescer = SharedShadeCoalescer<Post>(
            minUpdateIntervalMs = windowMs,
            nowMs = { clock },
            postDelayed = { r, ms -> scheduled.addLast(r to (clock + ms)) },
            removeCallbacks = { r -> scheduled.removeAll { it.first === r } },
            deferredEligible = deferredEligible,
            onPost = { item, force, deferred -> posts.add(Triple(item, force, deferred)) },
        )
    }

    @Test
    fun urgentOneShotBypassesQuietWindowWhilePendingKeepsNewestAndMergesFeedback() {
        val h = Harness()

        // First post ever (clock starts at 1: the device boots past the 0-sentinel):
        // bypasses the window and flushes immediately (not deferred).
        h.clock = 1
        h.coalescer.post(Post("first", listOf("fb0")))
        assertEquals(listOf(Triple(Post("first", listOf("fb0")), false, false)), h.posts)

        // Burst inside the quiet window: nothing flushes; the single pending item keeps
        // the NEWEST render (content + its merged feedback) and one flush stays scheduled,
        // anchored to the last actual post (t=1001), re-armed with the remaining wait.
        h.clock = 100
        h.coalescer.post(Post("second", listOf("fb1")))
        h.clock = 200
        h.coalescer.post(Post("third", listOf("fb1", "fb2")))
        assertEquals(1, h.posts.size)
        assertEquals(1, h.scheduled.size)
        assertEquals(1001L, h.scheduled.single().second)

        // Deferred flush delivers the newest payload with its merged feedback.
        h.clock = 1001
        h.scheduled.removeFirst().first.run()
        assertEquals(Triple(Post("third", listOf("fb1", "fb2")), false, true), h.posts.last())

        // While another item is pending, an urgent one-shot bypasses the quiet window
        // and flushes NOW — NotificationManager must not coalesce the Busy notice away.
        h.clock = 1100
        h.coalescer.post(Post("fourth", listOf("fb3")))
        assertEquals(2, h.posts.size)
        val stalePendingFlush = h.scheduled.single().first
        h.clock = 1150
        h.coalescer.post(Post("busy", listOf("fb4")), urgent = true)
        assertEquals(Triple(Post("busy", listOf("fb4")), false, false), h.posts.last())

        // The superseded pending flush is cancelled and, even if fired, posts nothing stale.
        assertTrue(h.scheduled.isEmpty())
        stalePendingFlush.run()
        assertEquals(3, h.posts.size)

        // immediate maps to forceMainForeground on the un-deferred path.
        h.clock = 3000
        h.coalescer.post(Post("imm", emptyList()), immediate = true)
        assertEquals(Triple(Post("imm", emptyList()), true, false), h.posts.last())
    }

    /** Supporting pin (review round 2): the host gate drop and cancel() contract edges. */
    @Test
    fun deferredGateDropAndCancelLeaveNoStaleFlushAndDoNotAdvanceTheWindow() {
        var eligible = true
        val h = Harness(deferredEligible = { eligible })
        h.clock = 1
        h.coalescer.post(Post("first", emptyList()))
        h.clock = 100
        h.coalescer.post(Post("second", emptyList()))
        assertEquals(1, h.scheduled.size)

        // Gate closed at fire time: the deferred flush drops silently and the window
        // timestamp does NOT advance (verbatim VpnModeService semantics).
        eligible = false
        h.clock = 1001
        h.scheduled.removeFirst().first.run()
        assertEquals(1, h.posts.size)

        // So the next regular post is IMMEDIATE — the window stays anchored to the last
        // ACTUAL post (t=1), never to the dropped flush.
        h.clock = 1002
        h.coalescer.post(Post("third", emptyList()))
        assertEquals(Triple(Post("third", emptyList()), false, false), h.posts.last())

        // cancel() (releaseShadeForeground/onDestroy path) drops the pending item and
        // its scheduled flush: nothing stale fires afterwards.
        eligible = true
        h.clock = 1100
        h.coalescer.post(Post("fourth", emptyList()))
        assertEquals(2, h.posts.size)
        val stalePendingFlush = h.scheduled.single().first
        h.coalescer.cancel()
        assertTrue(h.scheduled.isEmpty())
        stalePendingFlush.run()
        assertEquals(2, h.posts.size)
    }
}
