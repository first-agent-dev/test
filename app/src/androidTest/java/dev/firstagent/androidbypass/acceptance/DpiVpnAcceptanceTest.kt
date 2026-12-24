package dev.firstagent.androidbypass.acceptance

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.hasSibling
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.firstagentdev.byezapret.R
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.instanceOf
import org.hamcrest.Matchers.startsWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.firstagentdev.byezapret.AppContainer
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.CONFIG_PREFS
import io.github.firstagentdev.byezapret.CheckResult
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.CheckStatus
import io.github.firstagentdev.byezapret.ContourShadeRenderer
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.HevNativeBridge
import io.github.firstagentdev.byezapret.LabHello
import io.github.firstagentdev.byezapret.LifecycleContour
import io.github.firstagentdev.byezapret.LifecycleOutcomeCodec
import io.github.firstagentdev.byezapret.LifecycleOutcomePhase
import io.github.firstagentdev.byezapret.LifecycleOutcomeRead
import io.github.firstagentdev.byezapret.LifecycleOutcomeRecord
import io.github.firstagentdev.byezapret.LifecycleOutcomeStore
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.NextAdmission
import io.github.firstagentdev.byezapret.SessionLoadResult
import io.github.firstagentdev.byezapret.SharedSessionStateWriter
import io.github.firstagentdev.byezapret.StrategyChecks
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.Verdict
import io.github.firstagentdev.byezapret.VpnModeService
import io.github.firstagentdev.byezapret.currentNetworkType
import io.github.firstagentdev.byezapret.feedbackHistory
import io.github.firstagentdev.byezapret.liveTraffic
import io.github.firstagentdev.byezapret.strategyChecks
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runners.MethodSorters
import org.junit.runner.RunWith

