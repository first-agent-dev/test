package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgRelayService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Level-2 Headless Instrumentation test (no Espresso/UI clicks) for TgRelayService on a real
 * Android 15 device or emulator: verifies FGS contract, loopback TCP bind, rapid Stop->Start
 * reuseAddress, and clean failure on invalid config.
 */
@RunWith(AndroidJUnit4::class)
class TgRelayServiceInstrumentationTest {

    private fun newReceiver(onResult: (Int, Bundle?) -> Unit): ResultReceiver =
        object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                onResult(resultCode, resultData)
            }
        }

    @Test
    fun startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testPort = 11443
        val config = (TgRelayConfigCodec.validate(
            port = testPort,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config

        // 1. Start and wait for RESULT_READY
        val readyLatch1 = CountDownLatch(1)
        val resultCode1 = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            resultCode1.set(code)
            readyLatch1.countDown()
        }, generation = 1)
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
        }, generation = 2)
        assertTrue("Timed out waiting for RESULT_STOPPED #1", stopLatch1.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_STOPPED, stopCode1.get())

        // 4. Rapid restart on the exact same port (verifies reuseAddress & no EADDRINUSE race)
        val readyLatch2 = CountDownLatch(1)
        val resultCode2 = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            resultCode2.set(code)
            readyLatch2.countDown()
        }, generation = 3)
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
        TgRelayService.stop(context, newReceiver { _, _ -> stopLatch2.countDown() }, generation = 4)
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
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testPort = 11444
        val config = (TgRelayConfigCodec.validate(
            port = testPort,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config

        // Two starts back-to-back: the second lands while the first is still binding.
        val ignored = newReceiver { _, _ -> }
        TgRelayService.start(context, config, ignored, generation = 1)
        val readyLatch = CountDownLatch(1)
        val readyCode = AtomicInteger(-1)
        val readyGeneration = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, data ->
            readyCode.set(code)
            readyGeneration.set(data?.getInt(TgRelayService.EXTRA_GENERATION, -1) ?: -1)
            readyLatch.countDown()
        }, generation = 2)
        assertTrue("Timed out waiting for adopted READY", readyLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, readyCode.get())
        assertEquals("READY must carry the adopted generation", 2, readyGeneration.get())
        assertTrue("TgRelayService.isActive should be true", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue(socket.isConnected)
        }

        // Another port while busy: an honest REFUSAL with its own generation, relay untouched.
        // rc17: the code is REFUSED, not FAILED - nothing broke, so the screen must not say "ошибка".
        val otherConfig = (TgRelayConfigCodec.validate(
            port = 11445,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config
        val failedLatch = CountDownLatch(1)
        val failedCode = AtomicInteger(-1)
        val failedGeneration = AtomicInteger(-1)
        TgRelayService.start(context, otherConfig, newReceiver { code, data ->
            failedCode.set(code)
            failedGeneration.set(data?.getInt(TgRelayService.EXTRA_GENERATION, -1) ?: -1)
            failedLatch.countDown()
        }, generation = 3)
        assertTrue("Timed out waiting for REFUSED", failedLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_REFUSED, failedCode.get())
        assertEquals(3, failedGeneration.get())
        assertTrue("relay must still be active after the refused start", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", testPort), 3_000)
            assertTrue("listener on the original port must accept after the refused start", socket.isConnected)
        }

        val stopLatch = CountDownLatch(1)
        TgRelayService.stop(context, newReceiver { _, _ -> stopLatch.countDown() }, generation = 4)
        assertTrue("Timed out waiting for final stop", stopLatch.await(10, TimeUnit.SECONDS))
    }

}
