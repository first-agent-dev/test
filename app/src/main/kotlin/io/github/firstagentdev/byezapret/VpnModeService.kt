package io.github.firstagentdev.byezapret

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the Android TUN fd and the single native HEV runner for VPN mode. */
class VpnModeService : VpnService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val readinessExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hev-vpn-readiness").apply { isDaemon = true }
    }
    private val stopRequested = AtomicBoolean(false)
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var nativeThread: Thread? = null
    private var receiver: ResultReceiver? = null
    private var finishStarted = false
    private var startupInProgress = false
    private var startupGeneration = 0
    private var stopWaitInProgress = false
    private var lifecyclePhase = VpnLifecyclePhase.STOPPED
    private var terminalFailure: String? = null
    @Volatile private var nativeReady = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        receiver = intent?.getParcelableExtra(EXTRA_RECEIVER)
        when (intent?.action) {
            ACTION_START -> startTunnel(intent?.getBooleanExtra(EXTRA_REPLACE_EXISTING, false) == true)
            ACTION_STOP -> stopTunnel(RESULT_STOPPED, null)
            ACTION_STATUS -> reportStatus(intent?.getLongExtra(EXTRA_STATUS_QUERY_ID, -1L) ?: -1L, startId)
            else -> {
                finishFailure("Некорректная команда VPN")
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun reportStatus(queryId: Long, startId: Int) {
        val result = when (lifecyclePhase) {
            VpnLifecyclePhase.STOPPING -> RESULT_STOPPING
            VpnLifecyclePhase.READY -> RESULT_READY
            VpnLifecyclePhase.STARTING -> RESULT_STARTING
            VpnLifecyclePhase.STOPPED -> RESULT_STOPPED
            VpnLifecyclePhase.TERMINAL -> if (terminalFailure == null) RESULT_STOPPED else RESULT_FAILED
        }
        sendResult(result, message = terminalFailure.takeIf { result == RESULT_FAILED }, queryId = queryId)
        if (result == RESULT_STOPPED || result == RESULT_FAILED) stopSelf(startId)
    }

    private fun startTunnel(replaceExistingVpn: Boolean) {
        if (startupInProgress || nativeThread != null) {
            // A duplicate start may arrive while readiness or JNI initialization is
            // in progress. Do not report READY until native initialization succeeds.
            if (nativeReady) sendResult(RESULT_READY)
            return
        }
        if (prepare(this) != null) {
            finishFailure("Сначала подтвердите системный запрос VPN")
            stopSelf()
            return
        }

        stopRequested.set(false)
        finishStarted = false
        stopWaitInProgress = false
        lifecyclePhase = VpnLifecyclePhase.STARTING
        terminalFailure = null
        nativeReady = false
        startupInProgress = true
        val generation = ++startupGeneration
        try {
            startForeground(NOTIFICATION_ID, buildNotification(ongoing = true), foregroundType())
            readinessExecutor.execute {
                val socksReady = try {
                    hasReadySocksListener()
                } catch (failure: Exception) {
                    Log.e(TAG, "SOCKS5 readiness probe failed", failure)
                    false
                }
                Log.i(TAG, if (socksReady) "SOCKS5 readiness probe passed" else "SOCKS5 readiness probe did not pass")
                mainHandler.post {
                    continueTunnelStart(generation, replaceExistingVpn, socksReady)
                }
            }
        } catch (failure: Exception) {
            startupInProgress = false
            startupGeneration++
            Log.e(TAG, "Could not begin VPN startup", failure)
            finishFailure(failure.message ?: "Не удалось запустить VPN")
            stopSelf()
        }
    }

    private fun continueTunnelStart(
        generation: Int,
        replaceExistingVpn: Boolean,
        socksReady: Boolean,
    ) {
        if (generation != startupGeneration || !startupInProgress || stopRequested.get() || finishStarted) return
        startupInProgress = false
        if (!socksReady) {
            finishFailure("Сначала запустите ByeDPI SOCKS5 на 127.0.0.1:1080")
            stopSelf()
            return
        }

        try {
            if (hasActiveVpnNetwork() && !replaceExistingVpn) {
                finishFailure("Обнаружен другой VPN; выберите явную замену или используйте только Proxy")
                stopSelf()
                return
            }
            val descriptor = establishTunnel()
            if (descriptor == null) {
                finishFailure("Android не создал TUN-интерфейс")
                stopSelf()
                return
            }
            tunDescriptor = descriptor
            nativeThread = Thread({
                val result = try {
                    HevNativeBridge.nativeRun(
                        HevVpnConfig.yaml(),
                        descriptor.fd,
                        HevNativeBridge.InitializationCallback { initResult ->
                            mainHandler.post { onNativeInitialized(initResult) }
                        },
                    )
                } catch (failure: Throwable) {
                    Log.e(TAG, "Pinned HEV runner terminated", failure)
                    HevNativeBridge.INITIALIZATION_FAILED
                }
                mainHandler.post { onNativeReturned(result) }
            }, "hev-vpn-tunnel").apply {
                isDaemon = true
                start()
            }
        } catch (failure: Exception) {
            Log.e(TAG, "Could not establish VPN", failure)
            finishFailure(failure.message ?: "Не удалось запустить VPN")
            stopSelf()
        }
    }

    private fun hasReadySocksListener(): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(HevVpnConfig.SOCKS_HOST, HevVpnConfig.SOCKS_PORT), 400)
                socket.soTimeout = 400
                socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                socket.getOutputStream().flush()
                socket.getInputStream().read() == 0x05 && socket.getInputStream().read() == 0x00
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun hasActiveVpnNetwork(): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        return connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } || connectivity.activeNetwork?.let { active ->
            connectivity.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
    }

    private fun establishTunnel(): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(HevVpnConfig.MTU)
            .setBlocking(false)
            .addAddress(HevVpnConfig.IPV4_ADDRESS, 32)
            .addAddress(HevVpnConfig.IPV6_ADDRESS, 128)
            .addDnsServer(HevVpnConfig.IPV4_DNS)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .addDisallowedApplication(packageName)

        // The official Telegram client must keep its direct relay egress. The
        // separate relay component is not present in this app yet, so its UID
        // is deliberately not guessed or synthesized here.
        try {
            builder.addDisallowedApplication(TELEGRAM_PACKAGE)
        } catch (_: PackageManager.NameNotFoundException) {
            // No installed official Telegram package means there is no UID to route.
        }
        return builder.establish()
    }

    private fun onNativeInitialized(result: Int) {
        if (result == HevNativeBridge.INITIALIZED) {
            nativeReady = true
            lifecyclePhase = if (stopRequested.get()) VpnLifecyclePhase.STOPPING else VpnLifecyclePhase.READY
            isActive = true
            if (stopRequested.get()) {
                HevNativeBridge.nativeStop()
                return
            }
            sendResult(RESULT_READY)
            updateNotification("VPN активен; HEV инициализирован")
        } else {
            // nativeRun() owns cleanup and returns only after it has released its
            // workers; report failure from onNativeReturned(), not mid-cleanup.
            Log.e(TAG, "HEV initialization failed with status $result")
        }
    }

    private fun onNativeReturned(result: Int) {
        if (stopRequested.get()) {
            finishStopped()
        } else if (result == HevNativeBridge.INITIALIZATION_FAILED) {
            finishFailure("HEV не смог инициализировать TUN-интерфейс")
        } else {
            finishFailure("Нативный HEV-движок неожиданно завершился (код $result)")
        }
    }

    private fun stopTunnel(resultCode: Int, message: String?) {
        val decision = vpnStopDecision(lifecyclePhase)
        when (decision) {
            VpnStopDecision.REQUEST_NATIVE_STOP -> {
                lifecyclePhase = VpnLifecyclePhase.STOPPING
                stopRequested.set(true)
                if (nativeReady) HevNativeBridge.nativeStop()
            }
            VpnStopDecision.WAIT_FOR_TERMINAL -> Unit
            VpnStopDecision.ALREADY_TERMINAL -> {
                if (message != null) sendResult(RESULT_FAILED, message)
                finishStopped(resultCode)
                return
            }
        }
        if (message != null) sendResult(RESULT_FAILED, message)

        val worker = nativeThread
        if (worker == null || !worker.isAlive) {
            finishStopped(resultCode)
            return
        }
        // An explicit Stop may be repeated while the native callback is outstanding.
        // Reuse its one waiter and native request rather than multiplying callbacks.
        if (stopWaitInProgress) return
        stopWaitInProgress = true
        Thread({
            try {
                worker.join(STOP_TIMEOUT_MS)
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            mainHandler.post {
                stopWaitInProgress = false
                if (finishStarted) return@post
                if (worker.isAlive) {
                    // A deadline is not a terminal failure: preserve STOPPING and wait
                    // for onNativeReturned() to report the actual cleanup result.
                    sendResult(RESULT_STOPPING)
                    updateNotification("HEV ещё освобождает туннель; ожидание завершения")
                } else {
                    finishStopped(resultCode)
                }
            }
        }, "hev-vpn-stop").apply {
            isDaemon = true
            start()
        }
    }

    override fun onRevoke() {
        // VpnService documents that this callback may arrive on a Binder thread.
        // Keep all lifecycle state and descriptor ownership on the service main looper.
        if (!mainHandler.post { stopTunnel(RESULT_STOPPED, null) }) {
            Log.e(TAG, "Could not enqueue VPN revoke cleanup on the service main looper")
        }
    }

    override fun onDestroy() {
        startupInProgress = false
        startupGeneration++
        readinessExecutor.shutdownNow()
        if (nativeThread?.isAlive == true && !stopRequested.get()) {
            stopRequested.set(true)
            if (nativeReady) HevNativeBridge.nativeStop()
        }
        super.onDestroy()
    }

    private fun finishStopped(resultCode: Int = RESULT_STOPPED) {
        if (finishStarted) return
        finishStarted = true
        lifecyclePhase = VpnLifecyclePhase.STOPPED
        terminalFailure = null
        stopWaitInProgress = false
        startupInProgress = false
        startupGeneration++
        closeTun()
        nativeThread = null
        nativeReady = false
        isActive = false
        sendResult(resultCode)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finishFailure(message: String) {
        if (finishStarted) return
        finishStarted = true
        lifecyclePhase = VpnLifecyclePhase.TERMINAL
        terminalFailure = message
        stopWaitInProgress = false
        startupInProgress = false
        startupGeneration++
        stopRequested.set(true)
        closeTun()
        nativeReady = false
        isActive = false
        sendResult(RESULT_FAILED, message)
        updateNotification("VPN остановлен из-за ошибки")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeTun() {
        try {
            tunDescriptor?.close()
        } catch (failure: IOException) {
            Log.w(TAG, "Closing TUN descriptor failed", failure)
        } finally {
            tunDescriptor = null
        }
    }

    private fun sendResult(code: Int, message: String? = null, queryId: Long? = null) {
        val data = if (message == null && queryId == null) null else android.os.Bundle().apply {
            if (message != null) putString(EXTRA_ERROR, message)
            if (queryId != null && queryId >= 0L) putLong(EXTRA_STATUS_QUERY_ID, queryId)
        }
        receiver?.send(code, data)
    }

    private fun buildNotification(
        ongoing: Boolean,
        content: String = getString(R.string.vpn_notification_starting),
    ): Notification {
        ensureNotificationChannel()
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setContentIntent(openApp)
            .setOngoing(ongoing)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID,
            buildNotification(ongoing = !stopRequested.get(), content = text),
        )
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(NOTIFICATION_CHANNEL) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        NOTIFICATION_CHANNEL,
                        getString(R.string.vpn_notification_channel),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }
    }

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else {
            0
        }

    companion object {
        @Volatile var isActive: Boolean = false
            private set

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_VPN"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_VPN"
        const val ACTION_STATUS = "io.github.firstagentdev.byezapret.action.STATUS_VPN"
        const val EXTRA_STATUS_QUERY_ID = "vpn.status_query_id"
        const val EXTRA_RECEIVER = "vpn.result.receiver"
        const val EXTRA_ERROR = "vpn.error"
        const val EXTRA_REPLACE_EXISTING = "vpn.replace.existing"
        const val RESULT_READY = 20
        const val RESULT_STOPPED = 21
        const val RESULT_FAILED = 22
        const val RESULT_STARTING = 23
        const val RESULT_STOPPING = 24
        private const val TELEGRAM_PACKAGE = "org.telegram.messenger"
        private const val NOTIFICATION_ID = 1081
        private const val NOTIFICATION_CHANNEL = "vpn_mode"
        private const val STOP_TIMEOUT_MS = 5_000L
        private const val TAG = "VpnModeService"

        fun start(
            serviceContext: android.content.Context,
            resultReceiver: ResultReceiver,
            replaceExistingVpn: Boolean,
        ) {
            val intent = Intent(serviceContext, VpnModeService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RECEIVER, resultReceiver)
                .putExtra(EXTRA_REPLACE_EXISTING, replaceExistingVpn)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                serviceContext.startForegroundService(intent)
            } else {
                serviceContext.startService(intent)
            }
        }

        fun stop(serviceContext: android.content.Context, resultReceiver: ResultReceiver) {
            serviceContext.startService(
                Intent(serviceContext, VpnModeService::class.java)
                    .setAction(ACTION_STOP)
                    .putExtra(EXTRA_RECEIVER, resultReceiver),
            )
        }

        /** Reattaches the visible UI to service-owned lifecycle state without starting a tunnel. */
        fun queryStatus(
            serviceContext: android.content.Context,
            resultReceiver: ResultReceiver,
            queryId: Long,
        ) {
            serviceContext.startService(
                Intent(serviceContext, VpnModeService::class.java)
                    .setAction(ACTION_STATUS)
                    .putExtra(EXTRA_RECEIVER, resultReceiver)
                    .putExtra(EXTRA_STATUS_QUERY_ID, queryId),
            )
        }
    }
}
