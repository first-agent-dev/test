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
        val worker = Thread({
            val data = Bundle()
            try {
                val socket = Socket()
                val response: String
                try {
                    socket.connect(InetSocketAddress(FIXTURE_HOST, FIXTURE_PORT), 8_000)
                    socket.soTimeout = 8_000
                    val request = (
                        "GET /vpn-check HTTP/1.1\r\n" +
                            "Host: android-vpn-fixture\r\n" +
                            "Connection: close\r\n\r\n"
                        ).getBytes(StandardCharsets.US_ASCII)
                    val requestStream = socket.getOutputStream()
                    requestStream.write(request)
                    requestStream.flush()

                    val output = ByteArrayOutputStream()
                    try {
                        val buffer = ByteArray(2048)
                        while (true) {
                            val count = socket.getInputStream().read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            if (output.size() > MAX_RESPONSE_BYTES) {
                                throw java.io.IOException("Fixture response exceeded limit")
                            }
                        }
                        response = output.toString(StandardCharsets.US_ASCII.name())
                    } finally {
                        output.close()
                    }
                } finally {
                    socket.close()
                }
                data.putString(EXTRA_RESPONSE, response)
            } catch (failure: Exception) {
                data.putString(EXTRA_ERROR, failure.javaClass.simpleName)
            }
            captureRouteFacts(data)
            receiver?.send(RESULT_COMPLETE, data)
            stopSelf(startId)
        }, "vpn-acceptance-probe")
        worker.isDaemon = true
        worker.start()
        return START_NOT_STICKY
    }

    private fun captureRouteFacts(data: Bundle) {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val active = connectivity.activeNetwork
        val caps = if (active == null) null else connectivity.getNetworkCapabilities(active)
        val testUid = applicationInfo.uid
        val targetAppUid = packageManager.getApplicationInfo(APP_PACKAGE, 0).uid
        data.putBoolean(EXTRA_VPN_TRANSPORT, caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
        data.putBoolean(EXTRA_TEST_UID_DISTINCT, testUid != targetAppUid)
    }

    @Suppress("DEPRECATION")
    private fun Intent.resultReceiver(): ResultReceiver? =
        getParcelableExtra(EXTRA_RECEIVER) as? ResultReceiver

    companion object {
        const val EXTRA_RECEIVER = "vpn.acceptance.receiver"
        const val EXTRA_RESPONSE = "vpn.acceptance.response"
        const val EXTRA_ERROR = "vpn.acceptance.error"
        const val EXTRA_VPN_TRANSPORT = "vpn.acceptance.is_vpn"
        const val EXTRA_TEST_UID_DISTINCT = "vpn.acceptance.test_uid_distinct"
        const val RESULT_COMPLETE = 1
        private const val FIXTURE_HOST = "10.0.2.2"
        private const val FIXTURE_PORT = 18080
        private const val MAX_RESPONSE_BYTES = 16 * 1024
        private const val APP_PACKAGE = "io.github.firstagentdev.byezapret"
    }
}
