package dev.firstagent.androidbypass.acceptance;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ResultReceiver;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** Test-APK UID client: unlike the target app UID, this package must be routed through VPN. */
public final class VpnTrafficProbeService extends Service {
    public static final String EXTRA_RECEIVER = "vpn.acceptance.receiver";
    public static final String EXTRA_PATH = "vpn.acceptance.path";
    public static final String EXTRA_RESPONSE = "vpn.acceptance.response";
    public static final String EXTRA_ERROR = "vpn.acceptance.error";
    public static final String EXTRA_VPN_TRANSPORT = "vpn.acceptance.is_vpn";
    public static final String EXTRA_TEST_UID_DISTINCT = "vpn.acceptance.test_uid_distinct";
    public static final int RESULT_COMPLETE = 1;

    private static final String FIXTURE_HOST = "10.0.2.2";
    private static final int FIXTURE_PORT = 18080;
    private static final int MAX_RESPONSE_BYTES = 16 * 1024;
    private static final String APP_PACKAGE = "io.github.firstagentdev.byezapret";

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @SuppressWarnings("deprecation")
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ResultReceiver receiver = intent == null ? null : (ResultReceiver) intent.getParcelableExtra(EXTRA_RECEIVER);
        Thread worker = new Thread(() -> {
            Bundle data = new Bundle();
            String phase = "connect";
            try (Socket socket = new Socket(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                socket.connect(new InetSocketAddress(FIXTURE_HOST, FIXTURE_PORT), 8_000);
                socket.setSoTimeout(8_000);
                phase = "write";
                String requestPath = intent == null ? null : intent.getStringExtra(EXTRA_PATH);
                if (requestPath == null || !requestPath.startsWith("/") || requestPath.contains(" ")) {
                    requestPath = "/vpn-check";
                }
                byte[] request = ("GET " + requestPath + " HTTP/1.1\r\n"
                        + "Host: android-vpn-fixture\r\n"
                        + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                OutputStream requestStream = socket.getOutputStream();
                requestStream.write(request);
                requestStream.flush();

                phase = "read";
                InputStream responseStream = socket.getInputStream();
                byte[] buffer = new byte[2_048];
                while (true) {
                    int count = responseStream.read(buffer);
                    if (count < 0) break;
                    output.write(buffer, 0, count);
                    if (output.size() > MAX_RESPONSE_BYTES) {
                        throw new IOException("Fixture response exceeded limit");
                    }
                }
                data.putString(EXTRA_RESPONSE, output.toString(StandardCharsets.US_ASCII.name()));
            } catch (Exception failure) {
                data.putString(EXTRA_ERROR, phase + ":" + failure.getClass().getSimpleName());
            }

            captureRouteFacts(data);
            if (receiver != null) receiver.send(RESULT_COMPLETE, data);
            stopSelf(startId);
        }, "vpn-acceptance-probe");
        worker.setDaemon(true);
        worker.start();
        return START_NOT_STICKY;
    }

    private void captureRouteFacts(Bundle data) {
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        Network active = connectivity == null ? null : connectivity.getActiveNetwork();
        NetworkCapabilities capabilities = active == null ? null : connectivity.getNetworkCapabilities(active);
        boolean usesVpn = capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        int testUid = getApplicationInfo().uid;
        try {
            int targetUid = getPackageManager().getApplicationInfo(APP_PACKAGE, 0).uid;
            data.putBoolean(EXTRA_TEST_UID_DISTINCT, testUid != targetUid);
        } catch (PackageManager.NameNotFoundException missingTarget) {
            data.putString(EXTRA_ERROR, "TargetPackageNotFound");
        }
        data.putBoolean(EXTRA_VPN_TRANSPORT, usesVpn);
    }
}