/**
 * TEST-I02-2.1 and the shared-existing-seam Android witness for CT-I06-2.1 / TEST-I06-2.1-A.
 * UI boundary: the user-started Proxy+VPN journey hands the shared shade from :engine to the
 * VPN renderer, keeps Next PendingIntent identities run-bound across a Proxy restart, and merges
 * both contour lines. Actions: choose the stream-safe pool row, start Proxy and VPN through
 * MainActivity, complete system consent, retain the pre-restart token for identity comparison,
 * then send the current post-restart action after VPN restart. TEST-I07-2.5-A: both presses of
 * Next change the strategy inside the same :engine process. TEST-I07-3.4-A: YouTube stops answering,
 * the shade says so and names the way out, and only the press on Next changes the strategy.
 * Oracle: routed fixture traffic stays truthful; the merged notification contains both contour
 * lines and one Next action; the pre/post-restart tokens differ; status and Next do not steal the
 * lifecycle ResultReceiver before system revoke. This selector does not press the old token or
 * sample transient stale/Busy feedback; stale admission and Busy/no-queue policy are pinned by
 * ShadeActionRouterTest and EngineOrchestratorTest.
 * Seeded/bypassed edges: the separate test-UID probe performs the HTTP request; a duplicate
 * VpnModeService.start and an explicit status query seed callback ownership after the UI start.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DpiVpnAcceptanceTest {
    @get:Rule
    val serviceCleanup = AcceptanceServiceCleanupRule { description ->
        if (description.methodName == "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke") {
            AcceptanceServiceCleanup.stopOwners(
                ApplicationProvider.getApplicationContext<Context>(),
                stopVpnOwner = true,
                stopProxyOwner = true,
            )
        }
    }

    @Test
    fun hevNativeBridgeLoadsPinnedRevisionAndExposesStats() {
        assertEquals(HevNativeBridge.PINNED_REVISION, HevNativeBridge.nativeRevision())
        val stats = HevNativeBridge.nativeStats()
        assertEquals("HEV stats must expose tx/rx packets and bytes", 4, stats.size)
        assertTrue(
            "The linked HEV stats API must overwrite all four native output sentinels; got=${stats.contentToString()}",
            stats.all { it == 0L },
        )
    }

    @Test
    fun preflightTestPackageUidReachesFixtureWithoutVpn() {
        grantTestUidLocalNetworkPermission()
        val rejected = runTestUidHttpProbe("/not-vpn-check")
        val rejectedResponse = rejected.getString(VpnTrafficProbeActivity.EXTRA_RESPONSE).orEmpty()
        assertTrue("The fixture must reject unknown paths with 404: $rejectedResponse",
            rejectedResponse.startsWith("HTTP/1.1 404 "))
        assertTrue("An unknown path must not satisfy the exact success oracle", !isFixtureSuccess(rejectedResponse))

        val probe = runTestUidHttpProbe()
        val response = probe.getString(VpnTrafficProbeActivity.EXTRA_RESPONSE).orEmpty()
        assertTrue("The host fixture must return the exact deterministic HTTP response: $response", isFixtureSuccess(response))
        assertProbeUsesExpectedUid(probe)
        assertTrue("Fixture preflight must run before any VPN is active", !probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_BEFORE))
        assertTrue("Fixture preflight must remain outside VPN after the request", !probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_AFTER))
        assertProbeRemainedForeground(probe)
    }


    @Test
    fun startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke() {
        val testStartedAt = android.os.SystemClock.elapsedRealtime()
        grantTestUidLocalNetworkPermission()
        val afterGrantAt = android.os.SystemClock.elapsedRealtime()
        Log.i("MainActivity", "baseline-grant done in ${afterGrantAt - testStartedAt}ms")
        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val vpnService = context.packageManager
            .queryIntentServices(
                Intent(VpnService.SERVICE_INTERFACE).setPackage(context.packageName),
                PackageManager.MATCH_ALL,
            )
            .firstOrNull { it.serviceInfo?.packageName == context.packageName }

        assertNotNull(
            "VPN mode must be produced by an app-owned Android VpnService, not the Proxy listener",
            vpnService,
        )
        assertEquals(
            "The system must exclusively bind the VPN service",
            android.Manifest.permission.BIND_VPN_SERVICE,
            vpnService!!.serviceInfo.permission,
        )
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val launchStartedAt = android.os.SystemClock.elapsedRealtime()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val afterLaunchAt = android.os.SystemClock.elapsedRealtime()
            Log.i("MainActivity", "baseline-scenario launch returned in ${afterLaunchAt - launchStartedAt}ms state=${scenario.state}")
            try {
                onView(withText("Запустить VPN")).check(matches(isDisplayed()))
            } catch (failure: Throwable) {
                // E371/E372: the post-mortem phase capture runs after .use{} closes
                // the scenario, so it only ever shows the launcher. Snapshot the live
                // state here, at the failure moment. executeTestShellCommand does not
                // run shell pipelines (dumpsys received the literal `|`), so filter
                // the bounded raw output in Kotlin instead of piping.
                val windowState = runCatching {
                    executeTestShellCommand("dumpsys window")
                        .lines()
                        .filter { line ->
                            listOf(
                                "mCurrentFocus", "mFocusedApp", "mAwake", "screenState",
                                "isStatusBarKeyguard", "mKeyguardShowing", "mScreenOnEarly",
                            ).any { marker -> line.contains(marker) }
                        }
                        .joinToString("\n")
                        .take(1200)
                }.getOrDefault("<window dump unavailable>")
                val topState = runCatching {
                    executeTestShellCommand("dumpsys activity top").take(1500)
                }.getOrDefault("<top activity dump unavailable>")
                val trail = runCatching {
                    executeTestShellCommand(
                        "logcat -d -t 300 -s WindowManager ActivityTaskManager ActivityManager AndroidRuntime",
                    )
                        .lines()
                        .filter { line ->
                            listOf(
                                "FATAL", "setFocused", "resumeTopActivity", "START u0",
                                "Displayed", "Keyguard", "not resumed", "Pausing",
                            ).any { marker -> line.contains(marker) }
                        }
                        .joinToString("\n")
                        .take(1500)
                }.getOrDefault("<logcat trail unavailable>")
                throw AssertionError(
                    "Baseline first Espresso check failed at scenarioState=${scenario.state}; " +
                        "window=[$windowState] top=[$topState] trail=[$trail] " +
                        "timings: grant=${afterGrantAt - testStartedAt}ms launch=${afterLaunchAt - launchStartedAt}ms " +
                        "check=${android.os.SystemClock.elapsedRealtime() - afterLaunchAt}ms",
                    failure,
                )
            }
            // E375: the first-run seed adds an OOB byte (earlier: a fake), which rewrites
            // the request line on the way to a strict plain-HTTP target — the probe then reads the fixture's 400 instead of vpn-fixture-ok
            // (fixture log: "GET /" + binary junk, then an orphaned clean delivery).
            // Select the stream-safe pure split/disorder row through the product's
            // own tap flow so the data-path oracle validates traversal, not fake placement.
            onView(withContentDescription(R.string.open_bye_dpi_settings)).perform(click())
            // E377: match the row by its distinctive line fragment, not the "#N "
            // position prefix — earlier tests may prepend user entries to the
            // combined catalog and shift every number.
            onView(allOf(withText(containsString(POOL_STREAM_SAFE_LINE)), withText(startsWith("#"))))
                .perform(scrollTo(), click())
            // Two back buttons share the "Назад" label; address the settings one by id.
            onView(withId(R.id.back_from_settings_button)).perform(click())
            // The two contours are deliberately started independently and remain active together.
            startProxyFromUi()
            assertTrue("Proxy must remain independently available before VPN start", awaitSocks5Greeting())
            val engineOnly = awaitSharedNotification(
                context,
                matches = { text ->
                    text.contains(context.getString(R.string.engine_notification_running)) &&
                        !text.contains(context.getString(R.string.vpn_running))
                },
                timeoutMs = SHARED_NOTIFICATION_TIMEOUT_MS,
            )
            assertNotNull(
                "The :engine process must first own a truthful engine-only shared notification" +
                    sharedNotificationTimeoutDiagnosticsSuffix(),
                engineOnly,
            )

            onView(withText(R.string.start_vpn)).perform(click())
            approveSystemVpnConsent(device)
            assertTrue("User consent must establish an Android VPN network", awaitVpnNetwork(context, present = true))
            assertTrue(
                "HEV initialization must reach truthful active UI state before routed traffic is tested",
                awaitActivityTextContains(scenario, context.getString(R.string.vpn_running)),
            )
            val mergedShade = awaitSharedNotification(
                context,
                matches = { text ->
                    text.contains(context.getString(R.string.engine_notification_running)) &&
                        text.contains(context.getString(R.string.vpn_running))
                },
            )
            assertNotNull(
                "The main VPN renderer must re-sync and merge the isolated :engine line",
                mergedShade,
            )
            val originalNextAction = mergedShade?.let { nextActionPendingIntent(context, it) }
            assertNotNull("The real system notification must expose exactly one Next action", originalNextAction)
            assertEquals(1, mergedShade?.actions?.count { it.title?.toString() == context.getString(R.string.strategy_pool_next) })
            scenario.recreate()
            assertTrue("The VPN service and Android VPN slot must survive Activity recreation",
                awaitVpnNetwork(context, present = true))
            assertTrue("The independent Proxy listener must survive Activity recreation", awaitSocks5Greeting())
            assertTrue("The recreated Activity must reattach to the active Proxy state",
                awaitActivityTextContains(scenario, ByedpiEngineClient.REVISION))
            assertTrue("The recreated Activity must reattach to active VPN state",
                awaitActivityTextContains(scenario, context.getString(R.string.vpn_running)))

            // The system may background or destroy MainActivity after VPN consent. The foreground
            // VPN and Proxy owners must survive that UI lifecycle transition independently.
            assertTrue("VPN must remain established when MainActivity leaves the foreground", awaitVpnNetwork(context, present = true))
            assertTrue("Proxy must remain available when MainActivity leaves the foreground", awaitSocks5Greeting())

            // Start a visible test-APK Activity (via shell/UI automation) for the distinct UID; do
            // not assume a target-app Activity also makes the test package eligible for service starts.
            val probe = runTestUidHttpProbe()
            val response = probe.getString(VpnTrafficProbeActivity.EXTRA_RESPONSE).orEmpty()
            assertEquals(
                "Fixture probe failed; ${describeProbe(probe)}",
                null,
                probe.getString(VpnTrafficProbeActivity.EXTRA_ERROR),
            )
            assertTrue("TUN traffic must traverse HEV and the selected ByeDPI SOCKS engine: $response",
                isFixtureSuccess(response))
            assertProbeUsesExpectedUid(probe)
            assertProbeRemainedForeground(probe)
            assertTrue("The probe's active network before the socket must be the VPN; ${describeProbe(probe)}",
                probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_BEFORE))
            assertTrue("The probe's active network after the socket must remain the VPN; ${describeProbe(probe)}",
                probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_AFTER))
            assertTrue(
                "ByeZapret itself must retain its underlying non-VPN network",
                !usesVpnTransport(context),
            )

            // Exercise the negative HTTP oracle through the same active VPN path. A routed
            // 404 must remain a real response, never be mistaken for successful fixture traffic.
            val rejected = runTestUidHttpProbe("/not-vpn-check")
            val rejectedResponse = rejected.getString(VpnTrafficProbeActivity.EXTRA_RESPONSE).orEmpty()
            assertEquals(
                "VPN-routed negative probe failed; ${describeProbe(rejected)}",
                null,
                rejected.getString(VpnTrafficProbeActivity.EXTRA_ERROR),
            )
            assertTrue(
                "The VPN-routed unknown fixture path must return HTTP 404: $rejectedResponse",
                rejectedResponse.startsWith("HTTP/1.1 404 "),
            )
            assertTrue("Unknown fixture path must never satisfy the success oracle", !isFixtureSuccess(rejectedResponse))
            assertProbeUsesExpectedUid(rejected)
            assertProbeRemainedForeground(rejected)
            assertTrue("Negative probe must use VPN before and after its socket; ${describeProbe(rejected)}",
                rejected.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_BEFORE) &&
                    rejected.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_AFTER))
            // The test-APK probe owns the foreground while it runs. Explicitly bring
            // MainActivity back before any further Espresso action instead of assuming
            // that the ActivityScenario's Activity resumed itself after the probe finished.
            launchMainActivity(device, context.getString(R.string.vpn_running))
            assertTrue("MainActivity must resume with truthful active VPN state after the probe",
                awaitActivityTextContains(scenario, context.getString(R.string.vpn_running)))

            // Q36: explicit Stop Proxy tears down the dependent VPN first, then the
            // SOCKS engine. The inverse order would leave a live TUN without upstream.
            onView(withText(R.string.stop_proxy)).perform(click())
            assertTrue("Stop Proxy must wait for the dependent VPN to leave Android's VPN slot",
                awaitVpnNetwork(context, present = false))
            assertTrue("Stop Proxy must then release the ByeDPI SOCKS listener", awaitSocks5Stopped())
            selectYouTube(true) // until now everything went through the strategy, and nothing had a name

            // Re-establish both owners so system revoke still proves that Stop VPN alone
            // leaves Proxy running (the independent direction of the lifecycle contract).
            startProxyFromUi()
            assertTrue("Proxy must restart after the completed cascade", awaitSocks5Greeting())
            onView(withText(R.string.start_vpn)).perform(click())
            approveSystemVpnConsentIfNeeded(device, context)
            assertTrue("VPN must be startable again after Stop Proxy completed", awaitVpnNetwork(context, present = true))
            assertTrue("Restarted HEV must report its truthful ready state",
                awaitActivityTextContains(scenario, context.getString(R.string.vpn_running)))
            val restartedShade = awaitSharedNotification(
                context,
                matches = { text ->
                    text.contains(context.getString(R.string.engine_notification_running)) &&
                        text.contains(context.getString(R.string.vpn_running))
                },
            )
            assertNotNull("Restarted VPN must reclaim the merged shared notification", restartedShade)
            val restartedNextAction = restartedShade?.let { nextActionPendingIntent(context, it) }
            assertNotNull("Restarted notification must include a fresh Next action", restartedNextAction)
            assertTrue(
                "Next PendingIntent identity must be bound to its rendered run; old=$originalNextAction new=$restartedNextAction",
                originalNextAction != restartedNextAction,
            )

            // The inverse user action is deliberately independent: Stop VPN must not stop Proxy.
            onView(withText(R.string.stop_vpn)).perform(click())
            assertTrue("Explicit Stop VPN must release Android's VPN slot", awaitVpnNetwork(context, present = false))
            assertTrue("Explicit Stop VPN must leave the independent Proxy SOCKS listener available",
                awaitSocks5Greeting())
            onView(withText(R.string.start_vpn)).perform(click())
            approveSystemVpnConsentIfNeeded(device, context)
            assertTrue("VPN must be restartable after independent Stop VPN", awaitVpnNetwork(context, present = true))
            assertTrue("Restarted VPN must reach truthful HEV-ready state",
                awaitActivityTextContains(scenario, context.getString(R.string.vpn_running)))

            // Register a lifecycle owner, then issue an isolated status snapshot and the
            // old real system Next PendingIntent. Neither read nor shade action may steal
            // the lifecycle callback that must receive the subsequent revoke terminal.
            val lifecycleReady = CountDownLatch(1)
            val lifecycleReadyAfterSnapshot = CountDownLatch(1)
            val lifecycleReadyCount = AtomicInteger()
            val lifecycleTerminal = CountDownLatch(1)
            val terminalCallbackCount = AtomicInteger()
            val terminalCode = AtomicReference<Int?>(null)
            val lifecycleReceiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(code: Int, resultData: Bundle?) {
                    if (code == VpnModeService.RESULT_READY) {
                        if (lifecycleReadyCount.incrementAndGet() == 1) lifecycleReady.countDown()
                        else lifecycleReadyAfterSnapshot.countDown()
                    }
                    if (code == VpnModeService.RESULT_STOPPED || code == VpnModeService.RESULT_FAILED) {
                        terminalCallbackCount.incrementAndGet()
                        terminalCode.set(code)
                        lifecycleTerminal.countDown()
                    }
                }
            }
            VpnModeService.start(context, lifecycleReceiver, replaceExistingVpn = false)
            assertTrue("An idempotent active-start must register the lifecycle observer", lifecycleReady.await(8, TimeUnit.SECONDS))
            val statusSnapshot = awaitVpnStatusResult(context, queryId = 991L)
            assertEquals("Status query must return an observational READY snapshot", VpnModeService.RESULT_READY, statusSnapshot.first)
            assertTrue("The snapshot must retain the service-owned run id", statusSnapshot.second > 0L)

            VpnModeService.start(context, lifecycleReceiver, replaceExistingVpn = false)
            assertTrue(
                "A matching lifecycle callback after a status snapshot must remain independently deliverable",
                lifecycleReadyAfterSnapshot.await(8, TimeUnit.SECONDS),
            )
            assertEquals("The snapshot is not a lifecycle callback", 2, lifecycleReadyCount.get())
            val postCallbackSnapshot = awaitVpnStatusResult(context, queryId = 992L)
            assertEquals("A snapshot after a lifecycle callback must remain read-only", VpnModeService.RESULT_READY, postCallbackSnapshot.first)
            assertEquals("Both observations must refer to the same service-owned run", statusSnapshot.second, postCallbackSnapshot.second)

            val currentNextAction = requireNotNull(restartedNextAction)
            val enginePid = requireNotNull(engineProcessId(context)) { "The engine must be running before Next" }
            val runBeforeNext = requireNotNull(AppContainer.orchestrator).uiState.activeRunId
            currentNextAction.send()
            val inFlightNextAction = awaitNextActionPendingIntent(context, differentFrom = currentNextAction)
            val nextActionDiagnostic = if (inFlightNextAction == null) {
                describeNextActionState(context, previousAction = currentNextAction)
            } else {
                "updated action observed"
            }
            assertNotNull(
                "The switch must re-render a run-bound Next action for its new run id; " +
                    nextActionDiagnostic,
                inFlightNextAction,
            )
            // E488: wait for the settled/promoted watch before the supersession press so the
            // press lands on the Q67 handoff row, not on the mid-operation Busy row.
            val promoted = awaitPromotedWatch()
            val promoteDiagnostic = if (promoted) {
                "promoted watch observed"
            } else {
                describeNextActionState(context, previousAction = requireNotNull(inFlightNextAction))
            }
            assertTrue(
                "The switch must settle into a promoted watch before the Q67 handoff press; " +
                    promoteDiagnostic,
                promoted,
            )
            // Q67 handoff matrix (CT-I06-2.13): an explicit Next against the promoted
            // watch is ADMITTED as an atomic ownership transfer
            // (CANCELLED/EXPLICIT_SUPERSESSION), not busy feedback. Mid-operation and
            // rollback-window Busy stay pinned on the JVM layer
            // (EngineOrchestratorTest#admissionMatrixAdmitsSupersessionAfterVerifiedReadyAndKeepsBusyForInFlightCompetitors).
            // Transient one-shot admission feedback is never sampled on the device
            // (SLICE-I06-5.4): since task 2026-12-21 claims render nowhere (diagnostics
            // journal rows only) — coverage is TEST-I06-2.13-A (EngineOrchestratorTest).
            val pressedAction = requireNotNull(inFlightNextAction)
            pressedAction.send()
            val handoffNextAction = awaitNextActionPendingIntent(context, differentFrom = pressedAction)
            val handoffDiagnostic = if (handoffNextAction == null) {
                describeNextActionState(context, previousAction = pressedAction)
            } else {
                "updated action observed"
            }
            assertNotNull(
                "The handoff must re-render a run-bound Next action for its new transaction; " +
                    handoffDiagnostic,
                handoffNextAction,
            )
            // CT-I07-2.5 / TEST-I07-2.5-A: two strategies later it is the same engine process.
            assertEquals("Next must not restart the engine", enginePid, engineProcessId(context))
            assertEquals(
                "Every accepted switch is a run of its own",
                runBeforeNext + 2,
                requireNotNull(AppContainer.orchestrator).uiState.activeRunId,
            )
            assertTrue("The Proxy keeps answering after the switches", awaitSocks5Greeting())
            nextFollowsTheProposal(context)

            revokeVpnFromSystemSettings(device)
            assertTrue("System revoke must remove the VPN network", awaitVpnNetwork(context, present = false))
            assertTrue(
                "Status and Next PendingIntents must not replace the lifecycle receiver for revoke terminal",
                lifecycleTerminal.await(8, TimeUnit.SECONDS),
            )
            assertTrue(
                "System revoke must publish one accepted terminal state to the original lifecycle receiver",
                terminalCode.get() == VpnModeService.RESULT_STOPPED || terminalCode.get() == VpnModeService.RESULT_FAILED,
            )
            SystemClock.sleep(250)
            assertEquals("System revoke must deliver the terminal callback exactly once", 1, terminalCallbackCount.get())
            launchMainActivity(device, "VPN остановлен")
            assertTrue("System revoke must not stop the independent Proxy listener", awaitSocks5Greeting())
            onView(withText(R.string.stop_proxy)).perform(click())
            assertTrue("Stopping Proxy must release the independent SOCKS listener", awaitSocks5Stopped())
            selectYouTube(false)
        }
    }

    private fun approveSystemVpnConsent(device: UiDevice) {
        val prompt = waitForText(
            device,
            listOf("OK", "Allow", "Allow connection", "Разрешить", "Подключить"),
            CONSENT_TIMEOUT_MS,
        )
        assertNotNull("Android must show its VpnService consent prompt before activating VPN", prompt)
        prompt!!.click()
    }

    private fun approveSystemVpnConsentIfNeeded(device: UiDevice, context: Context) {
        val prompt = waitForText(
            device,
            listOf("OK", "Allow", "Allow connection", "Разрешить", "Подключить"),
            2_000L,
        )
        if (prompt != null) {
            prompt.click()
        } else {
            assertEquals("A missing second consent prompt is valid only if Android retains VPN approval",
                null, VpnService.prepare(context))
        }
    }

    private fun revokeVpnFromSystemSettings(device: UiDevice) {
        val settingsLaunch = executeTestShellCommand("am start -W -a android.settings.VPN_SETTINGS")
        assertTrue("Android VPN Settings must launch successfully: $settingsLaunch", settingsLaunch.contains("Status: ok"))
        val appEntry = device.wait(Until.findObject(By.textContains(APP_LABEL)), SETTINGS_TIMEOUT_MS)
        assertNotNull("System VPN settings must show the active ByeZapret VPN", appEntry)
        val disconnect = findDisconnectControl(device)
            ?: run {
                appEntry!!.click()
                findDisconnectControl(device)
            }
        assertNotNull("System settings must expose a user disconnect/revoke control", disconnect)
        disconnect!!.click()
    }

    private fun findDisconnectControl(device: UiDevice): UiObject2? =
        waitForText(device, listOf("Disconnect", "Отключить", "Разорвать соединение"), SETTINGS_TIMEOUT_MS)

    private fun waitForText(device: UiDevice, candidates: List<String>, timeoutMs: Long): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            for (candidate in candidates) {
                device.findObject(By.text(candidate))?.let { return it }
            }
            SystemClock.sleep(250)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    /**
     * Race-free projection witness for transient feedback (Q67 admission notices are
     * cleared by the next lifecycle event). Fires [fire] at the start of the window,
     * then samples the shared notification EXTRA_TEXT and the visible Activity text
     * every 100 ms for [windowMs]. Chained presence-polls can start after the
     * visibility window already closed (E461); this capture covers the whole window
     * on both surfaces simultaneously.
     */
    private fun collectVisibleText(activity: MainActivity): String {
        fun collectText(view: View): List<String> {
            if (!view.isShown) return emptyList()
            return when (view) {
                is TextView -> listOf(view.text.toString())
                is ViewGroup -> (0 until view.childCount).flatMap { collectText(view.getChildAt(it)) }
                else -> emptyList()
            }
        }
        return collectText(activity.findViewById(android.R.id.content)).joinToString(" ")
    }

    /**
     * E487: appends the captured shared-surface timeout context to assertion
     * messages so CI annotations carry the diagnosis (permission, channel,
     * seen surface states) even when logcat bundles are unreachable.
     */
    private fun sharedNotificationTimeoutDiagnosticsSuffix(): String {
        val diagnostics = lastSharedNotificationTimeoutDiagnostics
        return if (diagnostics.isEmpty()) {
            ""
        } else {
            "\nShared-surface timeout diagnostics: $diagnostics"
        }
    }

    /**
     * UI boundary: observe the real system-posted shared notification text after the
     * scenario's owner action. Oracle: NotificationManager when visible, with a
     * bounded system-dumpsys read when that API does not expose the record. The fallback
     * reports capture quality and never turns an incomplete/unknown dump into a match.
     * Seeded/bypassed edges: none; callers exercise the real app entry point.
     */
    private fun awaitSharedNotification(
        context: Context,
        matches: (String) -> Boolean,
        timeoutMs: Long = VPN_STATE_TIMEOUT_MS,
    ): Notification? {
        lastSharedNotificationTimeoutDiagnostics = ""
        val manager = context.getSystemService(NotificationManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var lastSnapshot = "<no snapshot>"
        val seenStates = linkedSetOf<String>()
        // E483: getActiveNotifications() may omit the app's own posted record on API 37
        // AVDs while dumpsys still shows it. Keep both observations, but never infer
        // channel blindness or record absence from an empty manager list alone.
        var shellObservation = SharedNotificationObservation("", "not-polled", ObservationVerdict.UNDETERMINED, usableForMatch = false)
        var shellTextNextAt = 0L
        val shellTextPollMs = 1_000L
        do {
            val active = manager.activeNotifications
            val shared = active.firstOrNull { it.id == ContourShadeRenderer.SHARED_NOTIFICATION_ID }
            val current = shared?.notification
            val text = current?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (current != null && matches(text)) return current
            val now = SystemClock.elapsedRealtime()
            if (now >= shellTextNextAt) {
                shellTextNextAt = now + shellTextPollMs
                shellObservation = sharedNotificationTextFromShell(context)
                if (shellObservation.usableForMatch && matches(shellObservation.text)) {
                    // The system surface matches: hand callers the manager object when it
                    // is visible (its action PendingIntents are part of the contract), else
                    // a text-only stand-in that keeps the text oracles truthful.
                    return current ?: Notification.Builder(context, ContourShadeRenderer.SHARED_CHANNEL)
                        .setSmallIcon(android.R.drawable.stat_sys_warning)
                        .setContentText(shellObservation.text)
                        .build()
                }
            }
            // Record whether each channel observed a match; "not-observed" is not
            // a claim that the system record was absent. Capture state distinguishes an
            // incomplete shell read from a complete read that did not locate the target.
            seenStates.add(
                "managerActive=${active.size}" +
                    (if (current == null) " sharedId=not-observed" else " sharedId=observed:${text.take(120)}") +
                    " | shell=${shellObservation.captureState} verdict=${shellObservation.verdict}:${shellObservation.text.take(120)}",
            )
            lastSnapshot = active.take(12).joinToString(separator = "; ") { status ->
                val notification = status.notification
                val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
                val body = notification.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                "${status.packageName}/${status.tag ?: "-"}:${status.id}" +
                    " channel=${notification.channelId}" +
                    " title=${title ?: "<none>"}" +
                    " text=${body ?: "<none>"}" +
                    " actions=${notification.actions?.size ?: 0} flags=${notification.flags}"
            }.ifEmpty { "<none>" }.take(2_400)
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)

        val permission = if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            PackageManager.PERMISSION_GRANTED
        }
        val channel = manager.getNotificationChannel(ContourShadeRenderer.SHARED_CHANNEL)
        val vpnOutcome = LifecycleOutcomeStore(context, LifecycleContour.HEV_VPN).read()
        val systemNotificationState = boundedDiagnosticExcerpt(
            command = "dumpsys notification",
            maxChars = 1_400,
        ) { line ->
            line.contains(context.packageName) || line.contains(ContourShadeRenderer.SHARED_CHANNEL)
        }
        val engineServiceState = boundedDiagnosticExcerpt(
            command = "dumpsys activity services ${context.packageName}",
            maxChars = 1_000,
        ) { line ->
            line.contains("ByedpiEngineService") ||
                line.contains("foregroundId=${ContourShadeRenderer.SHARED_NOTIFICATION_ID}") ||
                line.contains("isForeground=true")
        }
        val notificationAppOp = runCatching {
            executeTestShellCommand("appops get ${context.packageName} POST_NOTIFICATION")
                .trim()
                .take(240)
                .ifBlank { "<no app-op output>" }
        }.getOrElse { "<unavailable: ${it.javaClass.simpleName}: ${it.message?.take(160)}>" }
        val timeoutDiagnostics =
            "package=${context.packageName}" +
                " postNotifications=$permission enabled=${manager.areNotificationsEnabled()}" +
                " channelImportance=${channel?.importance ?: "<missing>"}" +
                " expectedId=${ContourShadeRenderer.SHARED_NOTIFICATION_ID}" +
                " shellCapture=${shellObservation.captureState} verdict=${shellObservation.verdict}" +
                " vpnServiceActive=${VpnModeService.isActive} vpnOutcome=$vpnOutcome" +
                " seenStates=[${seenStates.joinToString(" || ")}]" +
                " lastActive=[$lastSnapshot]" +
                " postNotificationAppOp=[$notificationAppOp]" +
                " systemNotificationState=[$systemNotificationState]" +
                " engineServiceState=[$engineServiceState]"
        lastSharedNotificationTimeoutDiagnostics = timeoutDiagnostics.take(1_200)
        Log.e("DpiVpnAcceptance", "shared notification timeout: $timeoutDiagnostics")
        return null
    }

    private data class SharedNotificationObservation(
        val text: String,
        val captureState: String,
        val verdict: ObservationVerdict,
        val usableForMatch: Boolean,
    )

    /**
     * Read the system's notification record without converting an unusable or
     * unrecognized capture into a false "absent" result. Partial text from a
     * truncated, timed-out, or failed capture is diagnostic-only and is never
     * accepted as a matching observation (ShellObservationPolicy).
     */
    private fun sharedNotificationTextFromShell(context: Context): SharedNotificationObservation {
        // E487: constrain dumpsys to the candidate record so unrelated system output
        // does not consume the bounded shell capture. Preserve the completion state for
        // negative observations: a cut dump cannot prove that the record was absent.
        val capture = try {
            executeTestShellCapture(
                "dumpsys notification --noredact | grep -A 120 'id=${ContourShadeRenderer.SHARED_NOTIFICATION_ID}'",
                lenient = true,
            )
        } catch (failure: Throwable) {
            return SharedNotificationObservation(
                text = "",
                captureState = "capture-error:${failure.javaClass.simpleName}",
                verdict = ObservationVerdict.UNDETERMINED,
                usableForMatch = false,
            )
        }
        val output = capture.text
        val record = output.split("NotificationRecord(").firstOrNull { block ->
            block.contains("pkg=${context.packageName}") &&
                block.contains("id=${ContourShadeRenderer.SHARED_NOTIFICATION_ID}")
        }
        val verdict = ShellObservationPolicy.classify(capture.state, recordFound = record != null)
        if (record == null) {
            val state = when (capture.state) {
                ShellCaptureState.TRUNCATED -> "truncated-no-target"
                ShellCaptureState.TIMED_OUT -> "timed-out-no-target"
                ShellCaptureState.ERROR -> "error-no-target"
                ShellCaptureState.COMPLETED -> when {
                    output.isBlank() -> "complete-empty"
                    !output.contains("NotificationRecord(") -> "complete-no-record-headers"
                    else -> "complete-target-not-found"
                }
            }
            return SharedNotificationObservation("", state, verdict, usableForMatch = false)
        }
        val raw = Regex("""android\.text=(.*)""").find(record)?.groupValues?.get(1)?.trim().orEmpty()
        val text = raw.removePrefix("CharSequence (String)")
            .removePrefix("String (CharSequence)")
            .trim()
            .trim('"')
        val state = when (capture.state) {
            ShellCaptureState.TRUNCATED ->
                if (text.isBlank()) "truncated-record-without-text" else "parsed-target-text-truncated-tail"
            ShellCaptureState.TIMED_OUT -> "timed-out-record-diagnostic"
            ShellCaptureState.ERROR -> "error-record-diagnostic"
            ShellCaptureState.COMPLETED ->
                if (text.isBlank()) "complete-record-without-text" else "parsed-target-text"
        }
        return SharedNotificationObservation(
            text = text,
            captureState = state,
            verdict = verdict,
            usableForMatch = verdict == ObservationVerdict.PRESENT && text.isNotBlank(),
        )
    }

    private fun boundedDiagnosticExcerpt(
        command: String,
        maxChars: Int,
        includeLine: (String) -> Boolean,
    ): String = try {
        val capture = executeTestShellCapture(command, lenient = true)
        val matchingLines = capture.text.lineSequence().filter(includeLine).take(32).toList()
        val captureState = when (capture.state) {
            ShellCaptureState.COMPLETED -> "complete"
            ShellCaptureState.TRUNCATED -> "truncated@${MAX_SHELL_OUTPUT_CHARS}"
            ShellCaptureState.TIMED_OUT -> "timed-out"
            ShellCaptureState.ERROR -> "error"
        }
        val verdict = ShellObservationPolicy.classify(capture.state, recordFound = matchingLines.isNotEmpty())
        "capture=$captureState verdict=$verdict " + matchingLines.joinToString(" | ")
            .take(maxChars)
            .ifBlank { "<no matching rows; dumpChars=${capture.text.length}>" }
    } catch (failure: Throwable) {
        "<unavailable: ${failure.javaClass.simpleName}: ${failure.message?.take(160)}>"
    }

    private fun engineProcessId(context: Context): Int? =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.firstOrNull { it.processName == "${context.packageName}:engine" }
            ?.pid

    private fun nextActionPendingIntent(context: Context, notification: Notification): PendingIntent? {
        val expectedTitle = context.getString(R.string.strategy_pool_next)
        return notification.actions
            ?.singleOrNull { action -> action.title?.toString() == expectedTitle }
            ?.actionIntent
    }

    private fun awaitNextActionPendingIntent(
        context: Context,
        differentFrom: PendingIntent,
        timeoutMs: Long = VPN_STATE_TIMEOUT_MS,
    ): PendingIntent? {
        val manager = context.getSystemService(NotificationManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        do {
            val notification = manager.activeNotifications
                .firstOrNull { it.id == ContourShadeRenderer.SHARED_NOTIFICATION_ID }
                ?.notification
            val action = notification?.let { nextActionPendingIntent(context, it) }
            if (action != null && action != differentFrom) return action
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        return null
    }

    private fun describeNextActionState(context: Context, previousAction: PendingIntent): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        val shared = manager.activeNotifications
            .firstOrNull { it.id == ContourShadeRenderer.SHARED_NOTIFICATION_ID }
        val notification = shared?.notification
        val expectedTitle = context.getString(R.string.strategy_pool_next)
        val nextActions = notification?.actions.orEmpty()
            .filter { action -> action.title?.toString() == expectedTitle }
        val refreshedActions = nextActions.count { action -> action.actionIntent != previousAction }
        val body = notification?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()

        val owner = AppContainer.orchestrator?.let { orchestrator ->
            val state = orchestrator.uiState
            val admission = when (val result = state.nextActionAdmission) {
                is NextAdmission.Accepted -> "Accepted"
                is NextAdmission.Busy -> "Busy(${result.reason})"
                is NextAdmission.NotReady -> "NotReady(${result.reason})"
                NextAdmission.StaleAction -> "StaleAction"
                null -> "none"
            }
            "op=${orchestrator.opState}, run=${state.activeRunId}, stableRun=${state.stableRunId}, " +
                "proxy=${state.proxyPhase}, vpn=${state.vpnPhase}, attribution=${state.attributionStatus}, " +
                "pending=${state.pendingTransition}, gap=${state.expectedGapOpen}, admission=$admission, " +
                "hasProxyError=${state.proxyError != null}, hasValidationError=${state.validationError.isNotBlank()}"
        } ?: "<orchestrator unavailable>"

        val renderer = if (notification == null) {
            "<shared notification missing>"
        } else {
            "id=${shared?.id}, text=${body.take(220)}, nextActions=${nextActions.size}, " +
                "refreshedActions=$refreshedActions"
        }
        val handoffTrace = shadeHandoffTrace()
        return "owner={$owner}; renderer={$renderer}; handoff=[$handoffTrace]"
    }

    /**
     * E488: Q67 handoff precondition. A press while a switch is in flight is contractually
     * answered Busy(OPERATION_IN_PROGRESS) (mid-operation Busy rows are pinned on the JVM
     * layer). The supersession press must be issued against the settled/promoted watch:
     * READY + promoted stable run + VERIFIED attribution + no pending transition or open gap.
     */
    private fun awaitPromotedWatch(timeoutMs: Long = SHARED_NOTIFICATION_TIMEOUT_MS): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val orchestrator = AppContainer.orchestrator
            val state = orchestrator?.uiState
            if (
                orchestrator != null &&
                state != null &&
                orchestrator.opState == EngineOpState.READY &&
                state.activeRunId > 0L &&
                state.activeRunId == state.stableRunId &&
                state.attributionStatus == AttributionStatus.VERIFIED &&
                !state.pendingTransition &&
                !state.expectedGapOpen
            ) {
                return true
            }
            SystemClock.sleep(100)
        }
        return false
    }

    /** Failure-only trace for the existing A18 timeout; never changes its action or oracle. */
    private fun shadeHandoffTrace(): String = runCatching {
        executeTestShellCommand("logcat -d -t 400 -v brief -s VpnModeService:I ByedpiEngine:I")
            .lineSequence()
            .filter { line ->
                (line.contains("VpnModeService") && (
                    line.contains("Starting VPN run=") ||
                        line.contains("VPN starting shade posted") ||
                        line.contains("Shared notification update run=")
                    )) ||
                    (line.contains("ByedpiEngine") && (
                        line.contains("Starting isolated engine run=") ||
                            line.contains("SOCKS5 readiness greeting accepted") ||
                            line.contains("Shared notification update run=")
                        ))
            }
            .map { line -> line.substringBefore(" content=") }
            .toList()
            .takeLast(32)
            .joinToString(" | ")
            .take(3_200)
            .ifBlank { "<no matching VPN/engine handoff events>" }
    }.getOrElse { failure -> "<unavailable:${failure.javaClass.simpleName}>" }

    private fun grantTestUidLocalNetworkPermission() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        val permission = "android.permission.ACCESS_LOCAL_NETWORK"
        val packageInfo = testContext.packageManager.getPackageInfo(
            testContext.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        assertTrue(
            "The androidTest APK must declare $permission",
            packageInfo.requestedPermissions?.contains(permission) == true,
        )
        // The ACCESS_LOCAL_NETWORK app-op only exists where the local-network
        // gating exists (API 37+, per the E172-E174 harness evidence). On older
        // images `appops get` returns an empty string and the allow-assert would
        // fail before any probe runs; the fixture is reachable without a grant
        // there (preflight passed without this harness on the API 35 gate).
        if (Build.VERSION.SDK_INT >= 37) {
            executeTestShellCommand("appops set ${testContext.packageName} ACCESS_LOCAL_NETWORK allow")
            val appOp = executeTestShellCommand("appops get ${testContext.packageName} ACCESS_LOCAL_NETWORK")
            assertTrue(
                "The test UID needs ACCESS_LOCAL_NETWORK app-op allow before fixture traffic; got: $appOp",
                appOp.contains("allow", ignoreCase = true),
            )
        }

        // The test socket is routed through HEV to ByeDPI, whose process belongs to the
        // target app UID. On API 37 that app-owned SOCKS egress also needs local-network
        // access to reach the emulator fixture at 10.0.2.2; the test APK's grant alone
        // does not authorize the target UID's independent socket.
        if (Build.VERSION.SDK_INT >= 37) {
            val targetContext = instrumentation.targetContext
            val targetPackage = targetContext.packageName
            val targetPermissions = targetContext.packageManager.getPackageInfo(
                targetPackage,
                PackageManager.GET_PERMISSIONS,
            ).requestedPermissions
            assertTrue(
                "The target app must declare $permission for its app-owned SOCKS egress",
                targetPermissions?.contains(permission) == true,
            )
            if (targetContext.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
                executeTestShellCommand("pm grant $targetPackage $permission")
            }
            executeTestShellCommand("appops set $targetPackage ACCESS_LOCAL_NETWORK allow")
            assertEquals(
                "The target app UID must be allowed to reach the local fixture through ByeDPI",
                PackageManager.PERMISSION_GRANTED,
                targetContext.checkSelfPermission(permission),
            )
            val targetAppOp = executeTestShellCommand("appops get $targetPackage ACCESS_LOCAL_NETWORK")
            assertTrue(
                "The target app UID needs ACCESS_LOCAL_NETWORK app-op allow; got: $targetAppOp",
                targetAppOp.contains("allow", ignoreCase = true),
            )
        }
    }

    private fun executeTestShellCommand(command: String, lenient: Boolean = false): String =
        executeTestShellCapture(command, lenient).text

    /**
     * Run one bounded shell capture. Strict mode (default) fails loudly on any
     * overflow, timeout, or read error — setup commands must never pass silently.
     * Lenient mode keeps partial evidence instead: it returns a completion state
     * (COMPLETED / TRUNCATED / TIMED_OUT / ERROR) so negative observations can
     * classify what the capture actually proved (ShellObservationPolicy).
     */
    private fun executeTestShellCapture(
        command: String,
        lenient: Boolean = false,
    ): TestShellCapture {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        val input = FileInputStream(descriptor.fileDescriptor)
        val captured = AtomicReference("")
        val readFailure = AtomicReference<Throwable?>()
        val truncated = AtomicBoolean(false)
        val completed = CountDownLatch(1)
        Thread({
            try {
                val output = ByteArray(1_024)
                val text = StringBuilder()
                try {
                    while (true) {
                        val count = input.read(output)
                        if (count < 0) break
                        if (text.length + count > MAX_SHELL_OUTPUT_CHARS) {
                            // Keep truncation as explicit evidence; a negative result from
                            // this capture cannot prove that an unseen row was absent.
                            if (lenient) {
                                truncated.set(true)
                                break
                            }
                            throw IOException("test shell output exceeded the configured bound")
                        }
                        text.append(String(output, 0, count, Charsets.UTF_8))
                    }
                } finally {
                    captured.set(text.toString())
                }
            } catch (failure: Throwable) {
                readFailure.set(failure)
            } finally {
                try {
                    input.close()
                } finally {
                    try {
                        descriptor.close()
                    } finally {
                        completed.countDown()
                    }
                }
            }
        }, "vpn-acceptance-shell-reader").apply {
            isDaemon = true
            start()
        }
        if (!completed.await(SHELL_COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            try {
                input.close()
            } finally {
                descriptor.close()
            }
            if (lenient) {
                return TestShellCapture(captured.get(), ShellCaptureState.TIMED_OUT)
            }
            throw AssertionError("Timed out reading test shell command after ${SHELL_COMMAND_TIMEOUT_MS}ms: $command")
        }
        readFailure.get()?.let { failure ->
            if (lenient) {
                return TestShellCapture(captured.get(), ShellCaptureState.ERROR)
            }
            throw AssertionError("Test shell command failed: $command", failure)
        }
        val state = if (truncated.get()) ShellCaptureState.TRUNCATED else ShellCaptureState.COMPLETED
        return TestShellCapture(captured.get(), state)
    }

    // API 29-32 require the legacy overload; API 33+ below sets RECEIVER_EXPORTED explicitly.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun runTestUidHttpProbe(path: String = "/vpn-check"): Bundle {
        assertTrue("Probe path must be allowlisted", path == "/vpn-check" || path == "/not-vpn-check")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val testContext = instrumentation.context
        // Instrumentation runs in the target app process, so register the result receiver
        // with the target package context. The socket itself still runs only in the
        // separately launched test-APK Activity/UID below.
        val resultContext = instrumentation.targetContext
        val requestId = java.util.UUID.randomUUID().toString()
        val result = AtomicReference<Bundle?>()
        val completed = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val receivedId = intent.getStringExtra(VpnTrafficProbeActivity.EXTRA_REQUEST_ID)
                Log.i(
                    PROBE_LOG_TAG,
                    "receiver-delivery expectedId=$requestId receivedId=$receivedId action=${intent.action}",
                )
                if (receivedId != requestId) return
                result.set(Bundle(intent.extras ?: Bundle()))
                completed.countDown()
            }
        }
        val filter = IntentFilter(VpnTrafficProbeActivity.ACTION_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            resultContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            resultContext.registerReceiver(receiver, filter)
        }
        try {
            val component = android.content.ComponentName(testContext, VpnTrafficProbeActivity::class.java).flattenToString()
            Log.i(PROBE_LOG_TAG, "launch-request id=$requestId path=$path resultPackage=${resultContext.packageName}")
            // E369: the previous probe broadcasts its result just before its
            // activity finishes, so an immediate next am start can hit the still
            // top-most instance whose onNewIntent ignores the new request id
            // (probeStarted is already true) and time out with resultPresent=false.
            // -S force-stops the test package first: every probe cold-starts and
            // onCreate always reads the fresh request extras.
            val launchOutput = executeTestShellCommand(
                "am start -S -W -n $component --es ${VpnTrafficProbeActivity.EXTRA_REQUEST_ID} $requestId " +
                    "--es ${VpnTrafficProbeActivity.EXTRA_PATH} $path",
            )
            Log.i(PROBE_LOG_TAG, "launch-return id=$requestId path=$path output=${launchOutput.replace('\n', ' ').trim()}")
            assertTrue("Shell must launch the visible test-UID probe Activity: $launchOutput", launchOutput.contains("Status: ok"))
            val hasResult = completed.await(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!hasResult) {
                Log.e(PROBE_LOG_TAG, "result-timeout id=$requestId path=$path waitMs=$PROBE_TIMEOUT_MS")
                val cancelOutput = executeTestShellCommand(
                    "am broadcast -a ${VpnTrafficProbeActivity.ACTION_CANCEL} " +
                        "-p ${testContext.packageName} " +
                        "--es ${VpnTrafficProbeActivity.EXTRA_REQUEST_ID} $requestId",
                )
                Log.e(PROBE_LOG_TAG, "timeout-cleanup id=$requestId output=${cancelOutput.replace('\n', ' ').trim()}")
            }
            assertTrue(
                "The visible test-UID Activity must return bounded fixture evidence; " +
                    "path=$path requestId=$requestId waitMs=$PROBE_TIMEOUT_MS " +
                    "launchOutput=${launchOutput.replace('\n', ' ').trim()} resultPresent=${result.get() != null}",
                hasResult,
            )
            val data = result.get()
                ?: throw AssertionError("The test-UID Activity must return request and route evidence")
            assertEquals(
                "Fixture connection must not fail; ${describeProbe(data)}",
                null,
                data.getString(VpnTrafficProbeActivity.EXTRA_ERROR),
            )
            return data
        } finally {
            resultContext.unregisterReceiver(receiver)
        }
    }

    private fun describeProbe(probe: Bundle): String = listOf(
        "phase=${probe.getString(VpnTrafficProbeActivity.EXTRA_PHASE) ?: "unknown"}",
        "error=${probe.getString(VpnTrafficProbeActivity.EXTRA_ERROR) ?: "none"}",
        "target=10.0.2.2:18080",
        "testUid=${probe.getInt(VpnTrafficProbeActivity.EXTRA_TEST_UID, -1)}",
        "targetUid=${probe.getInt(VpnTrafficProbeActivity.EXTRA_TARGET_UID, -1)}",
        "vpnBefore=${probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_BEFORE)}",
        "vpnAfter=${probe.getBoolean(VpnTrafficProbeActivity.EXTRA_VPN_AFTER)}",
        "foregroundBefore=${probe.getBoolean(VpnTrafficProbeActivity.EXTRA_FOREGROUND_AT_START)}",
        "foregroundAfter=${probe.getBoolean(VpnTrafficProbeActivity.EXTRA_FOREGROUND_AFTER)}",
        "durationMs=${probe.getLong(VpnTrafficProbeActivity.EXTRA_DURATION_MS, -1L)}",
    ).joinToString(" ")

    private fun assertProbeUsesExpectedUid(probe: Bundle) {
        val testUid = probe.getInt(VpnTrafficProbeActivity.EXTRA_TEST_UID, -1)
        val targetUid = probe.getInt(VpnTrafficProbeActivity.EXTRA_TARGET_UID, -1)
        assertTrue("The probe must report its actual test-package UID", testUid >= 0)
        assertTrue("The probe must report the target app UID", targetUid >= 0)
        assertTrue("Probe and target app must remain distinct UIDs: test=$testUid app=$targetUid", testUid != targetUid)
    }

    private fun assertProbeRemainedForeground(probe: Bundle) {
        assertTrue("Socket request must begin only after test Activity is resumed and focused",
            probe.getBoolean(VpnTrafficProbeActivity.EXTRA_FOREGROUND_AT_START))
        assertTrue("Socket request must complete while test Activity remains resumed and focused",
            probe.getBoolean(VpnTrafficProbeActivity.EXTRA_FOREGROUND_AFTER))
    }

    private fun launchMainActivity(device: UiDevice, expectedStatus: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component = android.content.ComponentName(context, MainActivity::class.java).flattenToString()
        val output = executeTestShellCommand("am start -W -n $component")
        assertTrue("MainActivity must be foregroundable for subsequent UI assertions: $output", output.contains("Status: ok"))
        assertUiText(device, expectedStatus)
    }

    private fun assertUiText(device: UiDevice, expected: String) {
        val found = device.wait(Until.findObject(By.text(expected)), VPN_STATE_TIMEOUT_MS)
        assertNotNull("Expected visible MainActivity status: $expected", found)
    }

    private fun isFixtureSuccess(response: String): Boolean {
        val bodyStart = response.indexOf("\r\n\r\n")
        return response.startsWith("HTTP/1.1 200 OK\r\n") &&
            bodyStart >= 0 && response.substring(bodyStart + 4) == "vpn-fixture-ok"
    }

    private fun awaitVpnStatusResult(context: Context, queryId: Long): Triple<Int, Long, String?> {
        val delivered = CountDownLatch(1)
        var resultCode = -1
        var runId = -1L
        var returnedQueryId = -1L
        var error: String? = null
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(code: Int, resultData: Bundle?) {
                resultCode = code
                runId = resultData?.getLong(VpnModeService.EXTRA_RUN_ID, -1L) ?: -1L
                returnedQueryId = resultData?.getLong(VpnModeService.EXTRA_STATUS_QUERY_ID, -1L) ?: -1L
                error = resultData?.getString(VpnModeService.EXTRA_ERROR)
                delivered.countDown()
            }
        }
        VpnModeService.queryStatus(context, receiver, queryId)
        assertTrue("Recreated VPN service must answer its status query", delivered.await(8, TimeUnit.SECONDS))
        assertEquals("Status response must echo its query id", queryId, returnedQueryId)
        return Triple(resultCode, runId, error)
    }


    private fun awaitSocks5Stopped(): Boolean = AcceptanceServiceCleanup.awaitPortClosed()

    private fun usesVpnTransport(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val active = connectivity.activeNetwork ?: return false
        return connectivity.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    @Suppress("DEPRECATION")
    private fun awaitVpnNetwork(context: Context, present: Boolean): Boolean {
        // The target app is excluded from this VPN, so activeNetwork remains non-VPN;
        // inspect all visible networks to observe the independently routed test UID.
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val deadline = System.nanoTime() + VPN_STATE_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            val isPresent = connectivity.allNetworks.any { network ->
                connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            if (isPresent == present) return true
            Thread.sleep(100)
        }
        return false
    }

    private fun awaitActivityTextContains(scenario: ActivityScenario<MainActivity>, expected: String): Boolean =
        awaitActivityTextContainsAny(scenario, listOf(expected)) != null

    private fun awaitActivityTextContainsAny(
        scenario: ActivityScenario<MainActivity>,
        expected: List<String>,
    ): String? {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val deadline = System.nanoTime() + VPN_STATE_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = collectVisibleText(activity)
            }
            expected.firstOrNull { it in current }?.let { return it }
            // After the test-UID probe, shell may foreground the real MainActivity while
            // ActivityScenario still references its earlier instance. UiAutomator reads
            // only the active accessibility tree and preserves the visible-screen oracle.
            expected.firstOrNull { device.findObject(By.textContains(it)) != null }?.let { return it }
            Thread.sleep(100)
        }
        return null
    }

    /** The user's own way to choose a service. The settings save by themselves, but only what the engine accepts. */
    private fun selectYouTube(selected: Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 2 * VPN_STATE_TIMEOUT_MS
        while (AppContainer.orchestrator?.opState != EngineOpState.IDLE && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        val box = allOf(instanceOf(CheckBox::class.java), hasSibling(withText("YouTube")))
        onView(withContentDescription(R.string.open_bye_dpi_settings)).perform(click())
        var differs = false
        onView(box).perform(scrollTo()).check { view, _ -> differs = (view as CheckBox).isChecked != selected }
        if (differs) {
            onView(box).perform(click())
            var status = ""
            while ("Домены обновлены" !in status && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(200)
                onView(withId(R.id.settings_domain_status)).check { view, _ -> status = (view as TextView).text.toString() }
            }
            assertTrue("YouTube selected=$selected must be saved: $status", "Домены обновлены" in status)
        }
        // The tap lands only because the screen stays clear of the system bars.
        onView(withId(R.id.back_from_settings_button)).perform(scrollTo(), click())
        onView(withId(R.id.start_proxy_button)).check(matches(isDisplayed()))
    }

    /**
     * CT-I07-3.4: from three hellos YouTube refuses to the words in the shade, through the relay, `:engine` and
     * the file between the processes. The strategy a check has confirmed is outside the usual five.
     */
    private fun nextFollowsTheProposal(context: Context) {
        assertTrue("The last switch must settle first", awaitPromotedWatch())
        val checked = StrategyPool.entries.first { it.id == "pool-35" }
        val before = strategyLine(context)
        val network = currentNetworkType(context).name.lowercase()
        val done = CheckStatus(network, CheckState.DONE, System.currentTimeMillis(), progress = null, trying = null)
        context.strategyChecks().begin(done) // the pause keeps the app's own check away
        context.strategyChecks().write(done, "youtube", listOf(CheckResult(checked, "youtube", Verdict.WORKS, ms = 50)))
        try {
            val hello = LabHello.of("www.youtube.com").also { it.fill(0x0a, fromIndex = 78, toIndex = 110) } // no cipher a server knows
            val refused = (1..3).map { firstByteThroughProxy("www.youtube.com", hello) }
            val other = firstByteThroughProxy("example.com", LabHello.of("example.com"))
            assertEquals("Another site must answer, or the network is to blame", TLS_HANDSHAKE, other)

            val advice = context.getString(R.string.proposal_next)
            val shade = awaitSharedNotification(context, matches = { advice in it })
            assertNotNull("The shade must propose the checked strategy; refused=$refused live=${context.liveTraffic().raw()}", shade)
            assertEquals("A proposal is only words", before, strategyLine(context))

            requireNotNull(shade?.let { nextActionPendingIntent(context, it) }).send()
            val calm = awaitSharedNotification(
                context,
                matches = { context.getString(R.string.engine_notification_running) in it && advice !in it },
            )
            assertNotNull("The new strategy starts with a clean record", calm)
            assertTrue("Next must settle", awaitPromotedWatch())
            assertEquals("Next goes where the shade said", checked.sourceLine, strategyLine(context))
            assertTrue("The offer stands next to the votes", context.feedbackHistory().text().orEmpty().contains("\tyoutube\tpool-35\t"))
        } finally {
            File(context.noBackupFilesDir, StrategyChecks.FILE).delete()
        }
    }

    private fun strategyLine(context: Context): String? =
        (SharedSessionStateWriter(context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)).read() as? SessionLoadResult.Valid)
            ?.state?.strategyLine

    /** The first byte [host] answers to [hello] through the Proxy of the app, null if it closes or says nothing. */
    private fun firstByteThroughProxy(host: String, hello: ByteArray): Int? = Socket().use { socket ->
        socket.connect(InetSocketAddress("127.0.0.1", 1080), 1_000)
        socket.soTimeout = PROBE_TIMEOUT_MS.toInt()
        val input = DataInputStream(socket.getInputStream())
        socket.getOutputStream().write(byteArrayOf(5, 1, 0))
        input.readFully(ByteArray(2))
        socket.getOutputStream().write(byteArrayOf(5, 1, 0, 3, host.length.toByte()) + host.toByteArray() + byteArrayOf(1, 187.toByte()))
        input.readFully(ByteArray(10))
        socket.getOutputStream().write(hello)
        try {
            input.read().takeIf { it >= 0 }
        } catch (_: IOException) {
            null
        }
    }

    private fun awaitSocks5Greeting(): Boolean {
        val deadline = System.nanoTime() + SOCKS_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", 1080), 200)
                    socket.soTimeout = 300
                    socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                    socket.getOutputStream().flush()
                    return socket.getInputStream().read() == 0x05 && socket.getInputStream().read() == 0x00
                }
            } catch (_: IOException) {
                Thread.sleep(75)
            }
        }
        return false
    }

    private companion object {
        const val TLS_HANDSHAKE = 22
        const val PROBE_LOG_TAG = "VpnAcceptanceProbe"

        /** Distinctive fragment of the pool-12 line (pure split/disorder, no fake/OOB): stream-safe for the plain-HTTP fixture. */
        const val POOL_STREAM_SAFE_LINE = DpiPresetFixtures.POOL_STREAM_SAFE_LINE
        const val APP_LABEL = "ByeZapret"
        const val CONSENT_TIMEOUT_MS = 10_000L
        const val SETTINGS_TIMEOUT_MS = 10_000L
        const val PROBE_TIMEOUT_MS = 15_000L
        const val SHELL_COMMAND_TIMEOUT_MS = 20_000L
        const val MAX_SHELL_OUTPUT_CHARS = 64 * 1024
        const val VPN_STATE_TIMEOUT_MS = 10_000L
        const val SOCKS_TIMEOUT_MS = 5_000L

        /**
         * E487: liveness budget for the shared-surface waits specifically. GA run
         * 50728863761 showed the :engine running post can land later than 10s after
         * the SOCKS greeting on a loaded API-35 ATD emulator (same selector passed
         * two earlier phases within budget and lagged past it in later ones). The
         * content assertion is unchanged — only how long a truthful surface may take
         * to appear.
         */
        const val SHARED_NOTIFICATION_TIMEOUT_MS = 30_000L

        /**
         * E487: bounded timeout context (permission, channel, seen surface states)
         * so a red run self-diagnoses through the assertion text itself — CI
         * annotations carry it even when logcat bundles are unreachable.
         */
        @Volatile
        var lastSharedNotificationTimeoutDiagnostics: String = ""
    }
}
