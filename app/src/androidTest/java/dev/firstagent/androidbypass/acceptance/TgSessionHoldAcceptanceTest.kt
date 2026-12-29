package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.firstagentdev.byezapret.TgConfigHolder
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgRelayService
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * CT-I07-23.10-A (INV19, device half; adversarial F6 fix): a socket the storm policy held must
 * survive the session's finally untouched - the client observes the connection still open well
 * past the verdict, until the scheduler's delayed close lands. Replaces the restart-smoke
 * selector that previously carried this test id without exercising a held socket at all.
 * DEVICE-ONLY: runs on the owner's physical device / the CI full profile; not run locally.
 */
@RunWith(AndroidJUnit4::class)
class TgSessionHoldAcceptanceTest {

    companion object {
        private val generationCounter = AtomicInteger(7_000)
        private fun nextGeneration(): Int = generationCounter.incrementAndGet()

        /** Garbage that parses as an obf2-shaped init with the wrong secret (BAD_INIT). */
        private fun garbage64(): ByteArray = ByteArray(64) { (it * 31 + 7).toByte() }
    }

    private class MemoryStorage : TgConfigStorage {
        @Volatile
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
            stopped.await(5, TimeUnit.SECONDS)
        } finally {
            TgConfigHolder.resetForTests()
        }
    }

    private fun newReceiver(onResult: (Int, Bundle?) -> Unit): ResultReceiver =
        object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                onResult(resultCode, resultData)
            }
        }

    @Test
    fun heldSocketSurvivesUntilSchedulerClosesIt() {
        val port = 21544
        val config = (TgRelayConfigCodec.validate(
            port = port,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config
        check(configStore.save(config)) { "the test store must persist its fixture" }

        val readyLatch = CountDownLatch(1)
        val readyCode = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            readyCode.set(code)
            readyLatch.countDown()
        }, generation = nextGeneration())
        assertTrue("READY", readyLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, readyCode.get())

        // Ramp the parse-reject ladder to its cap (50 ms x 2^n, cap 1000 ms at streak >= 5):
        // each ramp connection is read as a full garbage init, judged BAD_INIT, then released.
        repeat(8) {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
                socket.getOutputStream().write(garbage64())
                socket.getOutputStream().flush()
                Thread.sleep(60)
            }
        }

        // The probe connection: verdict lands almost immediately, but the held socket must stay
        // open for the ladder delay (~1 s at the cap) - a session-finally close would EOF at once.
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 2_000)
            socket.getOutputStream().write(garbage64())
            socket.getOutputStream().flush()

            socket.soTimeout = 400
            try {
                val read = socket.getInputStream().read()
                fail("the held socket closed right after the verdict (read=$read): INV19 tarpit not engaged")
            } catch (expected: SocketTimeoutException) {
                // Still open 400 ms after the verdict - the scheduler, not the session, owns it.
            }

            socket.soTimeout = 3_000
            val closedByScheduler = runCatching {
                socket.getInputStream().read() == -1
            }.getOrDefault(true)
            assertTrue("the scheduler's delayed close lands after the ladder delay", closedByScheduler)
        }

        assertTrue("the relay is still active after the storm", TgRelayService.isActive)
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
            assertTrue("the listener still accepts after the storm", socket.isConnected)
        }
    }
}
