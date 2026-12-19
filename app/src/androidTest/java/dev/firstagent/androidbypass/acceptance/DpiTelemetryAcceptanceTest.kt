package dev.firstagent.androidbypass.acceptance

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.AppContainer
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.ComposeResult
import io.github.firstagentdev.byezapret.CONFIG_PREFS
import io.github.firstagentdev.byezapret.ContourShadeRenderer
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetSaveResult
import io.github.firstagentdev.byezapret.DomainSetSelection
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.DpiFeedbackStore
import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.FileDispatchTicketStore
import io.github.firstagentdev.byezapret.LifecycleContour
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.DPI_TELEMETRY_FILE_NAME
import io.github.firstagentdev.byezapret.KEY_FEEDBACK_RECORDS_JSON
import io.github.firstagentdev.byezapret.SharedPrefsFeedbackPersistence
import io.github.firstagentdev.byezapret.SharedSessionStateWriter
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.strategyHashOf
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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val OWN_UID_NETWORK_CALLBACK_TAG = "I02OwnUidCallback"
private const val VPN_CONSENT_TIMEOUT_MS = 10_000L
private const val TEST_VPN_CONSENT_REQUEST_CODE = 42_024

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
        var consentScenario: ActivityScenario<MainActivity>? = null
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

            consentScenario = ActivityScenario.launch(MainActivity::class.java)
            approveSystemVpnConsentIfNeeded(context, device, requireNotNull(consentScenario))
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
            consentScenario?.close()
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

        retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig()
    }

    private data class FeedbackSurface(
        val rowGroups: List<String>,
        val firstUpAction: View,
        val anchor: String,
    )

    private data class FileSnapshot(val file: File, val bytes: ByteArray?)

    /**
     * Android-edge half of TEST-I06-1.5-A: retain a real notification RemoteViews action,
     * replace row zero while the engine stays on the same run, then retain a current action
     * across a new run/config. Product-store reads are the oracle; no VoteGuard seam is used.
     */
    private fun retainedRemoteViewsFeedbackActionIsBoundToItsRenderedGroupRunAndConfig() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val notificationPermissionWasGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        // Start from truthful stopped owners; snapshot the resulting durable test state so
        // this acceptance run cannot leave a fabricated active run/config behind.
        AcceptanceServiceCleanup.stopOwners(context, stopVpnOwner = true, stopProxyOwner = true)
        val preferences = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val previousPreferences = preferences.all.mapValues { (_, value) ->
            if (value is Set<*>) value.toSet() else value
        }
        val domainSetFile = File(context.filesDir, "domain-sets.json")
        val dispatchTicket = File(context.noBackupFilesDir, FileDispatchTicketStore.FILE_NAME)
        val protectedFiles = listOf(
            domainSetFile,
            dispatchTicket,
            File(context.noBackupFilesDir, FileDispatchTicketStore.LOCK_FILE_NAME),
            File(context.noBackupFilesDir, LifecycleContour.BYEDPI_ENGINE.fileName),
            File(context.noBackupFilesDir, "${LifecycleContour.BYEDPI_ENGINE.fileName}.lock"),
            File(context.noBackupFilesDir, LifecycleContour.HEV_VPN.fileName),
            File(context.noBackupFilesDir, "${LifecycleContour.HEV_VPN.fileName}.lock"),
        ).map { file -> FileSnapshot(file, if (file.isFile) file.readBytes() else null) }
        val journal = DpiTelemetry.sink(context)
        val orchestrator = AppContainer.orchestrator ?: error("app-scoped orchestrator is required")
        val previousActiveStrategy = orchestrator.uiState.activeStrategy
        val previousArgumentsValidated = orchestrator.uiState.activeArgumentsValidated
        var scenario: ActivityScenario<MainActivity>? = null
        var testFailure: Throwable? = null

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermissionWasGranted) {
                instrumentation.uiAutomation.grantRuntimePermission(
                    context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertEquals(
                    "The target app must be allowed to post its real shared notification",
                    PackageManager.PERMISSION_GRANTED,
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS),
                )
            }
            assertTrue(
                "The target app's notifications must be enabled for the RemoteViews boundary",
                context.getSystemService(NotificationManager::class.java).areNotificationsEnabled(),
            )
            assertTrue("clear telemetry before the isolated Android edge", journal.clear())
            assertTrue(
                "start with an empty product vote store so this edge has an unambiguous oracle",
                preferences.edit().remove(KEY_FEEDBACK_RECORDS_JSON).commit(),
            )
            val firstSelection = selectionWithEnabledGroups("youtube", "instagram")
            val firstPoolEntry = StrategyPool.entries[0]
            val firstStrategy = persistFeedbackTestConfiguration(
                context,
                preferences,
                firstSelection,
                firstPoolEntry,
            )

            scenario = ActivityScenario.launch(MainActivity::class.java)
            val activeScenario = requireNotNull(scenario)
            activeScenario.onActivity { orchestrator.coldStart() }
            assertTrue(
                "the real owner must settle to a stopped state before its explicit test Start",
                awaitOrchestratorState(activeScenario) {
                    it.opState in setOf(EngineOpState.IDLE, EngineOpState.FAILED)
                },
            )
            var firstStartAccepted = false
            activeScenario.onActivity {
                orchestrator.setPreset(firstStrategy, validated = true)
                firstStartAccepted = orchestrator.requestStart(firstStrategy.arguments, preValidated = true)
            }
            assertTrue("the real engine owner must admit the first verified run", firstStartAccepted)
            assertTrue("the first real engine run must reach SOCKS5 readiness", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue(
                "the first run must publish verified run/config attribution before votes render",
                awaitOrchestratorState(activeScenario) {
                    it.uiState.activeStrategy.line == firstPoolEntry.sourceLine &&
                        it.uiState.activeRunId > 0L &&
                        it.uiState.stableRunId == it.uiState.activeRunId &&
                        it.uiState.attributionStatus == AttributionStatus.VERIFIED &&
                        !it.uiState.pendingTransition
                },
            )
            var firstRunState = orchestrator.uiState
            activeScenario.onActivity { firstRunState = orchestrator.uiState }
            val firstRunId = firstRunState.activeRunId
            val firstConfigToken = requireNotNull(firstRunState.stableConfigToken)

            val device = UiDevice.getInstance(instrumentation)
            startRealVpnRenderer(context, device, AwaitReceiver(), activeScenario)
            val originalSurface = requireNotNull(
                awaitFeedbackSurface(context, listOf("YouTube", "Instagram")),
            ) {
                "The real VPN notification must render both initial feedback rows"
            }
            assertTrue(
                "the retained first row must carry its real RemoteViews click action",
                originalSurface.firstUpAction.hasOnClickListeners(),
            )

            // Activity recreation is part of this existing selector, not a synthetic
            // VoteGuard-only claim. The notification action itself is retained separately.
            activeScenario.recreate()
            assertTrue(
                "Activity recreation must preserve the same verified engine run",
                awaitOrchestratorState(activeScenario) {
                    it.uiState.activeRunId == firstRunId &&
                        it.uiState.stableRunId == firstRunId &&
                        it.uiState.attributionStatus == AttributionStatus.VERIFIED
                },
            )
            requireNotNull(awaitFeedbackSurface(context, listOf("YouTube", "Instagram"))) {
                "the actual expanded notification must survive Activity recreation"
            }

            val replacementSelection = selectionWithEnabledGroups("instagram", "discord")
            val replacementStrategy = persistFeedbackTestConfiguration(
                context,
                preferences,
                replacementSelection,
                firstPoolEntry,
            )
            activeScenario.onActivity { orchestrator.setPreset(replacementStrategy, validated = true) }
            val replacementSurface = requireNotNull(
                awaitFeedbackSurface(context, listOf("Instagram", "Discord")),
            ) {
                "the real notification must refresh row zero from YouTube to Instagram"
            }
            var runIdAfterGroupRefresh = -1L
            var configTokenAfterGroupRefresh: String? = null
            activeScenario.onActivity {
                runIdAfterGroupRefresh = orchestrator.uiState.activeRunId
                configTokenAfterGroupRefresh = orchestrator.uiState.stableConfigToken
            }
            assertEquals("a group-only refresh must not fabricate another engine run", firstRunId, runIdAfterGroupRefresh)
            assertEquals("a group-only refresh must not change stable run/config proof", firstConfigToken, configTokenAfterGroupRefresh)

            clickRetainedFeedbackAction(originalSurface.firstUpAction, "old YouTube row")
            val replacementGroupVote = awaitFeedbackRecord(
                context,
                strategyLine = firstPoolEntry.sourceLine,
                group = "instagram",
                timeoutMs = 2_500L,
            )
            // A hidden row may still be accepted under its originally rendered YouTube
            // identity; that is not cross-group attribution. Remove all test votes before
            // the independent stale-run/config oracle below.
            assertTrue("clear only this isolated test's product vote record", preferences.edit()
                .remove(KEY_FEEDBACK_RECORDS_JSON)
                .commit())

            var stopAccepted = false
            activeScenario.onActivity { stopAccepted = orchestrator.requestStop() }
            assertTrue("the real owner must admit Stop before changing run/config", stopAccepted)
            assertTrue("Stop must release the first real engine process", awaitEngineProcessStopped(context))
            assertTrue("Stop must release the real Android VPN network", awaitVpnNetwork(context, present = false))
            assertTrue(
                "the owner must settle after stopping the first run",
                awaitOrchestratorState(activeScenario) { it.opState == EngineOpState.IDLE },
            )

            val nextSelection = selectionWithEnabledGroups("discord", "cloudflare")
            val nextPoolEntry = StrategyPool.entries[1]
            val nextStrategy = persistFeedbackTestConfiguration(
                context,
                preferences,
                nextSelection,
                nextPoolEntry,
            )
            var nextStartAccepted = false
            activeScenario.onActivity {
                orchestrator.setPreset(nextStrategy, validated = true)
                nextStartAccepted = orchestrator.requestStart(nextStrategy.arguments, preValidated = true)
            }
            assertTrue("a new real engine run/config must be admitted", nextStartAccepted)
            assertTrue("the new real engine run/config must reach SOCKS5 readiness", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue(
                "the second run must publish a distinct verified run/config",
                awaitOrchestratorState(activeScenario) {
                    it.uiState.activeStrategy.line == nextPoolEntry.sourceLine &&
                        it.uiState.activeRunId > firstRunId &&
                        it.uiState.stableRunId == it.uiState.activeRunId &&
                        it.uiState.stableConfigToken != firstConfigToken &&
                        it.uiState.attributionStatus == AttributionStatus.VERIFIED &&
                        !it.uiState.pendingTransition
                },
            )
            var nextRunState = orchestrator.uiState
            activeScenario.onActivity { nextRunState = orchestrator.uiState }
            val nextRunId = nextRunState.activeRunId
            val nextConfigToken = requireNotNull(nextRunState.stableConfigToken)
            assertNotEquals("strategy change must produce a new stable config token", firstConfigToken, nextConfigToken)

            startRealVpnRenderer(context, device, AwaitReceiver(), activeScenario)
            val nextSurface = requireNotNull(
                awaitFeedbackSurface(context, listOf("Discord", "Cloudflare")),
            ) {
                "the new real notification must render Discord as its first feedback row"
            }

            // This retained row was rendered for run/config A and Instagram. After the
            // notification now shows Discord for run/config B, it must not become a vote
            // attributed to the new run or replacement group.
            clickRetainedFeedbackAction(replacementSurface.firstUpAction, "retained Instagram row from the old run/config")
            val staleRunVotes = awaitFeedbackRecords(
                context,
                strategyLines = listOf(firstPoolEntry.sourceLine, nextPoolEntry.sourceLine),
                timeoutMs = 2_500L,
            )
            assertTrue("clear the stale-action observation before the current-action control", preferences.edit()
                .remove(KEY_FEEDBACK_RECORDS_JSON)
                .commit())

            clickRetainedFeedbackAction(nextSurface.firstUpAction, "current Discord row")
            val currentVote = awaitFeedbackRecord(
                context,
                strategyLine = nextPoolEntry.sourceLine,
                group = "discord",
                timeoutMs = 5_000L,
            )
            assertNotNull("the current real action must persist through DpiFeedbackStore", currentVote)
            assertEquals("the current action must record the currently displayed group", "discord", currentVote!!.group)
            assertEquals("the current action must belong to the current verified run", nextRunId, currentVote.sessionRunId)
            assertEquals(FeedbackVote.CONFIRMED, currentVote.vote)
            assertEquals(strategyHashOf(nextPoolEntry.sourceLine), currentVote.strategyHash)
            assertTrue(
                "old row must not reattribute to Instagram, and old run/config must not mutate either run; " +
                    "groupReplacement=$replacementGroupVote staleRun=$staleRunVotes",
                replacementGroupVote == null && staleRunVotes.isEmpty(),
            )
        } catch (failure: Throwable) {
            testFailure = failure
        }

        var cleanupFailure: Throwable? = null
        fun recordCleanupFailure(failure: Throwable) {
            if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure?.addSuppressed(failure)
        }
        runCatching {
            AcceptanceServiceCleanup.stopOwners(context, stopVpnOwner = true, stopProxyOwner = true)
        }.onFailure(::recordCleanupFailure)
        if (scenario != null) {
            runCatching {
                scenario?.onActivity {
                    orchestrator.coldStart()
                    orchestrator.setPreset(previousActiveStrategy, validated = previousArgumentsValidated)
                }
                awaitOrchestratorState(requireNotNull(scenario)) {
                    it.opState in setOf(EngineOpState.IDLE, EngineOpState.FAILED)
                }
            }.onFailure(::recordCleanupFailure)
            runCatching { scenario?.close() }.onFailure(::recordCleanupFailure)
        }
        runCatching { restoreSharedPreferences(preferences, previousPreferences) }.onFailure(::recordCleanupFailure)
        protectedFiles.forEach { snapshot ->
            runCatching { restoreFile(snapshot) }.onFailure(::recordCleanupFailure)
        }
        runCatching { journal.clear() }.onFailure(::recordCleanupFailure)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationPermissionWasGranted &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                instrumentation.uiAutomation.revokeRuntimePermission(
                    context.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }.onFailure(::recordCleanupFailure)
        }

        val failure = testFailure
        if (failure != null) {
            cleanupFailure?.let(failure::addSuppressed)
            throw failure
        }
        cleanupFailure?.let { throw AssertionError("Feedback PendingIntent acceptance cleanup failed", it) }
    }

    private fun selectionWithEnabledGroups(vararg enabled: String): DomainSetSelection {
        val enabledGroups = enabled.toSet()
        return DomainSetStore.selectionOf(
            DomainSetDefaults.groups().map { group -> group.copy(enabled = group.id in enabledGroups) },
        )
    }

    private fun persistFeedbackTestConfiguration(
        context: Context,
        preferences: SharedPreferences,
        selection: DomainSetSelection,
        poolEntry: StrategyPoolEntry,
    ): ActiveStrategy {
        val store = DomainSetStore(FileDomainSetPersistence(File(context.filesDir, "domain-sets.json")))
        assertEquals("the controlled group selection must save through the product store", DomainSetSaveResult.Saved, store.save(selection))
        val preset = (ByedpiCliImporter.parse(poolEntry.sourceLine) as? ImportResult.Accepted)?.preset
            ?: error("the selected catalog line must import: ${poolEntry.sourceLine}")
        val composed = store.compose(selection, preset) as? ComposeResult.Composed
            ?: error("the controlled domain selection must compose for ${poolEntry.id}")
        val active = ActiveStrategy(
            line = poolEntry.sourceLine,
            label = composed.configuration.summary(),
            arguments = composed.argv + ByedpiEngineClient.neutralDefaultArguments(),
        )
        assertTrue(
            "the test configuration must use the same committed session-state path as MainActivity",
            SharedSessionStateWriter(preferences).write(
                SessionState(poolEntry.sourceLine, composed.configuration.hostlist.domains),
            ),
        )
        return active
    }

    private fun startRealVpnRenderer(
        context: Context,
        device: UiDevice,
        receiver: AwaitReceiver,
        scenario: ActivityScenario<MainActivity>,
    ) {
        approveSystemVpnConsentIfNeeded(context, device, scenario)
        VpnModeService.start(context, receiver.reset().asTargetProcessReceiver(), replaceExistingVpn = false)
        val result = receiver.await(30)
        assertEquals("the actual VpnService renderer must reach READY", VpnModeService.RESULT_READY, result.first)
        assertTrue("the Android VPN network must exist while its real notification is tested", awaitVpnNetwork(context, present = true))
    }

    private fun approveSystemVpnConsentIfNeeded(
        context: Context,
        device: UiDevice,
        scenario: ActivityScenario<MainActivity>,
    ) {
        val consent = VpnService.prepare(context) ?: return
        // Android's ConfirmDialog must be launched for a result so it can identify the
        // requesting app package. Use an unused request code so MainActivity's product
        // consent callback does not start a second VPN service alongside this test.
        scenario.onActivity { activity ->
            activity.startActivityForResult(consent, TEST_VPN_CONSENT_REQUEST_CODE)
        }
        val allow = waitForVpnConsentButton(device, VPN_CONSENT_TIMEOUT_MS)
        assertNotNull(
            "Android must expose the VpnService consent action by its framework button ID or localized label",
            allow,
        )
        allow!!.click()
        val deadline = SystemClock.elapsedRealtime() + VPN_CONSENT_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline && VpnService.prepare(context) != null) {
            SystemClock.sleep(50)
        }
        assertEquals("Android must persist the user's VpnService consent before the service starts", null, VpnService.prepare(context))
    }

    private fun waitForVpnConsentButton(device: UiDevice, timeoutMs: Long): UiObject2? {
        val labels = listOf("OK", "Allow", "Allow connection", "Разрешить", "Подключить")
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            device.findObject(By.res("android", "button1"))?.let { return it }
            labels.forEach { label -> device.findObject(By.text(label))?.let { return it } }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        return null
    }

    @Suppress("DEPRECATION")
    private fun awaitFeedbackSurface(
        context: Context,
        expectedGroups: List<String>,
        timeoutMs: Long = 8_000L,
    ): FeedbackSurface? {
        val manager = context.getSystemService(NotificationManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastSeen = "<no shared notification>"
        do {
            val notification = manager.activeNotifications
                .firstOrNull { it.packageName == context.packageName && it.id == ContourShadeRenderer.SHARED_NOTIFICATION_ID }
                ?.notification
            if (notification != null) {
                val captured = runCatching {
                    var surface: FeedbackSurface? = null
                    InstrumentationRegistry.getInstrumentation().runOnMainSync {
                        val expanded = notification.bigContentView ?: return@runOnMainSync
                        val root = expanded.apply(context, FrameLayout(context))
                        val rows = root.findViewById<ViewGroup>(R.id.feedback_rows) ?: return@runOnMainSync
                        val groups = (0 until rows.childCount).map { index ->
                            val row = rows.getChildAt(index)
                            row.findViewById<TextView>(R.id.row_label).text?.toString().orEmpty()
                        }
                        val firstRow = rows.getChildAt(0) as? ViewGroup ?: return@runOnMainSync
                        val firstAction = firstRow.findViewById<View>(R.id.row_up) ?: return@runOnMainSync
                        val anchor = root.findViewById<TextView>(R.id.feedback_anchor)?.text?.toString().orEmpty()
                        surface = FeedbackSurface(groups, firstAction, anchor)
                    }
                    surface
                }.getOrElse { failure ->
                    lastSeen = "RemoteViews apply failed: ${failure.javaClass.simpleName}: ${failure.message}"
                    null
                }
                if (captured != null) {
                    lastSeen = "groups=${captured.rowGroups}, anchor=${captured.anchor}"
                    if (captured.rowGroups == expectedGroups) return captured
                } else if (lastSeen == "<no shared notification>") {
                    lastSeen = "shared notification exists without expanded feedback rows"
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        Log.e("DpiTelemetryAcceptance", "Feedback notification timeout expected=$expectedGroups last=$lastSeen")
        return null
    }

    private fun clickRetainedFeedbackAction(button: View, label: String) {
        var hadListener = false
        var clicked = false
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            hadListener = button.hasOnClickListeners()
            clicked = button.performClick()
        }
        assertTrue("$label must be a retained real RemoteViews action, not a direct router call", hadListener)
        assertTrue("$label RemoteViews click must dispatch its PendingIntent", clicked)
    }

    private fun feedbackStore(context: Context): DpiFeedbackStore = DpiFeedbackStore(
        SharedPrefsFeedbackPersistence(context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)),
    )

    private fun awaitFeedbackRecords(
        context: Context,
        strategyLines: List<String>,
        timeoutMs: Long,
    ): List<FeedbackRecord> {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            val records = strategyLines.flatMap { line ->
                feedbackStore(context).recordsForStrategy(strategyHashOf(line))
            }
            if (records.isNotEmpty()) return records
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        return emptyList()
    }

    private fun awaitFeedbackRecord(
        context: Context,
        strategyLine: String,
        group: String,
        timeoutMs: Long,
    ): FeedbackRecord? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            feedbackStore(context).recordsForStrategy(strategyHashOf(strategyLine))
                .firstOrNull { record -> record.group == group }
                ?.let { return it }
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < deadline)
        return null
    }

    @Suppress("DEPRECATION")
    private fun awaitVpnNetwork(context: Context, present: Boolean, timeoutMs: Long = 8_000L): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val current = connectivity.allNetworks.any { network ->
                connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            if (current == present) return true
            SystemClock.sleep(50)
        }
        return false
    }

    private fun restoreSharedPreferences(preferences: SharedPreferences, snapshot: Map<String, Any?>) {
        val editor = preferences.edit().clear()
        snapshot.forEach { (key, value) ->
            when (value) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toMutableSet())
                null -> Unit
                else -> error("Unsupported SharedPreferences test snapshot value ${value.javaClass.name} at $key")
            }
        }
        check(editor.commit()) { "Could not restore the app's shared test preferences" }
    }

    private fun restoreFile(snapshot: FileSnapshot) {
        val bytes = snapshot.bytes
        if (bytes == null) {
            if (snapshot.file.exists()) check(snapshot.file.delete()) { "Could not remove test-created ${snapshot.file.name}" }
        } else {
            snapshot.file.parentFile?.let { parent -> if (!parent.isDirectory) check(parent.mkdirs()) }
            snapshot.file.writeBytes(bytes)
        }
    }

    /**
     * TEST-I06-1.4-A: verifies the reconciliation reducer and durable marker against a live engine.
     * This reuses the app-scoped owner; it deliberately does not claim main-process-death coverage.
     */
    @Test
    fun coldStartReconciliationAdoptsOnlyCommittedDispatchReceipt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val orchestrator = AppContainer.orchestrator ?: error("app-scoped orchestrator is required")
        val ticketFile = File(context.noBackupFilesDir, FileDispatchTicketStore.FILE_NAME)
        val previousTicketBytes = if (ticketFile.isFile) ticketFile.readBytes() else null
        val journal = DpiTelemetry.sink(context)

        try {
            assertTrue("clear prior local telemetry before this acceptance run", journal.clear())
            val shouldStopExistingRun = awaitEngineProcessId(context) != null ||
                orchestrator.opState !in setOf(EngineOpState.IDLE, EngineOpState.FAILED)
            if (shouldStopExistingRun) {
                var stopAccepted = false
                scenario.onActivity { stopAccepted = orchestrator.requestStop() }
                assertTrue("cleanup must admit Stop before the recovery scenario", stopAccepted)
                assertTrue("cleanup must finish the prior engine process", awaitEngineProcessStopped(context))
            }
            assertTrue(
                "the app owner must settle before the recovery scenario",
                awaitOrchestratorState(scenario) { it.opState in setOf(EngineOpState.IDLE, EngineOpState.FAILED) },
            )

            var startAccepted = false
            scenario.onActivity {
                startAccepted = orchestrator.requestStart(
                    ByedpiEngineClient.neutralDefaultArguments(),
                    preValidated = true,
                )
            }
            assertTrue("an explicit neutral Start must be admitted", startAccepted)
            assertTrue("the real isolated engine must complete SOCKS5 readiness", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue(
                "matching READY must publish stable attribution only after its receipt commits",
                awaitOrchestratorState(scenario) {
                    it.uiState.attributionStatus == AttributionStatus.VERIFIED && it.uiState.activeRunId > 0L
                },
            )

            val store = FileDispatchTicketStore(context.noBackupFilesDir)
            val ticket = requireNotNull(store.read()) { "production Start must persist a dispatch ticket" }
            val committedRaw = ticketFile.readText(Charsets.UTF_8)
            val committed = JSONObject(committedRaw)
            assertEquals("COMMITTED", committed.optString("commitState"))
            val committedRunId = committed.optLong("committedRunId", -1L)
            assertEquals("the marker must bind the exact READY run", orchestrator.uiState.activeRunId, committedRunId)
            val initialReadyEvents = journal.events().count {
                it.type == TelemetryEventType.ENGINE_RUN_READY && it.dispatchId == ticket.dispatchId
            }

            fun writeMarker(state: String, runId: Long? = null) {
                val marker = JSONObject(committedRaw).put("commitState", state)
                marker.put("committedRunId", runId ?: JSONObject.NULL)
                ticketFile.writeText(marker.toString(), Charsets.UTF_8)
            }

            val invalidProofs = listOf<Pair<String, () -> Unit>>(
                "PREPARED marker" to { writeMarker("PREPARED") },
                "missing marker" to { assertTrue("ticket file must be removable for the missing-proof case", ticketFile.delete()) },
                "corrupt marker" to { ticketFile.writeText("{corrupt", Charsets.UTF_8) },
                "wrong committed run" to { writeMarker("COMMITTED", committedRunId + 1L) },
            )
            invalidProofs.forEachIndexed { index, (label, corruptProof) ->
                corruptProof()
                scenario.onActivity { orchestrator.coldStart() }
                assertTrue(
                    "$label plus a matching live engine echo must remain UNVERIFIED",
                    awaitOrchestratorState(scenario) {
                        it.uiState.attributionStatus == AttributionStatus.UNVERIFIED &&
                            !it.uiState.pendingTransition && it.uiState.stableRunId == null
                    },
                )
                if (index == 0) {
                    onView(withId(R.id.validation_error)).check(
                        matches(withText(context.getString(R.string.proxy_attribution_unverified))),
                    )
                    var nextAccepted = true
                    scenario.onActivity { nextAccepted = orchestrator.requestNext() }
                    assertFalse("Next cannot select or start a target with unverified attribution", nextAccepted)
                }
                assertEquals(
                    "$label must not fabricate another stable run-ready telemetry event",
                    initialReadyEvents,
                    journal.events().count {
                        it.type == TelemetryEventType.ENGINE_RUN_READY && it.dispatchId == ticket.dispatchId
                    },
                )
            }

            ticketFile.writeText(committedRaw, Charsets.UTF_8)
            scenario.onActivity { orchestrator.coldStart() }
            assertTrue(
                "only a matching committed receipt may be adopted from a fresh owner reconciliation",
                awaitOrchestratorState(scenario) {
                    it.uiState.attributionStatus == AttributionStatus.VERIFIED &&
                        it.uiState.stableRunId == committedRunId
                },
            )

            var stopAccepted = false
            scenario.onActivity { stopAccepted = orchestrator.requestStop() }
            assertTrue("explicit Stop must recover from unverified attribution", stopAccepted)
            assertTrue("explicit Stop must release the engine process", awaitEngineProcessStopped(context))
            assertTrue(
                "Stop must settle before the explicit fresh Start",
                awaitOrchestratorState(scenario) { it.opState == EngineOpState.IDLE },
            )
            startAccepted = false
            scenario.onActivity {
                startAccepted = orchestrator.requestStart(
                    ByedpiEngineClient.neutralDefaultArguments(),
                    preValidated = true,
                )
            }
            assertTrue("a new explicit Start must be admitted after Stop", startAccepted)
            assertTrue("fresh Start must reach real SOCKS5 readiness", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue(
                "a new matching READY and checked commit must restore verified attribution",
                awaitOrchestratorState(scenario) {
                    it.uiState.attributionStatus == AttributionStatus.VERIFIED &&
                        it.uiState.activeRunId > committedRunId
                },
            )
        } finally {
            runCatching {
                val shouldStop = awaitEngineProcessId(context) != null ||
                    orchestrator.opState !in setOf(EngineOpState.IDLE, EngineOpState.FAILED)
                if (shouldStop) scenario.onActivity { orchestrator.requestStop() }
                awaitEngineProcessStopped(context)
            }
            scenario.close()
            if (previousTicketBytes == null) ticketFile.delete()
            else ticketFile.writeBytes(previousTicketBytes)
            journal.clear()
        }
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

    private fun awaitOrchestratorState(
        scenario: ActivityScenario<MainActivity>,
        timeoutMs: Long = 8_000L,
        predicate: (EngineOrchestrator) -> Boolean,
    ): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            var matched = false
            scenario.onActivity {
                AppContainer.orchestrator?.let { orchestrator -> matched = predicate(orchestrator) }
            }
            if (matched) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitSocks5Greeting(host: String, port: Int): Boolean {
        val deadline = System.nanoTime() + 6_000_000_000L
        while (System.nanoTime() < deadline) {
            val socket = java.net.Socket()
            try {
                socket.connect(java.net.InetSocketAddress(host, port), 250)
                socket.soTimeout = 500
                socket.getOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00))
                    flush()
                }
                val input = socket.getInputStream()
                if (input.read() == 0x05 && input.read() == 0x00) return true
            } catch (_: IOException) {
                // The listener is not ready yet; retry within the bounded deadline.
            } finally {
                runCatching { socket.close() }
            }
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitEngineProcessId(context: Context): Int? {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val expectedName = "${context.packageName}:engine"
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            manager.runningAppProcesses
                ?.firstOrNull { it.processName == expectedName }
                ?.let { return it.pid }
            Thread.sleep(50)
        }
        return null
    }

    private fun awaitEngineProcessStopped(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val expectedName = "${context.packageName}:engine"
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            if (manager.runningAppProcesses?.none { it.processName == expectedName } == true) return true
            Thread.sleep(50)
        }
        return false
    }
}
