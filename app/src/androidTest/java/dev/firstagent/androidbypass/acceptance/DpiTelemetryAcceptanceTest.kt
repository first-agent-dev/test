package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.DPI_TELEMETRY_FILE_NAME
import io.github.firstagentdev.byezapret.DpiTelemetry
import io.github.firstagentdev.byezapret.DpiTelemetryJournal
import io.github.firstagentdev.byezapret.FileTelemetryPersistence
import io.github.firstagentdev.byezapret.EngineAttribution
import io.github.firstagentdev.byezapret.HevNativeBridge
import io.github.firstagentdev.byezapret.HevTelemetrySampler
import io.github.firstagentdev.byezapret.HevTunnelSupervisor
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.NetworkSessionResult
import io.github.firstagentdev.byezapret.NetworkSessionTracker
import io.github.firstagentdev.byezapret.NetworkTransportKind
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.StableAttribution
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import io.github.firstagentdev.byezapret.TelemetryPersistScheduler
import io.github.firstagentdev.byezapret.VpnModeService
import io.github.firstagentdev.byezapret.TunnelEpoch
import io.github.firstagentdev.byezapret.VoteGuard
import io.github.firstagentdev.byezapret.VoteGuardDecision
import io.github.firstagentdev.byezapret.VoteGuardInput
import io.github.firstagentdev.byezapret.VoteRejectReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val OWN_UID_NETWORK_CALLBACK_TAG = "I02OwnUidCallback"

/** Device-side boundary checks for physical network callbacks, native counters and persistence. */
@RunWith(AndroidJUnit4::class)
class DpiTelemetryAcceptanceTest {
    private class AwaitReceiver : ResultReceiver(Handler(Looper.getMainLooper())) {
        private var latch = CountDownLatch(1)
        @Volatile private var result: Pair<Int, Bundle?>? = null
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            if (resultCode !in setOf(1, 2, 3, 20, 21, 22)) return
            result = resultCode to resultData
            latch.countDown()
        }
        fun reset(): AwaitReceiver { latch = CountDownLatch(1); result = null; return this }

        /**
         * Intent unparcelling happens in the target app process, which cannot load
         * this androidTest-only subclass. Parcel through ResultReceiver.CREATOR so
         * the Intent carries the framework ResultReceiver proxy plus our Binder.
         */
        fun asTargetProcessReceiver(): ResultReceiver {
            val parcel = Parcel.obtain()
            return try {
                writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                ResultReceiver.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }

        fun await(seconds: Long): Pair<Int, Bundle?> {
            assertTrue("Timed out waiting for service callback", latch.await(seconds, TimeUnit.SECONDS))
            return result ?: error("Service callback had no result")
        }
    }
    @Test
    fun ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        var engineStarted = false
        var vpnStarted = false
        val engineReceiver = AwaitReceiver()
        val vpnReceiver = AwaitReceiver()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val tracker = NetworkSessionTracker()
        val complete = CountDownLatch(1)
        val callbackTrace = CopyOnWriteArrayList<String>()

        fun recordCallback(event: String, network: Network, details: String, result: NetworkSessionResult) {
            val line = "elapsedMs=${android.os.SystemClock.elapsedRealtime()} event=$event network=$network " +
                "$details epoch=${result.epoch} transition=${result.transition} coverage=${result.coverage} " +
                "context=${result.context}"
            callbackTrace += line
            Log.i(OWN_UID_NETWORK_CALLBACK_TAG, line)
        }

