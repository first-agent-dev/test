package dev.firstagent.androidbypass.acceptance;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Test-APK-UID HTTP probe. The visible test-only Activity avoids forbidden background service starts;
 * the unbound socket is created here, under the androidTest package UID, so Android applies the
 * VPN's per-UID routing policy rather than the target app's deliberately excluded UID.
 */
public final class VpnTrafficProbeActivity extends Activity {
    public static final String ACTION_RESULT = "dev.firstagent.androidbypass.acceptance.VPN_PROBE_RESULT";
    public static final String ACTION_CANCEL = "dev.firstagent.androidbypass.acceptance.VPN_PROBE_CANCEL";
    public static final String EXTRA_REQUEST_ID = "vpn.acceptance.request_id";
    public static final String EXTRA_PATH = "vpn.acceptance.path";
    public static final String EXTRA_RESPONSE = "vpn.acceptance.response";
    public static final String EXTRA_ERROR = "vpn.acceptance.error";
    public static final String EXTRA_VPN_BEFORE = "vpn.acceptance.vpn_before";
    public static final String EXTRA_VPN_AFTER = "vpn.acceptance.vpn_after";
    public static final String EXTRA_FOREGROUND_AT_START = "vpn.acceptance.foreground_at_start";
    public static final String EXTRA_FOREGROUND_AFTER = "vpn.acceptance.foreground_after";
    public static final String EXTRA_TEST_UID = "vpn.acceptance.test_uid";
    public static final String EXTRA_TARGET_UID = "vpn.acceptance.target_uid";
    public static final String EXTRA_PHASE = "vpn.acceptance.phase";
    public static final String EXTRA_DURATION_MS = "vpn.acceptance.duration_ms";

