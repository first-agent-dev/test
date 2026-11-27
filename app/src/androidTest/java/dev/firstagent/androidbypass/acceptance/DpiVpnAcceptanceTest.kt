package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Acceptance-first contract for the real, user-started HEV VPN contour. */
@RunWith(AndroidJUnit4::class)
class DpiVpnAcceptanceTest {
    @Test
    fun startHevVpnExcludeTelegramAndRelayAndRevoke() {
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
        onView(withText("Запустить VPN")).check(matches(isDisplayed()))

        // This selector is deliberately acceptance-first. The full UI-consent, HEV-routed
        // traffic, split-package policy and revoke assertions are added before production VPN
        // behavior; this initial run must fail on the absent VpnService, not collect zero tests.
    }
}
