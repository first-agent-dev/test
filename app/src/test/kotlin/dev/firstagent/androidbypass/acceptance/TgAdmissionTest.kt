package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRejectWindow
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgSessionExecutors
import io.github.firstagentdev.byezapret.TgStartupRefusal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-24 (batch 2): a hostile local client must not be able to grow the relay without a ceiling, and
 * what it causes must be visible outside the diagnostics screen. Plus the startup refusal contract:
 * a config that cannot run is reported by name, so the screen never waits in STARTING.
 */
class TgAdmissionTest {

    @Test
    fun theSessionPoolHasACeilingAndRefusesInsteadOfGrowing() {
        val pool = TgSessionExecutors.newBounded()
        assertEquals(TgSessionExecutors.MAX_THREADS, pool.maximumPoolSize)
        assertEquals(TgSessionExecutors.QUEUE_CAPACITY, pool.queue.remainingCapacity())

        val release = CountDownLatch(1)
        var refused = 0
        var accepted = 0
        try {
            // Way past core + queue + max: the excess has to be refused, not turned into threads.
            repeat(400) {
                try {
                    pool.execute { release.await(5, TimeUnit.SECONDS) }
                    accepted++
                } catch (_: RejectedExecutionException) {
                    refused++
                }
            }
            assertTrue("the pool must refuse past its ceiling, refused=$refused", refused > 0)
            assertTrue(accepted > 0)
            assertTrue(
                "threads must stay under the ceiling: ${pool.largestPoolSize}",
                pool.largestPoolSize <= TgSessionExecutors.MAX_THREADS,
            )
            // The bound is real: a cached pool would have made 400 threads here.
            assertTrue("no unbounded growth expected, was ${pool.largestPoolSize}", pool.largestPoolSize < 400)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun rejectsAreCountedInARollingMinuteAndRedrawsAreRateLimited() {
        var now = 1_000L
        val window = TgRejectWindow(clock = { now })

        repeat(3) { window.record() }
        assertEquals(3, window.lastMinute())
        assertEquals(3L, window.total())
        assertTrue("the first refresh is due immediately", window.takeRefresh())
        assertFalse("a redraw per rejected socket is exactly what this prevents", window.takeRefresh())

        now += TgRejectWindow.REFRESH_EVERY_MS
        assertTrue(window.takeRefresh())
        assertFalse(window.takeRefresh())

        now += TgRejectWindow.WINDOW_MS + 1
        assertEquals("the window rolls, the total does not", 0, window.lastMinute())
        assertEquals(3L, window.total())
        assertFalse("nothing to redraw when the window is empty", window.takeRefresh())
    }

    @Test
    fun startupRefusalNamesTheStateAndIsNullForARunnableConfig() {
        val config = (io.github.firstagentdev.byezapret.TgRelayConfigCodec.validate(
            port = TgRelayConfig.DEFAULT_PORT,
            secretHex = "0123456789abcdef0123456789abcdef",
        ) as TgConfigValidation.Accepted).config
        assertNull(TgStartupRefusal.of(TgConfigValidation.Accepted(config)))

        val oldSchema = TgStartupRefusal.of(TgConfigValidation.OldSchema(2))
        assertNotNull(oldSchema)
        assertTrue("the text must name the version", "schemaVersion=2" in oldSchema!!)
        assertTrue("the text must say the secret survived", "секрет не изменён" in oldSchema)

        assertEquals(
            "Порт TG-прокси должен быть в диапазоне 1024..65535",
            TgStartupRefusal.of(TgConfigValidation.Rejected("Порт TG-прокси должен быть в диапазоне 1024..65535")),
        )
    }
}
