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

}
