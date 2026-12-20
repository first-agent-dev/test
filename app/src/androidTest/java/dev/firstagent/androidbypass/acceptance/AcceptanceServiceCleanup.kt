package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.os.SystemClock
import io.github.firstagentdev.byezapret.AppContainer
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.CONFIG_PREFS
import io.github.firstagentdev.byezapret.KEY_PROXY_STOP_CASCADE_PENDING
import io.github.firstagentdev.byezapret.VpnModeService
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Always tears down the long-lived owners after selected instrumentation tests. */
class AcceptanceServiceCleanupRule(
    private val afterTest: (Description) -> Unit,
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            var testFailure: Throwable? = null
            try {
                base.evaluate()
            } catch (failure: Throwable) {
                testFailure = failure
            }

            try {
                afterTest(description)
            } catch (cleanupFailure: Throwable) {
                if (testFailure == null) {
                    testFailure = cleanupFailure
                } else {
                    testFailure?.addSuppressed(cleanupFailure)
                }
            }

            testFailure?.let { throw it }
        }
    }
}

/** Service cleanup is deliberately independent of ActivityScenario/UI state. */
internal object AcceptanceServiceCleanup {
    private const val OWNER_STOP_TIMEOUT_MS = 8_000L
    private const val RESOURCE_QUIET_MS = 400L
    private const val PORT = 1080

    fun stopOwners(context: Context, stopVpnOwner: Boolean, stopProxyOwner: Boolean) {
        val failures = mutableListOf<Throwable>()
        if (stopVpnOwner) {
            try {
                stopVpn(context)
            } catch (failure: Throwable) {
                failures.add(failure)
            }
        }
        if (stopProxyOwner) {
            try {
                stopProxy(context)
            } catch (failure: Throwable) {
                failures.add(failure)
            }
        }
        if (failures.isNotEmpty()) {
            val failure = AssertionError("Acceptance-test service cleanup failed")
            failures.forEach(failure::addSuppressed)
            throw failure
        }
    }

    /** Require the TCP listener to stay unreachable for a short quiet period, not just one refused connect. */
    fun awaitPortClosed(host: String = "127.0.0.1", port: Int = PORT, timeoutMs: Long = 5_000L): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var closedSince = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val socket = Socket()
            val connectOutcome = try {
                socket.connect(InetSocketAddress(host, port), 150)
                true
            } catch (_: ConnectException) {
                false
            } catch (_: java.io.IOException) {
                // Timeouts and other I/O failures do not prove that the listener is closed.
                null
            } finally {
                try {
                    socket.close()
                } catch (_: java.io.IOException) {
                    // The connect outcome, not a redundant close, is the cleanup oracle.
                }
            }
            if (connectOutcome != false) {
                closedSince = 0L
            } else {
                val now = SystemClock.elapsedRealtime()
                if (closedSince == 0L) closedSince = now
                if (now - closedSince >= RESOURCE_QUIET_MS) return true
            }
            SystemClock.sleep(50)
        }
        return false
    }

    private fun stopProxy(context: Context) {
        // E485: while the SOCKS listener is up, settle the product orchestrator's own
        // stop owner first. A raw service stop alone leaves the orchestrator's admission
        // state stale-READY (its ResultReceiver never observes the terminal) and the
        // next UI start is refused — "UI start not admitted by orchestrator"
        // (device-20261220T202305Z: a failed test's cleanup poisoned the next test).
        // The raw stop below remains the independent terminal + quiet-port proof; it is
        // deliberately NOT routed through the orchestrator when the engine is already
        // down (an identity-less stop terminal would dead-end a fresh cascade).
        if (isSocksListenerOpen()) {
            val cascaded = runCatching { AppContainer.orchestrator?.requestStop() }.getOrNull() == true
            if (cascaded) {
                check(awaitStopCascadeSettled(context)) {
                    "ByeDPI stop-cascade marker stayed pending after the orchestrator Stop"
                }
            }
        }
        val code = requestStop("ByeDPI engine", ByedpiEngineService.RESULT_STOPPED, ByedpiEngineService.RESULT_FAILED) { callback ->
            ByedpiEngineClient.stop(context, callback)
        }
        check(code == ByedpiEngineService.RESULT_STOPPED || code == ByedpiEngineService.RESULT_FAILED) {
            "Unexpected ByeDPI engine stop result: $code"
        }
        check(awaitPortClosed()) { "ByeDPI SOCKS listener still accepts TCP connections after cleanup Stop" }
    }

    private fun isSocksListenerOpen(): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress("127.0.0.1", PORT), 150)
            true
        } catch (_: java.io.IOException) {
            false
        } finally {
            try {
                socket.close()
            } catch (_: java.io.IOException) {
                // The probe outcome, not a redundant close, decides.
            }
        }
    }

    /** The persisted cascade marker clears once the orchestrator's stop reaches its terminal. */
    private fun awaitStopCascadeSettled(
        context: Context,
        timeoutMs: Long = OWNER_STOP_TIMEOUT_MS,
    ): Boolean {
        val preferences = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!preferences.getBoolean(KEY_PROXY_STOP_CASCADE_PENDING, false)) return true
            SystemClock.sleep(50)
        }
        return false
    }

    private fun stopVpn(context: Context) {
        val code = requestStop("HEV VPN", VpnModeService.RESULT_STOPPED, VpnModeService.RESULT_FAILED) { callback ->
            VpnModeService.stop(context, callback)
        }
        check(code == VpnModeService.RESULT_STOPPED || code == VpnModeService.RESULT_FAILED) {
            "Unexpected HEV VPN stop result: $code"
        }
        check(awaitVpnNetworkAbsent(context)) { "Android still exposes a VPN network after cleanup Stop" }
    }

    private fun requestStop(label: String, vararg terminalCodes: Int, sendStop: (ResultReceiver) -> Unit): Int {
        val delivered = CountDownLatch(1)
        val resultCode = AtomicInteger(Int.MIN_VALUE)
        val localReceiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(code: Int, resultData: android.os.Bundle?) {
                if (terminalCodes.contains(code)) {
                    resultCode.set(code)
                    delivered.countDown()
                }
            }
        }
        sendStop(asBinderProxy(localReceiver))
        check(delivered.await(OWNER_STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            "$label did not acknowledge terminal cleanup Stop within ${OWNER_STOP_TIMEOUT_MS}ms"
        }
        return resultCode.get()
    }

    private fun asBinderProxy(receiver: ResultReceiver): ResultReceiver {
        val parcel = Parcel.obtain()
        return try {
            receiver.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun awaitVpnNetworkAbsent(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + OWNER_STOP_TIMEOUT_MS
        var absentSince = 0L
        while (SystemClock.elapsedRealtime() < deadline) {
            val vpnPresent = connectivity.allNetworks.any { network ->
                connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
            if (vpnPresent) {
                absentSince = 0L
            } else {
                val now = SystemClock.elapsedRealtime()
                if (absentSince == 0L) absentSince = now
                if (now - absentSince >= RESOURCE_QUIET_MS) return true
            }
            SystemClock.sleep(50)
        }
        return false
    }

}