    private static final String TAG = "VpnTrafficProbe";
    private static final String APP_PACKAGE = "io.github.firstagentdev.byezapret";
    private static final String FIXTURE_HOST = "10.0.2.2";
    private static final int FIXTURE_PORT = 18080;
    private static final int MAX_RESPONSE_BYTES = 16 * 1024;
    private static final long REQUEST_TIMEOUT_MS = 8_000L;
    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vpn-acceptance-test-uid-probe");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean probeStarted = new AtomicBoolean(false);
    private final BroadcastReceiver cancelReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String cancelId = intent.getStringExtra(EXTRA_REQUEST_ID);
            if (requestId == null || !requestId.equals(cancelId)) return;
            Log.w(TAG, "probe-cancel requestId=" + requestId + " phase=timeout-cleanup");
            Socket socket = activeSocket;
            if (socket != null) {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // The worker also closes the socket in its finally block.
                }
            }
            worker.shutdownNow();
            finish();
        }
    };
    private volatile boolean cancelReceiverRegistered;
    private volatile Socket activeSocket;
    private volatile String requestId;
    private volatile String requestPath;
    private volatile boolean resumed;
    private volatile boolean windowFocused;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView status = new TextView(this);
        status.setText("VPN acceptance test traffic probe running");
        status.setPadding(32, 32, 32, 32);
        setContentView(status);

        Intent launch = getIntent();
        requestId = launch == null ? null : launch.getStringExtra(EXTRA_REQUEST_ID);
        requestPath = launch == null ? null : launch.getStringExtra(EXTRA_PATH);
        IntentFilter cancelFilter = new IntentFilter(ACTION_CANCEL);
        registerCancelReceiver(cancelFilter);
        Log.i(TAG, "onCreate requestId=" + requestId + " path=" + requestPath);
        if (!isValidRequest(requestId, requestPath)) {
            finishWithError(requestId, "invalid_request");
        }
    }

    @SuppressWarnings("deprecation")
    private void registerCancelReceiver(IntentFilter filter) {
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(cancelReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(cancelReceiver, filter);
        }
        cancelReceiverRegistered = true;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Log.i(TAG, "onNewIntent requestId=" + intent.getStringExtra(EXTRA_REQUEST_ID)
                + " path=" + intent.getStringExtra(EXTRA_PATH)
                + " currentRequestId=" + requestId + " currentPath=" + requestPath);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        Log.i(TAG, "onResume requestId=" + requestId + " path=" + requestPath);
        startProbeIfForeground();
    }

    @Override
    protected void onPause() {
        resumed = false;
        Log.i(TAG, "onPause requestId=" + requestId + " path=" + requestPath);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        Log.i(TAG, "windowFocusChanged requestId=" + requestId + " path=" + requestPath
                + " focused=" + hasFocus + " resumed=" + resumed);
        startProbeIfForeground();
    }

    private void startProbeIfForeground() {
        if (resumed && windowFocused && requestId != null && requestPath != null
                && probeStarted.compareAndSet(false, true)) {
            Log.i(TAG, "probe-start requestId=" + requestId + " path=" + requestPath);
            worker.execute(() -> executeProbe(requestId, requestPath));
        }
    }

    private boolean isValidRequest(String id, String path) {
        if (id == null || path == null) return false;
        try {
            UUID.fromString(id);
        } catch (IllegalArgumentException invalidId) {
            return false;
        }
        return "/vpn-check".equals(path) || "/not-vpn-check".equals(path);
    }

    private void executeProbe(String id, String path) {
        Bundle result = new Bundle();
        AtomicReference<String> phase = new AtomicReference<>("setup");
        long startedAt = SystemClock.elapsedRealtime();
        result.putString(EXTRA_REQUEST_ID, id);
        result.putInt(EXTRA_TEST_UID, getApplicationInfo().uid);
        result.putBoolean(EXTRA_FOREGROUND_AT_START, resumed && windowFocused);
        try {
            phase.set("foreground-check");
            if (!resumed || !windowFocused) {
                throw new IOException("probe Activity lost foreground focus before socket request");
            }
            phase.set("target-uid-lookup");
            int targetUid = getPackageManager().getApplicationInfo(APP_PACKAGE, 0).uid;
            result.putInt(EXTRA_TARGET_UID, targetUid);
            phase.set("vpn-state-before");
            result.putBoolean(EXTRA_VPN_BEFORE, activeNetworkUsesVpn());
            result.putString(EXTRA_RESPONSE, requestFixture(path, id, phase));
        } catch (Exception failure) {
            result.putString(EXTRA_PHASE, phase.get());
            result.putString(EXTRA_ERROR, failure.getClass().getSimpleName() + ":" + safeMessage(failure));
            Log.e(TAG, "Fixture probe failed at phase=" + phase.get()
                    + " target=" + FIXTURE_HOST + ":" + FIXTURE_PORT
                    + " vpnBefore=" + result.getBoolean(EXTRA_VPN_BEFORE)
                    + " resumed=" + resumed + " windowFocused=" + windowFocused, failure);
        } finally {
            phase.compareAndSet("setup", "vpn-state-after");
            result.putString(EXTRA_PHASE, phase.get());
            result.putLong(EXTRA_DURATION_MS, SystemClock.elapsedRealtime() - startedAt);
            result.putBoolean(EXTRA_VPN_AFTER, activeNetworkUsesVpn());
            result.putBoolean(EXTRA_FOREGROUND_AFTER, resumed && windowFocused);
            activeSocket = null;
        }
        publishResult(result);
    }

    private String requestFixture(String path, String id, AtomicReference<String> phase) throws IOException {
        long deadline = SystemClock.elapsedRealtime() + REQUEST_TIMEOUT_MS;
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        Socket socket = new Socket();
        activeSocket = socket;
        try {
            phase.set("socket-connect");
            int connectTimeout = remainingTimeout(deadline, CONNECT_TIMEOUT_MS);
            socket.connect(new InetSocketAddress(FIXTURE_HOST, FIXTURE_PORT), connectTimeout);
            phase.set("http-write");
            OutputStream requestStream = socket.getOutputStream();
            String request = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: android-vpn-fixture\r\n"
                    + "X-Arena-Probe-Id: " + id + "\r\n"
                    + "Connection: close\r\n\r\n";
            requestStream.write(request.getBytes(StandardCharsets.US_ASCII));
            requestStream.flush();

            phase.set("http-read");
            InputStream input = socket.getInputStream();
            byte[] buffer = new byte[2_048];
            while (true) {
                socket.setSoTimeout(remainingTimeout(deadline, (int) REQUEST_TIMEOUT_MS));
                int count = input.read(buffer);
                if (count < 0) break;
                response.write(buffer, 0, count);
                if (response.size() > MAX_RESPONSE_BYTES) {
                    throw new IOException("fixture response exceeded limit");
                }
            }
            phase.set("complete");
            return response.toString(StandardCharsets.US_ASCII.name());
        } finally {
            socket.close();
        }
    }

    private int remainingTimeout(long deadline, int ceilingMs) throws IOException {
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (remaining <= 0) throw new IOException("fixture request deadline exceeded");
        return (int) Math.min(remaining, Math.max(1, ceilingMs));
    }

    private boolean activeNetworkUsesVpn() {
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        if (connectivity == null) return false;
        Network active = connectivity.getActiveNetwork();
        if (active == null) return false;
        NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(active);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private void finishWithError(String id, String error) {
        Bundle result = new Bundle();
        result.putString(EXTRA_REQUEST_ID, id);
        result.putString(EXTRA_ERROR, error);
        result.putInt(EXTRA_TEST_UID, getApplicationInfo().uid);
        publishResult(result);
    }

    private void publishResult(Bundle result) {
        // Instrumentation's receiver is registered under the target app context because
        // it shares the target process. Address the response there; the actual HTTP socket
        // above remains created by this test-APK Activity and its distinct UID.
        Intent response = new Intent(ACTION_RESULT)
                .setPackage(APP_PACKAGE)
                .putExtras(result);
        String responseText = result.getString(EXTRA_RESPONSE);
        int lineEnd = responseText == null ? -1 : responseText.indexOf('\n');
        String statusLine = responseText == null ? "none"
                : responseText.substring(0, lineEnd < 0 ? responseText.length() : lineEnd).trim();
        Log.i(TAG, "publish-result requestId=" + result.getString(EXTRA_REQUEST_ID)
                + " currentPath=" + requestPath
                + " phase=" + result.getString(EXTRA_PHASE)
                + " error=" + result.getString(EXTRA_ERROR)
                + " status=" + statusLine
                + " durationMs=" + result.getLong(EXTRA_DURATION_MS, -1L));
        sendBroadcast(response);
        runOnUiThread(this::finish);
    }

    private String safeMessage(Exception failure) {
        String message = failure.getMessage();
        return message == null ? "no message" : message.replace('\n', ' ').replace('\r', ' ');
    }

    @Override
    protected void onDestroy() {
        Log.i(TAG, "onDestroy requestId=" + requestId + " path=" + requestPath
                + " probeStarted=" + probeStarted.get());
        worker.shutdownNow();
        if (cancelReceiverRegistered) {
            unregisterReceiver(cancelReceiver);
            cancelReceiverRegistered = false;
        }
        Socket socket = activeSocket;
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Best-effort cancellation on activity teardown.
            }
        }
        super.onDestroy();
    }
}
