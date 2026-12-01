package io.github.firstagentdev.byezapret

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Independent foreground service owning the local Telegram MTProto listener on 127.0.0.1:1443
 * (INV1 / INV6 / INV7). Never touches Android's VPN slot and survives Recents swipe.
 */
class TgRelayService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val acceptExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tg-relay-accept").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var activePort: Int = TgRelayConfig.DEFAULT_PORT
    @Volatile private var activeSecret: String = ""
    @Volatile private var receiver: ResultReceiver? = null
    @Volatile private var activeGeneration: Int = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        receiver = intent?.getParcelableExtra(EXTRA_RECEIVER)
        val gen = intent?.getIntExtra(EXTRA_GENERATION, 0) ?: 0
        when (intent?.action) {
            ACTION_START -> {
                val port = intent.getIntExtra(EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                val secret = intent.getStringExtra(EXTRA_SECRET).orEmpty()
                startRelay(port, secret, gen)
            }
            ACTION_STOP -> stopRelay(startId)
            else -> {
                sendResult(RESULT_FAILED, activePort, "Неизвестная команда TG-релея", gen)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startRelay(port: Int, secret: String, generation: Int) {
        if (running.get()) {
            sendResult(RESULT_READY, activePort, null, generation)
            return
        }
        val validation = TgRelayConfigCodec.validate(port = port, secretHex = secret)
        if (validation is TgConfigValidation.Rejected) {
            sendResult(RESULT_FAILED, port, validation.reason, generation)
            stopSelf()
            return
        }
        activePort = port
        activeSecret = secret
        activeGeneration = generation
        createNotificationChannel()
        startForegroundCompat(buildNotification("TG-прокси запускается (127.0.0.1:$port)"))

        acceptExecutor.execute {
            val socket = try {
                ServerSocket(port, 64, InetAddress.getByName(TgRelayConfig.DEFAULT_HOST))
            } catch (failure: IOException) {
                val safeMsg = TgLogCensor.censor(
                    failure.message ?: "Не удалось открыть порт 127.0.0.1:$port",
                    secrets = listOf(activeSecret),
                )
                Log.e(TAG, "Failed to bind TG listener: $safeMsg")
                mainHandler.post {
                    sendResult(RESULT_FAILED, port, safeMsg, generation)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                return@execute
            }

            serverSocket = socket
            running.set(true)
            isActive = true
            Log.i(TAG, "TG local listener bound on 127.0.0.1:$port")
            mainHandler.post {
                updateNotification("TG-прокси активен: 127.0.0.1:$port")
                sendResult(RESULT_READY, port, null, generation)
            }

            try {
                while (running.get() && !socket.isClosed) {
                    val client = socket.accept()
                    // SLICE-I04-2 will attach MtprotoObf2 + WS/CF-H2 session relay here.
                    try {
                        client.close()
                    } catch (_: IOException) {
                    }
                }
            } catch (_: SocketException) {
                // Expected when stopRelay() closes serverSocket.
            } catch (failure: IOException) {
                val safeMsg = TgLogCensor.censor(failure.message ?: "Ошибка TG listener", secrets = listOf(activeSecret))
                Log.e(TAG, "TG accept loop error: $safeMsg")
            } finally {
                running.set(false)
                isActive = false
                try {
                    socket.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun stopRelay(startId: Int) {
        running.set(false)
        isActive = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        sendResult(RESULT_STOPPED, activePort, null, activeGeneration)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep foreground TG relay alive when swiped from Recents (INV6 / INV7).
        Log.i(TAG, "Task removed; keeping foreground TG relay alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running.set(false)
        isActive = false
        try {
            serverSocket?.close()
        } catch (_: IOException) {
        }
        serverSocket = null
        acceptExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun sendResult(code: Int, port: Int, error: String?, generation: Int) {
        val bundle = Bundle().apply {
            putInt(EXTRA_PORT, port)
            putInt(EXTRA_GENERATION, generation)
            if (error != null) putString(EXTRA_ERROR, error)
        }
        receiver?.send(code, bundle)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL,
            "ByeZapret TG Proxy",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        private const val TAG = "TgRelayService"
        private const val NOTIFICATION_ID = 1443
        private const val NOTIFICATION_CHANNEL = "tg_relay"

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_TG_RELAY"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_TG_RELAY"
        const val EXTRA_RECEIVER = "receiver"
        const val EXTRA_PORT = "port"
        const val EXTRA_SECRET = "secret"
        const val EXTRA_GENERATION = "generation"
        const val EXTRA_ERROR = "error"

        const val RESULT_READY = 30
        const val RESULT_STOPPED = 31
        const val RESULT_FAILED = 32

        @Volatile var isActive: Boolean = false
            private set

        fun start(context: Context, config: TgRelayConfig, receiver: ResultReceiver, generation: Int) {
            val intent = Intent(context, TgRelayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, config.port)
                putExtra(EXTRA_SECRET, config.secretHex)
                putExtra(EXTRA_RECEIVER, receiver)
                putExtra(EXTRA_GENERATION, generation)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context, receiver: ResultReceiver) {
            val intent = Intent(context, TgRelayService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECEIVER, receiver)
            }
            context.startService(intent)
        }
    }
}
