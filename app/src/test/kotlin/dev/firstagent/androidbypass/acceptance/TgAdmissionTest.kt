package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgAttemptStage
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.classifyFailureStage
import io.github.firstagentdev.byezapret.TgHandshakeGate
import io.github.firstagentdev.byezapret.TgRejectReason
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
        repeat(50) { window.record(TgRejectReason.BAD_INIT) }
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

        repeat(3) { window.record(TgRejectReason.BAD_INIT) }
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
     * rc13 regression witness for the crash the owner hit three times on 2026-12-27: the window was an
     * unsynchronized `ArrayDeque` written by every session thread at once, and at ~470 rejects/s the
     * unboxing in `trim()` threw `NullPointerException` on `tg-relay-session` and took the process with
     * it. A reject counter must survive any number of threads doing both - counting and asking - and it
     * must still count exactly.
     */
    @Test
    fun aStormFromManyThreadsNeitherThrowsNorLosesRejects() {
        var now = 1_000L
        val window = TgRejectWindow(clock = { now })
        val threads = 8
        // Each writer does enough work that the threads genuinely overlap: a short loop can finish
        // before its neighbours start, and a race that never overlaps proves nothing.
        val perThread = 100_000
        val start = java.util.concurrent.CountDownLatch(1)
        val readersStop = java.util.concurrent.atomic.AtomicBoolean(false)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()

        val readers = (0 until 2).map {
            Thread {
                start.await()
                while (!readersStop.get()) {
                    try {
                        window.lastMinute()
                        window.reasons()
                        window.takeRefresh()
                        window.takeRestore()
                        window.takeOwnerReport()
                    } catch (failure: Throwable) {
                        failures += failure
                    }
                }
            }
        }
        val writers = (0 until threads).map {
            Thread {
                start.await()
                repeat(perThread) {
                    try {
                        window.record(TgRejectReason.BAD_INIT)
                    } catch (failure: Throwable) {
                        failures += failure
                    }
                }
            }
        }
        readers.forEach { it.start() }
        writers.forEach { it.start() }
        start.countDown()
        writers.forEach { it.join() }
        readersStop.set(true)
        readers.forEach { it.join() }

        assertTrue("no reader or writer may throw: ${failures.firstOrNull()}", failures.isEmpty())
        assertEquals((threads * perThread).toLong(), window.total())
        assertEquals("every reject stays inside one window", threads * perThread, window.lastMinute())
        assertEquals(threads * perThread, window.reasons()[TgRejectReason.BAD_INIT])
        // Keep the clock moving only after the storm: the window is time-based, not count-based.
        now += TgRejectWindow.WINDOW_MS + 1_000L
        assertEquals("the window rolls over", 0, window.lastMinute())
        assertTrue(window.reasons().isEmpty())
    }

    /**
     * rc13: the owner line in the journal is written once per interval. rc12 gated the sample and not
     * the write, so 43 654 rejects became 43 654 lines (3.8 MB in 138 s) and pushed the session lines
     * out of the file the log exists for.
     */
    @Test
    fun theOwnerLineIsWrittenOncePerIntervalWhateverTheRejectRateIs() {
        var now = 1_000L
        val window = TgRejectWindow(clock = { now })
        var written = 0
        repeat(5_000) {
            window.record(TgRejectReason.BAD_INIT)
            if (window.takeOwnerReport()) written++
        }
        assertEquals("one line for one storm, not one per socket", 1, written)

        now += TgRejectWindow.OWNER_EVERY_MS - 1
        assertFalse(window.takeOwnerReport())
        now += 1
        assertTrue("the next interval is due", window.takeOwnerReport())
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
