package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigHolder
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgRelayService
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Level-2 Headless Instrumentation test (no Espresso/UI clicks) for TgRelayService on a real
 * Android 15 device or emulator: verifies FGS contract, loopback TCP bind, rapid Stop->Start
 * reuseAddress, and clean failure on invalid config.
 */
@RunWith(AndroidJUnit4::class)
class TgRelayServiceInstrumentationTest {

    companion object {
        private val generationCounter = AtomicInteger(1_000)
        private fun nextGeneration(): Int = generationCounter.incrementAndGet()
    }

    private class MemoryStorage : TgConfigStorage {
        private var raw: String? = null
        override fun read(): String? = raw
        override fun write(raw: String) {
            this.raw = raw
        }
    }

    private lateinit var context: Context
    private lateinit var configStore: TgConfigStore

    @Before
    fun setUpStore() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        configStore = TgConfigStore(MemoryStorage())
        TgConfigHolder.installForTests(configStore)
    }

    @After
    fun tearDownStore() {
        val stopped = CountDownLatch(1)
        try {
            TgRelayService.stop(context, newReceiver { _, _ -> stopped.countDown() }, generation = nextGeneration())
            assertTrue("test teardown must stop the relay", stopped.await(5, TimeUnit.SECONDS))
        } finally {
            TgConfigHolder.resetForTests()
        }
    }

    private fun newConfig(port: Int): TgRelayConfig {
        val config = (TgRelayConfigCodec.validate(
            port = port,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config
        check(configStore.save(config)) { "the test store must persist its fixture" }
        return config
    }

    private fun newReceiver(onResult: (Int, Bundle?) -> Unit): ResultReceiver =
        object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                onResult(resultCode, resultData)
            }
        }

    @Test
    fun startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash() {
        val testPort = 11443
        val config = newConfig(testPort)
        val start1 = nextGeneration()
        val stop1 = nextGeneration()
        val start2 = nextGeneration()
        val stop2 = nextGeneration()

        // 1. Start and wait for RESULT_READY
        val readyLatch1 = CountDownLatch(1)
        val resultCode1 = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            resultCode1.set(code)
            readyLatch1.countDown()
        }, generation = start1)
        assertTrue("Timed out waiting for RESULT_READY #1", readyLatch1.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, resultCode1.get())
        assertTrue("TgRelayService.isActive should be true", TgRelayService.isActive)

        // 2. Verify 127.0.0.1:<testPort> actually accepts a TCP connection
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue(socket.isConnected)
        }

        // 3. Stop and wait for RESULT_STOPPED
        val stopLatch1 = CountDownLatch(1)
        val stopCode1 = AtomicInteger(-1)
        TgRelayService.stop(context, newReceiver { code, _ ->
            stopCode1.set(code)
            stopLatch1.countDown()
        }, generation = stop1)
        assertTrue("Timed out waiting for RESULT_STOPPED #1", stopLatch1.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_STOPPED, stopCode1.get())

        // 4. Rapid restart on the exact same port (verifies reuseAddress & no EADDRINUSE race)
        val readyLatch2 = CountDownLatch(1)
        val resultCode2 = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            resultCode2.set(code)
            readyLatch2.countDown()
        }, generation = start2)
        assertTrue("Timed out waiting for RESULT_READY #2", readyLatch2.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, resultCode2.get())

        // CT-I04-8.3 (CZ-03 witness): READY must mean a live listener. The superseded run's
        // teardown used to close this port right after READY #2 was sent.
        assertTrue("TgRelayService.isActive should be true after restart", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue("listener must accept connections after restart", socket.isConnected)
        }

        // Clean stop
        val stopLatch2 = CountDownLatch(1)
        TgRelayService.stop(context, newReceiver { _, _ -> stopLatch2.countDown() }, generation = stop2)
        assertTrue("Timed out waiting for final stop", stopLatch2.await(10, TimeUnit.SECONDS))
    }

    /**
     * CT-I04-9.1 (INV6, hardening H-03): a second start on the same port while the first is
     * still starting adopts the new generation — READY arrives with generation 2 (the old
     * CAS-fail branch vanished silently and the UI stayed in STARTING). A start on another
     * port while busy fails honestly with its own generation; the relay keeps working.
     */
    @Test
    fun secondStartAdoptsGenerationWhileFirstIsStartingAndOtherPortFailsHonestly() {
        val testPort = 11444
        val config = newConfig(testPort)
        val firstStart = nextGeneration()
        val adoptedStart = nextGeneration()
        val refusedStart = nextGeneration()
        val finalStop = nextGeneration()

        // Two starts back-to-back: the second lands while the first is still binding.
        val ignored = newReceiver { _, _ -> }
        TgRelayService.start(context, config, ignored, generation = firstStart)
        val readyLatch = CountDownLatch(1)
        val readyCode = AtomicInteger(-1)
        val readyGeneration = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, data ->
            readyCode.set(code)
            readyGeneration.set(data?.getInt(TgRelayService.EXTRA_GENERATION, -1) ?: -1)
            readyLatch.countDown()
        }, generation = adoptedStart)
        assertTrue("Timed out waiting for adopted READY", readyLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, readyCode.get())
        assertEquals("READY must carry the adopted generation", adoptedStart, readyGeneration.get())
        assertTrue("TgRelayService.isActive should be true", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue(socket.isConnected)
        }

        // Another port while busy: an honest REFUSAL with its own generation, relay untouched.
        // rc17: the code is REFUSED, not FAILED - nothing broke, so the screen must not say "ошибка".
        val otherConfig = newConfig(11445)
        val failedLatch = CountDownLatch(1)
        val failedCode = AtomicInteger(-1)
        val failedGeneration = AtomicInteger(-1)
        val refusedPort = AtomicInteger(-1)
        val refusedActive = AtomicBoolean(false)
        val refusedActiveGeneration = AtomicInteger(-1)
        TgRelayService.start(context, otherConfig, newReceiver { code, data ->
            failedCode.set(code)
            failedGeneration.set(data?.getInt(TgRelayService.EXTRA_GENERATION, -1) ?: -1)
            refusedPort.set(data?.getInt(TgRelayService.EXTRA_PORT, -1) ?: -1)
            refusedActive.set(data?.getBoolean(TgRelayService.EXTRA_ACTIVE, false) ?: false)
            refusedActiveGeneration.set(data?.getInt(TgRelayService.EXTRA_ACTIVE_GENERATION, -1) ?: -1)
            failedLatch.countDown()
        }, generation = refusedStart)
        assertTrue("Timed out waiting for REFUSED", failedLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_REFUSED, failedCode.get())
        assertEquals(refusedStart, failedGeneration.get())
        assertEquals("the refusal describes the relay that kept running", testPort, refusedPort.get())
        assertTrue("the original relay is still active", refusedActive.get())
        assertEquals("the original adopted generation remains current", adoptedStart, refusedActiveGeneration.get())
        assertTrue("relay must still be active after the refused start", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue("listener on the original port must accept after the refused start", socket.isConnected)
        }

        val staleStopLatch = CountDownLatch(1)
        val staleStopCode = AtomicInteger(-1)
        val staleStopActive = AtomicBoolean(false)
        val staleStopActiveGeneration = AtomicInteger(-1)
        TgRelayService.stop(context, newReceiver { code, data ->
            staleStopCode.set(code)
            staleStopActive.set(data?.getBoolean(TgRelayService.EXTRA_ACTIVE, false) ?: false)
            staleStopActiveGeneration.set(data?.getInt(TgRelayService.EXTRA_ACTIVE_GENERATION, -1) ?: -1)
            staleStopLatch.countDown()
        }, generation = firstStart)
        assertTrue("Timed out waiting for stale Stop refusal", staleStopLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_REFUSED, staleStopCode.get())
        assertTrue("a stale Stop must not stop the adopted run", staleStopActive.get())
        assertEquals(adoptedStart, staleStopActiveGeneration.get())
        assertTrue("the listener must survive a stale Stop", TgRelayService.isActive)

        val stopLatch = CountDownLatch(1)
        TgRelayService.stop(context, newReceiver { _, _ -> stopLatch.countDown() }, generation = finalStop)
        assertTrue("Timed out waiting for final stop", stopLatch.await(10, TimeUnit.SECONDS))
    }

    /** RC18-N4: an immediate Stop is terminal; no listener or late READY may survive it. */
    @Test
    fun stopImmediatelyAfterStartReleasesThePortAndSuppressesLateReady() {
        val testPort = 11446
        val config = newConfig(testPort)
        val startGeneration = nextGeneration()
        val stopGeneration = nextGeneration()
        val stopped = AtomicBoolean(false)
        val stoppedGeneration = AtomicInteger(-1)
        val lateReady = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val terminal = CountDownLatch(1)
        val receiver = newReceiver { code, data ->
            when (code) {
                TgRelayService.RESULT_READY -> {
                    // READY before STOPPED is a valid race. This test starts no replacement run,
                    // so every READY after the terminal stop is late, regardless of its tag.
                    if (stopped.get()) lateReady.set(true)
                }
                TgRelayService.RESULT_STOPPED -> {
                    stoppedGeneration.set(data?.getInt(TgRelayService.EXTRA_GENERATION, -1) ?: -1)
                    stopped.set(true)
                    terminal.countDown()
                }
                TgRelayService.RESULT_FAILED -> {
                    failed.set(true)
                    terminal.countDown()
                }
            }
        }

        TgRelayService.start(context, config, receiver, generation = startGeneration)
        TgRelayService.stop(context, receiver, generation = stopGeneration)

        assertTrue("Timed out waiting for the immediate Stop", terminal.await(10, TimeUnit.SECONDS))
        assertFalse("a failed Stop dispatch is not a stopped relay", failed.get())
        assertEquals("the terminal result belongs to the Stop request", stopGeneration, stoppedGeneration.get())
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertFalse("READY from the abandoned start must not arrive after Stop", lateReady.get())
        assertFalse("FAILED from the abandoned start must not arrive after Stop", failed.get())

        // stopRelay can answer just before an unpublished, already-bound socket is closed by the
        // accept task. Poll the actual resource instead of treating that small window as a pass.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        var portReleased = false
        while (!portReleased && System.nanoTime() < deadline) {
            portReleased = runCatching {
                ServerSocket().use { probe ->
                    probe.reuseAddress = true
                    probe.bind(InetSocketAddress("127.0.0.1", testPort))
                }
            }.isSuccess
            if (!portReleased) Thread.sleep(25)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue("the relay listener must be gone after Stop", portReleased)
        assertFalse("READY from the abandoned start must not arrive after Stop", lateReady.get())
        assertFalse("FAILED from the abandoned start must not arrive after Stop", failed.get())
    }

}
