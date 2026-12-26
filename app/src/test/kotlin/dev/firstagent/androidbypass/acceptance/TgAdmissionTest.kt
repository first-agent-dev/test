package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgAttemptStage
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.classifyFailureStage
import io.github.firstagentdev.byezapret.TgHandshakeGate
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
        // CZ-34: the ceiling is the *thread* count, never a queue. A bounded queue is how rc5 capped the
        // whole relay at 8 threads (a ThreadPoolExecutor grows past core only when the queue is full):
        // rc4 carried 85 MB in 91 s over 30 long sessions, rc5+ carried 3.9 MB in 291 s over 213 short
        // ones. So the queue must hand work straight to a thread.
        assertEquals("work must never wait in a queue", 0, pool.queue.remainingCapacity())
        assertEquals("core threads are created on demand, like a cached pool", 0, pool.corePoolSize)

        val release = CountDownLatch(1)
        var refused = 0
        var accepted = 0
        try {
            // Way past core + queue + max: the excess has to be refused, not turned into threads.
            repeat(700) {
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

    /**
     * CZ-24: silent sockets must not eat the pool the transfer pumps live in. The gate admits a
     * bounded number of handshakes, refuses the rest quickly, and frees the slot on exit.
     */
    @Test
    fun theHandshakeGateBoundsConcurrentHandshakesAndFreesSlots() {
        val gate = TgHandshakeGate(limit = 3, waitMs = 20)
        assertTrue(gate.tryEnter())
        assertTrue(gate.tryEnter())
        assertTrue(gate.tryEnter())
        assertEquals(3, gate.busy())
        assertFalse("past the limit a silent socket is refused, not queued forever", gate.tryEnter())
        gate.exit()
        assertEquals(2, gate.busy())
        assertTrue("a freed slot is usable again", gate.tryEnter())
        repeat(3) { gate.exit() }
        assertEquals(0, gate.busy())
        assertEquals("the default limit stays generous for one user", 24, TgHandshakeGate.LIMIT)
    }

    @Test
    fun aStormNoticeIsTakenBackOnceTheWindowDrains() {
        var now = 0L
        val window = TgRejectWindow(clock = { now })
        repeat(50) { window.record() }
        assertTrue(window.takeRefresh())
        assertFalse("the notice is not taken back while rejects keep coming", window.takeRestore())

        now += TgRejectWindow.REFRESH_EVERY_MS
        assertFalse("still inside the window", window.takeRestore())

        now += TgRejectWindow.WINDOW_MS + 1
        assertTrue("the storm is over: the stale count has to go", window.takeRestore())
        assertFalse("exactly once", window.takeRestore())
        // After a quiet period the gate stays silent until a new alert.
        assertFalse(window.takeRefresh())
        assertFalse(window.takeRestore())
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

    /**
     * CZ-24 (item 1): a timeout has no phase of its own. Where the caller can prove the phase it is
     * used; where it cannot, the failure stays UNKNOWN instead of being guessed into a phase.
     */
    @Test
    fun aTimeoutIsClassifiedOnlyWhereThePhaseIsProvable() {
        val timeout = java.net.SocketTimeoutException("connect timed out")
        assertEquals(TgAttemptStage.TCP, classifyFailureStage(timeout, timeoutStage = TgAttemptStage.TCP))
        assertEquals("nothing provable stays unproven", TgAttemptStage.UNKNOWN, classifyFailureStage(timeout))

        // A timeout wrapping a TLS failure keeps the inner, proven phase.
        val tlsWrapped = java.io.InterruptedIOException("handshake").apply { initCause(javax.net.ssl.SSLHandshakeException("bad cert")) }
        assertEquals(
            TgAttemptStage.TLS,
            classifyFailureStage(tlsWrapped, timeoutStage = TgAttemptStage.UPGRADE),
        )
        assertEquals(TgAttemptStage.DNS, classifyFailureStage(java.net.UnknownHostException("d.example")))
        assertEquals(TgAttemptStage.TCP, classifyFailureStage(java.net.ConnectException("refused")))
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
