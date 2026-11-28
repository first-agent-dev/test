package dev.firstagent.androidbypass.acceptance

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.firstagentdev.byezapret.HevNativeBridge
import io.github.firstagentdev.byezapret.MainActivity
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import org.junit.runner.RunWith

/** Real user-started VPN path; the probe runs under the separate androidTest package UID. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DpiVpnAcceptanceTest {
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
        val rejectedResponse = rejected.getString(VpnTrafficProbeService.EXTRA_RESPONSE).orEmpty()
        assertTrue("The fixture must reject unknown paths with 404: $rejectedResponse",
            rejectedResponse.contains("HTTP/1.1 404"))
        assertTrue("An unknown path must not satisfy the success oracle", !isFixtureSuccess(rejectedResponse))

        val probe = runTestUidHttpProbe()
        val response = probe.getString(VpnTrafficProbeService.EXTRA_RESPONSE).orEmpty()
        assertTrue("The host fixture must return its deterministic HTTP response: $response", isFixtureSuccess(response))
        assertTrue("The probe must use a UID distinct from the target app", probe.getBoolean(VpnTrafficProbeService.EXTRA_TEST_UID_DISTINCT))
        assertTrue("Fixture preflight must run before any VPN is active", !probe.getBoolean(VpnTrafficProbeService.EXTRA_VPN_TRANSPORT))
    }

    @Test
    fun startHevVpnExcludeTelegramAndRelayAndRevoke() {
        grantTestUidLocalNetworkPermission()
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
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withText("Запустить VPN")).check(matches(isDisplayed()))
            // The two contours are deliberately started independently and remain active together.
            onView(withText("Запустить прокси")).perform(click())
            assertTrue("Proxy must remain independently available before VPN start", awaitSocks5Greeting())

            onView(withText("Запустить VPN")).perform(click())
            approveSystemVpnConsent(device)
            assertTrue("User consent must establish an Android VPN network", awaitVpnNetwork(context, present = true))
            assertTrue(
                "HEV initialization must reach truthful active UI state before routed traffic is tested",
                awaitActivityTextContains(scenario, "VPN активен; HEV инициализирован"),
            )

            val probe = runTestUidHttpProbe()
            val response = probe.getString(VpnTrafficProbeService.EXTRA_RESPONSE).orEmpty()
            assertTrue("TUN traffic must traverse HEV and the selected ByeDPI SOCKS engine: $response",
                response.contains("HTTP/1.1 200 OK") && response.endsWith("vpn-fixture-ok"))
            assertTrue("The probe process must use the VPN transport", probe.getBoolean(VpnTrafficProbeService.EXTRA_VPN_TRANSPORT))
            assertTrue("The test probe must run under a UID distinct from ByeZapret", probe.getBoolean(VpnTrafficProbeService.EXTRA_TEST_UID_DISTINCT))
            assertTrue(
                "ByeZapret itself must retain its underlying non-VPN network",
                !usesVpnTransport(context),
            )

            revokeVpnFromSystemSettings(context, device)
            assertTrue("System revoke must remove the VPN network", awaitVpnNetwork(context, present = false))
            device.pressBack()
            assertTrue("Revoke must reach truthful stopped UI state", awaitActivityTextContains(scenario, "VPN остановлен"))
            assertTrue("Stopping VPN must not stop the independent Proxy listener", awaitSocks5Greeting())
            onView(withText("Остановить прокси")).perform(click())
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

    private fun revokeVpnFromSystemSettings(context: Context, device: UiDevice) {
        context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
        executeTestShellCommand("appops set ${testContext.packageName} ACCESS_LOCAL_NETWORK allow")
        val appOp = executeTestShellCommand("appops get ${testContext.packageName} ACCESS_LOCAL_NETWORK")
        assertTrue(
            "The test UID needs ACCESS_LOCAL_NETWORK app-op allow before fixture traffic; got: $appOp",
            appOp.contains("allow", ignoreCase = true),
        )
    }

    private fun executeTestShellCommand(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        val input = FileInputStream(descriptor.fileDescriptor)
        val output = ByteArray(1_024)
        val captured = StringBuilder()
        while (true) {
            val count = input.read(output)
            if (count < 0) break
            captured.append(String(output, 0, count, Charsets.UTF_8))
        }
        input.close()
        descriptor.close()
        return captured.toString()
    }

    private fun runTestUidHttpProbe(path: String = "/vpn-check"): Bundle {
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val result = AtomicReference<Bundle?>()
        val completed = CountDownLatch(1)
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (resultCode == VpnTrafficProbeService.RESULT_COMPLETE) result.set(resultData)
                completed.countDown()
            }
        }
        val intent = Intent().setComponent(ComponentName(testContext, VpnTrafficProbeService::class.java))
            .putExtra(VpnTrafficProbeService.EXTRA_RECEIVER, receiver)
            .putExtra(VpnTrafficProbeService.EXTRA_PATH, path)
        testContext.startService(intent)
        assertTrue("Separate test-package UID must complete the fixture request", completed.await(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        val data = result.get()
        assertNotNull("Test-package traffic service must return route/request evidence", data)
        assertEquals("Fixture connection must not fail", null, data!!.getString(VpnTrafficProbeService.EXTRA_ERROR))
        return data
    }

    private fun isFixtureSuccess(response: String): Boolean =
        response.contains("HTTP/1.1 200 OK") && response.endsWith("vpn-fixture-ok")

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

    private fun awaitActivityTextContains(scenario: ActivityScenario<MainActivity>, expected: String): Boolean {
        val deadline = System.nanoTime() + VPN_STATE_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                fun collectText(view: View): List<String> = when (view) {
                    is TextView -> listOf(view.text.toString())
                    is ViewGroup -> (0 until view.childCount).flatMap { collectText(view.getChildAt(it)) }
                    else -> emptyList()
                }
                current = collectText(activity.findViewById(android.R.id.content)).joinToString(" ")
            }
            if (expected in current) return true
            Thread.sleep(100)
        }
        return false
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
        const val APP_LABEL = "ByeZapret"
        const val CONSENT_TIMEOUT_MS = 10_000L
        const val SETTINGS_TIMEOUT_MS = 10_000L
        const val PROBE_TIMEOUT_MS = 15_000L
        const val VPN_STATE_TIMEOUT_MS = 10_000L
        const val SOCKS_TIMEOUT_MS = 5_000L
    }
}