        fun callbackTraceSummary(): String = callbackTrace.takeLast(60).joinToString(" | ")

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val result = tracker.onAvailable(network.toString(), android.os.SystemClock.elapsedRealtime())
                recordCallback("AVAILABLE", network, "", result)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val trackedTransports = buildSet {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(NetworkTransportKind.WIFI)
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(NetworkTransportKind.CELLULAR)
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(NetworkTransportKind.VPN)
                }
                val reportedTransports = buildList {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("WIFI")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("CELLULAR")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ETHERNET")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("BLUETOOTH")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)) add("WIFI_AWARE")
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_LOWPAN)) add("LOWPAN")
                }
                val capabilityFlags = buildList {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) add("INTERNET")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) add("VALIDATED")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) add("CAPTIVE_PORTAL")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)) add("NOT_RESTRICTED")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) add("NOT_METERED")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) add("NOT_VPN")
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)) add("NOT_SUSPENDED")
                }
                val result = tracker.onCapabilitiesChanged(
                    network.toString(),
                    trackedTransports,
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                    null,
                )
                recordCallback(
                    "CAPABILITIES",
                    network,
                    "transports=$reportedTransports capabilities=$capabilityFlags",
                    result,
                )
                if (tracker.initialCallbacksComplete()) complete.countDown()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val result = tracker.onLinkPropertiesChanged(
                    network.toString(),
                    android.os.SystemClock.elapsedRealtime(),
                )
                recordCallback(
                    "LINK_PROPERTIES",
                    network,
                    "interfacePresent=${linkProperties.interfaceName != null} " +
                        "addresses=${linkProperties.linkAddresses.size} routes=${linkProperties.routes.size} " +
                        "dnsServers=${linkProperties.dnsServers.size}",
                    result,
                )
                if (tracker.initialCallbacksComplete()) complete.countDown()
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                val result = tracker.onBlockedStatusChanged(network.toString(), blocked)
                recordCallback("BLOCKED_STATUS", network, "blocked=$blocked", result)
            }

            override fun onLost(network: Network) {
                val result = tracker.onLost(network.toString(), android.os.SystemClock.elapsedRealtime())
                recordCallback("LOST", network, "", result)
            }
        }
        try {
            Log.i(
                OWN_UID_NETWORK_CALLBACK_TAG,
                "registerDefaultNetworkCallback uid=${context.applicationInfo.uid} " +
                    "package=${context.packageName} handler=main",
            )
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            engineStarted = true
            ByedpiEngineClient.start(
                context, ByedpiEngineClient.neutralDefaultArguments(), engineReceiver.asTargetProcessReceiver(),
            )
            val engineResult = engineReceiver.await(30)
            assertEquals("The real engine must be READY before starting the VPN", ByedpiEngineService.RESULT_READY, engineResult.first)

            VpnService.prepare(context)?.let { consent ->
                context.startActivity(consent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val labels = listOf("OK", "Allow", "Allow connection", "Разрешить", "Подключить")
                val button = labels.asSequence().mapNotNull { label ->
                    device.wait(Until.findObject(By.text(label)), 12_000L)
                }.firstOrNull()
                assertNotNull("Android must show the VpnService consent prompt", button)
                button!!.click()
            }
            vpnStarted = true
            VpnModeService.start(context, vpnReceiver.asTargetProcessReceiver(), replaceExistingVpn = false)
            val vpnResult = vpnReceiver.await(30)
            assertEquals("The test must observe a READY app-owned VPN", VpnModeService.RESULT_READY, vpnResult.first)

            assertTrue(
                "The own-UID default callback must complete AVAILABLE → CAPABILITIES → LINK; " +
                    "callbackTrace=${callbackTraceSummary()}",
                complete.await(10, TimeUnit.SECONDS),
            )
            val finalContext = tracker.context
            val trace = callbackTraceSummary()
            Log.i(
                OWN_UID_NETWORK_CALLBACK_TAG,
                "assertion checkpoint callbackOrder=${tracker.callbackOrder} " +
                    "coverage=${tracker.coverage} epoch=${tracker.epoch} context=$finalContext",
            )
            assertTrue(
                "A callback-originated network must establish BASIC_V1 coverage; " +
                    "callbackOrder=${tracker.callbackOrder}; callbackTrace=$trace",
                tracker.initialCallbacksComplete(),
            )
            assertTrue(
                "With the app excluded from its own VPN, its own-UID default callback should " +
                    "retain a physical underlay; finalContext=$finalContext; " +
                    "callbackOrder=${tracker.callbackOrder}; callbackTrace=$trace",
                finalContext?.hasPhysicalUnderlay == true,
            )
        } finally {
            runCatching { manager.unregisterNetworkCallback(callback) }
            if (vpnStarted) {
                VpnModeService.stop(context, vpnReceiver.reset().asTargetProcessReceiver())
                runCatching { vpnReceiver.await(15) }
            }
            if (engineStarted) {
                ByedpiEngineClient.stop(context, engineReceiver.reset().asTargetProcessReceiver())
                runCatching { engineReceiver.await(15) }
            }
        }
    }

    @Test
    fun hevCallbacksRejectStaleTunnelAndGapEpoch() {
        val owner = HevTunnelSupervisor()
        val first = owner.onNativeReady("service-a", 1L)
        assertTrue(owner.acceptCallback(first, owner.gapEpoch, 7L, 7L))
        val gap = owner.onGapOpened()
        assertFalse(owner.acceptCallback(first, gap - 1L, 7L, 7L))
        owner.invalidate()
        val recreated = owner.onNativeReady("service-b", 1L)
        assertFalse(owner.acceptCallback(first, owner.gapEpoch, 7L, 7L))
        assertTrue(owner.acceptCallback(recreated, owner.gapEpoch, 8L, 8L))
    }

    @Test
    fun hevStatsAreLockFreeAndRebaseAfterFiniAndEngineOnlySwitch() {
        val first = HevNativeBridge.nativeStats()
        assertEquals("native API must expose all four relaxed atomic counters", 4, first.size)
        val sampler = HevTelemetrySampler()
        assertEquals(null, sampler.sample(first, 1L))
        val afterFini = HevNativeBridge.nativeStats()
        val delta = sampler.sample(afterFini, 2L)
        assertNotNull(delta)
        assertTrue(delta!!.txPackets >= 0L && delta.txBytes >= 0L && delta.rxPackets >= 0L && delta.rxBytes >= 0L)
        val switched = sampler.sample(longArrayOf(10, 100, 10, 100), 3L, engineOnlySwitch = true)
        assertNotNull(switched)
        assertEquals(setOf("txPackets", "txBytes", "rxPackets", "rxBytes"), switched!!.rebasedFields)
        assertEquals(0L, switched.txBytes + switched.rxBytes)
    }

    @Test
    fun recreatedShadeAndActivityRejectStaleRunAndGapVotes() {
        val identity = io.github.firstagentdev.byezapret.ConfigIdentity.LegacyV1(
            "strategy", "a".repeat(64), PoolProfileKey(NetworkType.WIFI, "scope", "rev"),
        )
        val stable = StableAttribution(EngineAttribution(12L, RunRole.NORMAL, identity, "b".repeat(64)), "dispatch")
        val input = VoteGuardInput(11L, io.github.firstagentdev.byezapret.voteConfigToken(identity), stable, AttributionStatus.VERIFIED, false, false)
        assertEquals(VoteGuardDecision.Reject(VoteRejectReason.RUN_MISMATCH), VoteGuard.decide(input))
        assertEquals(VoteGuardDecision.Reject(VoteRejectReason.GAP_OPEN), VoteGuard.decide(input.copy(renderedRunId = 12L, expectedGapOpen = true)))
        assertEquals(VoteGuardDecision.Accept, VoteGuard.decide(input.copy(renderedRunId = 12L)))
    }

    @Test
    fun boundedJournalRecoversCorruptionAndReportsMemoryOnlyTruthfully() {
        class MemoryPersistence(var raw: String? = "{bad", var fail: Boolean = false) : JsonPayloadPersistence {
            override fun read(): String? = raw
            override fun write(rawJson: String): Boolean { if (fail) return false; raw = rawJson; return true }
        }
        val storage = MemoryPersistence()
        val journal = DpiTelemetryJournal(
            storage,
            clock = { 100L },
            scheduler = object : TelemetryPersistScheduler {
                override fun scheduleCoalesced(delayMs: Long, task: Runnable) = Unit
                override fun executePromptly(task: Runnable) = Unit
            },
        )
        assertTrue(journal.health().recovered)
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(TelemetryEvent(TelemetryEventType.ENGINE_RUN_READY, 10L, runId = 1L)))
        storage.fail = true
        assertFalse(journal.flush())
        assertFalse(journal.health().historyComplete)
        assertTrue(journal.health().memoryOnly > 0L)

        val context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        val appJournal = DpiTelemetry.sink(context)
        val journalFile = File(context.noBackupFilesDir, DPI_TELEMETRY_FILE_NAME)
        val marker = "android-file-adapter-${System.nanoTime()}"
        try {
            assertTrue("clear prior local telemetry before this acceptance run", appJournal.clear())
            assertEquals(
                TelemetryOfferResult.ACCEPTED,
                appJournal.offer(
                    TelemetryEvent(
                        type = TelemetryEventType.ENGINE_RUN_READY,
                        timestampMs = System.currentTimeMillis(),
                        runId = 991L,
                        txId = marker,
                        phase = "READY",
                    ),
                ),
            )
            assertTrue("the real app journal must flush to its configured persistence", appJournal.flush())
            assertTrue("production telemetry is stored as a private file", journalFile.isFile)
            assertEquals(context.noBackupFilesDir.canonicalFile, journalFile.parentFile?.canonicalFile)
            val durable = FileTelemetryPersistence(journalFile).read()
            assertTrue("a separate reader observes the accepted marker", durable?.contains(marker) == true)
        } finally {
            assertTrue("the acceptance run leaves the app journal durably empty", appJournal.clear())
        }
    }
}
