package dev.firstagent.androidbypass.acceptance

import android.app.Service
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.IBinder
import android.os.ResultReceiver
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/** Test-APK UID client: unlike the target app UID, this package must be routed through VPN. */
class VpnTrafficProbeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val receiver = intent?.resultReceiver()
        Thread({
            val result = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(FIXTURE_HOST, FIXTURE_PORT), 8_000)
                    socket.soTimeout = 8_000
                    val request = (
                        "GET /vpn-check HTTP/1.1\r\n" +
                            "Host: android-vpn-fixture\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    socket.getOutputStream().apply {
                        write(request)
                        flush()
                    }
                    ByteArrayOutputStream().use { output ->
                        val buffer = ByteArray(2048)
                        while (true) {
                            val count = socket.getInputStream().read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            check(output.size() <= MAX_RESPONSE_BYTES) { "Fixture response exceeded limit" }
                        }
                        output.toString(StandardCharsets.US_ASCII.name())
                    }
                }
            }

            val data = Bundle()
            data.putString(EXTRA_RESPONSE, result.getOrDefault(""))
            data.putString(EXTRA_ERROR, result.exceptionOrNull()?.javaClass?.simpleName)
            captureRouteFacts(data)
            receiver?.send(RESULT_COMPLETE, data)
            stopSelf(startId)
        }, "vpn-acceptance-probe").apply {
            isDaemon = true
            start()
        }
        return START_NOT_STICKY
    }

    private fun captureRouteFacts(data: Bundle) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val active = connectivity.activeNetwork
        val caps = active?.let(connectivity::getNetworkCapabilities)
        val uidRanges = caps?.uids
        val currentUid = applicationInfo.uid
        val appUid = packageManager.getApplicationInfo(APP_PACKAGE, 0).uid
        val telegramUid = try {
            packageManager.getApplicationInfo(TELEGRAM_PACKAGE, 0).uid
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            null
        }

        data.putBoolean(EXTRA_VPN_TRANSPORT, caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
        data.putBoolean(EXTRA_TEST_UID_ROUTED, uidRanges?.any { it.contains(currentUid) } == true)
        data.putBoolean(EXTRA_APP_UID_EXCLUDED, uidRanges != null && uidRanges.none { it.contains(appUid) })
        data.putBoolean(EXTRA_TELEGRAM_INSTALLED, telegramUid != null)
        data.putBoolean(
            EXTRA_TELEGRAM_UID_EXCLUDED,
            telegramUid == null || (uidRanges != null && uidRanges.none { it.contains(telegramUid) }),
        )
    }

    @Suppress("DEPRECATION")
    private fun Intent.resultReceiver(): ResultReceiver? =
        getParcelableExtra(EXTRA_RECEIVER) as? ResultReceiver

    companion object {
        const val EXTRA_RECEIVER = "vpn.acceptance.receiver"
        const val EXTRA_RESPONSE = "vpn.acceptance.response"
        const val EXTRA_ERROR = "vpn.acceptance.error"
        const val EXTRA_VPN_TRANSPORT = "vpn.acceptance.is_vpn"
        const val EXTRA_TEST_UID_ROUTED = "vpn.acceptance.test_uid_routed"
        const val EXTRA_APP_UID_EXCLUDED = "vpn.acceptance.app_uid_excluded"
        const val EXTRA_TELEGRAM_INSTALLED = "vpn.acceptance.telegram_installed"
        const val EXTRA_TELEGRAM_UID_EXCLUDED = "vpn.acceptance.telegram_uid_excluded"
        const val RESULT_COMPLETE = 1
        private const val FIXTURE_HOST = "10.0.2.2"
        private const val FIXTURE_PORT = 18080
        private const val MAX_RESPONSE_BYTES = 16 * 1024
        private const val APP_PACKAGE = "io.github.firstagentdev.byezapret"
        private const val TELEGRAM_PACKAGE = "org.telegram.messenger"
    }
}
