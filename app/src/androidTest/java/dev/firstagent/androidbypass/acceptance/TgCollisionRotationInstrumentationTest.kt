package dev.firstagent.androidbypass.acceptance

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.TgConfigHolder
import io.github.firstagentdev.byezapret.TgConfigStorage
import io.github.firstagentdev.byezapret.TgConfigStore
import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.TgRelayService
import java.net.InetSocketAddress
import java.net.Socket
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
 * CT-I07-23.8-A (INV18, device half): a storm of obf2-shaped garbage with zero accepted parses
 * rotates the listener n -> n+1 behind the scenes - the rotated port is persisted (read-back),
 * the secret is unchanged, and the notification's connect button opens MainActivity with the
 * open-connect extra, which runs the same connect flow as the button on the screen.
 * DEVICE-ONLY: runs on the owner's physical device / the CI full profile; the local JVM gate
 * stays honest about not having executed it.
 */
@RunWith(AndroidJUnit4::class)
class TgCollisionRotationInstrumentationTest {

    companion object {
        private val generationCounter = AtomicInteger(5_000)
        private fun nextGeneration(): Int = generationCounter.incrementAndGet()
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
    private lateinit var storage: MemoryStorage
    private lateinit var configStore: TgConfigStore

    @Before
    fun setUpStore() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        storage = MemoryStorage()
        configStore = TgConfigStore(storage)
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

    private fun newConfig(port: Int): TgRelayConfig {
        val config = (TgRelayConfigCodec.validate(
            port = port,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config
        check(configStore.save(config)) { "the test store must persist its fixture" }
        return config
    }

    /** Polls until [check] holds or the deadline passes; returns the last reading. */
    private fun <T> awaitUntil(deadlineMs: Long, check: () -> T?): T {
        val deadline = System.currentTimeMillis() + deadlineMs
        while (System.currentTimeMillis() < deadline) {
            check()?.let { return it }
            Thread.sleep(100)
        }
        fail("deadline ${deadlineMs} ms exceeded")
        throw IllegalStateException("unreachable")
    }

    @Test
    fun badInitStormRotatesPortPersistsAndConnectActionOpensMainActivity() {
        val startPort = 21543
        val config = newConfig(startPort)

        val readyLatch = CountDownLatch(1)
        val readyCode = AtomicInteger(-1)
        TgRelayService.start(context, config, newReceiver { code, _ ->
            readyCode.set(code)
            readyLatch.countDown()
        }, generation = nextGeneration())
        assertTrue("READY", readyLatch.await(10, TimeUnit.SECONDS))
        assertEquals(TgRelayService.RESULT_READY, readyCode.get())

        // The stale-entry storm: more obf2-shaped garbage than any real client would send,
        // zero accepted parses - INV18's collision picture.
        val stormPort = startPort
        val sender = Thread {
            val deadline = System.currentTimeMillis() + 90_000
            while (System.currentTimeMillis() < deadline) {
                runCatching {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress("127.0.0.1", stormPort), 2_000)
                        socket.getOutputStream().write(ByteArray(64) { (it * 31 + 7).toByte() })
                        socket.getOutputStream().flush()
                        Thread.sleep(5)
                    }
                }
            }
        }.apply { isDaemon = true; start() }

        // The rotation must persist the new port with read-back (persisted=true).
        val rotatedPort = awaitUntil(75_000) {
            val stored = configStore.load()
            val port = (stored as? TgConfigValidation.Accepted)?.config?.port
            if (port != null && port != startPort) port else null
        }
        assertEquals("rotation steps to the next port", startPort + 1, rotatedPort)

        // The new port serves; the old one is closed.
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", rotatedPort), 3_000)
            assertTrue("the rotated port accepts", socket.isConnected)
        }
        Thread.sleep(300)
        val oldClosed = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", startPort), 1_000)
                socket.isConnected
            }
        }.getOrDefault(false)
        assertTrue("the old port is closed after the swap", !oldClosed)

        // The secret never changed (INV18.3): the persisted config carries the same secretHex.
        val persisted = (configStore.load() as TgConfigValidation.Accepted).config
        assertEquals(config.secretHex, persisted.secretHex)

        sender.interrupt()

        // The notice's button, witnessed for real (adversarial F6 fix): the FGS notification must
        // CARRY the connect action while the notice is pending; sending its PendingIntent must
        // deliver MainActivity with the open-connect extra. (The pre-fix version of this test
        // launched its own hand-built intent and so witnessed nothing about the notification.)
        val app = context.applicationContext as Application
        val extraSeen = java.util.concurrent.atomic.AtomicBoolean(false)
        val capture = object : Application.ActivityLifecycleCallbacks {
            private fun see(activity: android.app.Activity) {
                if (activity is MainActivity &&
                    activity.intent?.getBooleanExtra(TgRelayService.EXTRA_OPEN_CONNECT, false) == true
                ) {
                    extraSeen.set(true)
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: Bundle?) = see(activity)
            override fun onActivityStarted(activity: android.app.Activity) = see(activity)
            override fun onActivityResumed(activity: android.app.Activity) = see(activity)
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) {}
        }
        app.registerActivityLifecycleCallbacks(capture)
        try {
            val expectedTitle = context.getString(R.string.connect_telegram)
            val action = awaitUntil(20_000) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return@awaitUntil null
                nm.activeNotifications
                    .firstOrNull { it.packageName == context.packageName }
                    ?.notification?.actions
                    ?.firstOrNull { it.title?.toString() == expectedTitle }
            }
            action.actionIntent.send()
            awaitUntil(15_000) { if (extraSeen.get()) true else null }
            assertTrue("MainActivity received the open-connect extra from the shade button", extraSeen.get())
        } finally {
            app.unregisterActivityLifecycleCallbacks(capture)
        }
    }
}
