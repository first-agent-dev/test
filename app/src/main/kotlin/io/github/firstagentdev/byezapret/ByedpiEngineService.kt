package io.github.firstagentdev.byezapret

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** One-shot native runner in :engine; the process is the reset and final stop fallback. */
class ByedpiEngineService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val runner = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-engine").apply { isDaemon = true }
    }
    private val readiness = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-engine-readiness").apply { isDaemon = true }
    }
    private val state = AtomicReference(EngineLifecycleState.IDLE)
    private val stopRequested = AtomicBoolean(false)
    private val terminalResultSent = AtomicBoolean(false)
    private val readinessTimedOut = AtomicBoolean(false)
    private val lifecycleLock = Any()
    @Volatile private var callback: ResultReceiver? = null
    @Volatile private var startIdForStop = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startIdForStop = startId
        if (intent == null) {
            sendResult(null, RESULT_FAILED, "Пустая команда ByeDPI")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_START -> startEngine(intent, startId)
            ACTION_STOP -> stopEngine(intent, startId)
            ACTION_STATUS -> reportStatus(intent, startId)
            else -> {
                sendResult(intent.resultReceiver(), RESULT_FAILED, "Неизвестная команда ByeDPI")
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun reportStatus(intent: Intent, startId: Int) {
        val receiver = intent.resultReceiver()
        if (receiver != null) callback = receiver
        val queryId = intent.getLongExtra(EXTRA_STATUS_QUERY_ID, -1L)
        val current = state.get()
        val result = when (current) {
            EngineLifecycleState.IDLE, EngineLifecycleState.TERMINAL -> RESULT_STOPPED
            EngineLifecycleState.STARTING -> RESULT_STARTING
            EngineLifecycleState.READY -> RESULT_READY
            EngineLifecycleState.STOPPING -> RESULT_STOPPING
        }
        sendResult(receiver, result, null, queryId)
        if (current == EngineLifecycleState.IDLE || current == EngineLifecycleState.TERMINAL) {
            // Retire only this status start id. Unlike an explicit Stop, a query must
            // not schedule a delayed process kill that could race a subsequent Start.
            stopSelfResult(startId)
        }
    }

    private fun startEngine(intent: Intent, startId: Int) {
        val receiver = intent.resultReceiver()
        val arguments = intent.getStringArrayExtra(EXTRA_ARGUMENTS)
        if (receiver == null || arguments.isNullOrEmpty() || arguments.size > MAX_ARGUMENTS ||
            arguments.any { it.isEmpty() || '\u0000' in it } || arguments.sumOf(String::length) > MAX_ARGUMENT_CHARS
        ) {
            sendResult(receiver, RESULT_FAILED, "Некорректные аргументы запуска ByeDPI")
            stopSelf(startId)
            return
        }
        if (!state.compareAndSet(EngineLifecycleState.IDLE, EngineLifecycleState.STARTING)) {
            sendResult(receiver, RESULT_FAILED, "Процесс ByeDPI уже запускался")
            return
        }

        callback = receiver
        startIdForStop = startId
        Log.i(TAG, "Starting isolated engine with ${arguments.size} native arguments")
        createNotificationChannel()
        startForegroundCompat(notification(getString(R.string.engine_notification_starting)))

        runner.execute {
            val result = runCatching { ByedpiNativeBridge.nativeRun(arguments) }
            val (wasStopped, readinessExpired) = synchronized(lifecycleLock) {
                val stopped = stopRequested.get()
                val readinessTimedOutAtExit = readinessTimedOut.get()
                state.set(EngineLifecycleState.TERMINAL)
                stopped to readinessTimedOutAtExit
            }
            val terminalOutcome = engineTerminalOutcome(wasStopped, readinessExpired)
            val error = when {
                readinessExpired -> "ByeDPI не подтвердил SOCKS5 readiness до истечения срока"
                terminalOutcome == EngineTerminalOutcome.STOPPED -> null
                result.isFailure -> result.exceptionOrNull()?.message ?: "Ошибка запуска ByeDPI"
                result.getOrNull() != 0 -> "ByeDPI завершился до подтверждения готовности (код ${result.getOrNull()})"
                else -> "ByeDPI завершился неожиданно до остановки"
            }
            sendTerminal(if (terminalOutcome == EngineTerminalOutcome.STOPPED) RESULT_STOPPED else RESULT_FAILED, error)
            stopForegroundAndExit()
        }

        readiness.execute {
            val ready = awaitSocks5Readiness()
            if (ready && state.compareAndSet(EngineLifecycleState.STARTING, EngineLifecycleState.READY)) {
                Log.i(TAG, "SOCKS5 readiness greeting accepted")
                updateNotification(getString(R.string.engine_notification_running))
                sendResult(callback, RESULT_READY, null)
            } else if (!ready) {
                val timeoutWon = synchronized(lifecycleLock) {
                    if (state.compareAndSet(EngineLifecycleState.STARTING, EngineLifecycleState.STOPPING)) {
                        readinessTimedOut.set(true)
                        stopRequested.set(true)
                        true
                    } else {
                        false
                    }
                }
                if (timeoutWon) {
                    Log.w(TAG, "SOCKS5 readiness deadline expired; waiting for native cleanup")
                    sendResult(callback, RESULT_STOPPING, null)
                    requestNativeStop()
                    scheduleKillFallback()
                }
            }
        }
    }

    private fun stopEngine(intent: Intent, startId: Int) {
        Log.i(TAG, "Stop command received in state ${state.get()}")
        intent.resultReceiver()?.let { callback = it }
        startIdForStop = startId
        when (retryEngineStopTransition(state::get, state::compareAndSet) { stopRequested.set(true) }) {
            EngineStopTransition.REQUESTED -> {
                updateNotification(getString(R.string.engine_notification_stopping))
                requestNativeStop()
                scheduleKillFallback()
            }
            EngineStopTransition.ALREADY_STOPPING -> scheduleKillFallback()
            EngineStopTransition.IDLE -> {
                state.set(EngineLifecycleState.TERMINAL)
                sendTerminal(RESULT_STOPPED, null)
                // A stop-only command can create this isolated service process even when
                // cancellation prevented the native engine from starting. Exit it just like
                // a normally completed engine so the idle :engine process is not left cached.
                stopForegroundAndExit()
            }
            EngineStopTransition.TERMINAL -> sendTerminal(RESULT_STOPPED, null)
        }
    }

    private fun awaitSocks5Readiness(): Boolean {
        val deadline = System.nanoTime() + READY_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline && state.get() == EngineLifecycleState.STARTING) {
            if (!ByedpiNativeBridge.nativeListenerBound()) {
                if (!sleepBeforeReadinessRetry()) return false
                continue
            }
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress("127.0.0.1", ByedpiEngineClient.DEFAULT_LISTENER_PORT), 200)
                socket.soTimeout = 400
                socket.getOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00))
                    flush()
                }
                val input = socket.getInputStream()
                if (input.read() == 0x05 && input.read() == 0x00) return true
            } catch (_: IOException) {
                // The native listener has not completed its SOCKS5 greeting yet.
            } finally {
                runCatching { socket.close() }
            }
            if (!sleepBeforeReadinessRetry()) return false
        }
        return false
    }

    private fun sleepBeforeReadinessRetry(): Boolean = try {
        Thread.sleep(50)
        true
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }

    private fun requestNativeStop() {
        runCatching { ByedpiNativeBridge.nativeRequestStop() }
            .onFailure { Log.w(TAG, "Native stop request failed", it) }
    }

    private fun scheduleKillFallback() {
        mainHandler.postDelayed({
            if (state.get() != EngineLifecycleState.TERMINAL) {
                Log.w(TAG, "Engine stop deadline expired; killing isolated process")
                Process.killProcess(Process.myPid())
            }
        }, STOP_TIMEOUT_MS)
    }

    private fun sendTerminal(code: Int, error: String?) {
        if (terminalResultSent.compareAndSet(false, true)) sendResult(callback, code, error)
    }

    private fun sendResult(receiver: ResultReceiver?, code: Int, error: String?, queryId: Long? = null) {
        if (receiver == null) return
        val data = Bundle()
        if (error != null) data.putString(EXTRA_ERROR, error)
        if (queryId != null && queryId >= 0L) data.putLong(EXTRA_STATUS_QUERY_ID, queryId)
        runCatching { receiver.send(code, data) }
            .onFailure { Log.w(TAG, "Engine state callback failed", it) }
    }

    private fun stopForegroundAndExit() {
        mainHandler.post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf(startIdForStop)
            mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, PROCESS_EXIT_GRACE_MS)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.engine_notification_channel), NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification(text))
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        when (retryEngineStopTransition(state::get, state::compareAndSet) { stopRequested.set(true) }) {
            EngineStopTransition.REQUESTED -> {
                requestNativeStop()
                scheduleKillFallback()
            }
            EngineStopTransition.ALREADY_STOPPING, EngineStopTransition.IDLE, EngineStopTransition.TERMINAL -> Unit
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        while (true) {
            val current = state.get()
            if (current != EngineLifecycleState.STARTING && current != EngineLifecycleState.READY) break
            if (state.compareAndSet(current, EngineLifecycleState.STOPPING)) {
                stopRequested.set(true)
                break
            }
        }
        if (state.get() == EngineLifecycleState.STOPPING) {
            stopRequested.set(true)
            requestNativeStop()
            scheduleKillFallback()
        }
        readiness.shutdownNow()
        runner.shutdownNow()
        super.onDestroy()
    }

    private fun Intent.resultReceiver(): ResultReceiver? {
        @Suppress("DEPRECATION")
        return getParcelableExtra(EXTRA_CALLBACK) as? ResultReceiver
    }

    companion object {
        private const val TAG = "ByedpiEngine"
        private const val CHANNEL_ID = "byedpi-engine"
        private const val NOTIFICATION_ID = 3108
        private const val MAX_ARGUMENTS = 128
        private const val MAX_ARGUMENT_CHARS = 4096
        private const val READY_TIMEOUT_MS = 8_000L
        private const val STOP_TIMEOUT_MS = 2_000L
        private const val PROCESS_EXIT_GRACE_MS = 250L

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_BYEDPI"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_BYEDPI"
        const val ACTION_STATUS = "io.github.firstagentdev.byezapret.action.STATUS_BYEDPI"
        const val EXTRA_STATUS_QUERY_ID = "byedpi.status_query_id"
        const val EXTRA_ARGUMENTS = "byedpi.arguments"
        const val EXTRA_CALLBACK = "byedpi.callback"
        const val EXTRA_ERROR = "byedpi.error"
        const val RESULT_READY = 1
        const val RESULT_FAILED = 2
        const val RESULT_STOPPED = 3
        const val RESULT_STARTING = 4
        const val RESULT_STOPPING = 5
    }
}
