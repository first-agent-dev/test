package io.github.firstagentdev.byezapret

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal fun Context.strategyChecks() =
    StrategyChecks(File(noBackupFilesDir, StrategyChecks.FILE), ByedpiEngineClient.REVISION)

internal fun Context.labJournalDirectory() = File(noBackupFilesDir, "lab")

/**
 * CT-I07-3.2: the check of all strategies, in a process of its own (`:lab`) and only while it runs. An
 * engine that crashes on some line takes neither the VPN nor the app with it. The app talks to it through
 * start, stop and the file of [StrategyChecks]. Our package is outside the VPN, so it works with and without it.
 * The button starts it as a foreground service. A check by itself (CT-I07-3.1) is bound by `:engine` instead:
 * Android does not let everybody start a foreground service from the background, and it ends with the proxy.
 */
class LabService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val journal by lazy { ConnectionJournal(labJournalDirectory()).apply { start() } }
    private var worker: Thread? = null
    private var awake: PowerManager.WakeLock? = null
    @Volatile private var lab: Lab? = null
    private val controlStatsStore by lazy { ControlTargetStatsStore(this) }
    @Volatile private var controlNetworkId: () -> String = { "" }

    /** The rule is asked once more here: if Android starts us anew after the end, it says no. */
    override fun onBind(intent: Intent?): IBinder {
        val last = strategyChecks().read().starts[currentNetworkType(this).name.lowercase()]
        if (worker == null) {
            if (CheckSchedule.isDue(last, System.currentTimeMillis())) begin() else mainHandler.post(::leave)
        }
        return Binder()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            leave()
            return START_NOT_STICKY
        }
        ContourShadeRenderer.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        if (worker == null) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        // With the screen off a sleeping processor would make good answers look late.
        awake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:lab")
            ?.apply { acquire(CheckRun.MAX_RUN_MS + 60_000) }
        worker = Thread({
            try {
                Log.i(TAG, "Strategy check ended: ${check().wire}")
            } catch (failure: Exception) {
                Log.e(TAG, "Strategy check failed", failure)
                // E509: «остановлена» означало бы, что её остановил владелец. Она сорвалась.
                lab?.end(CheckState.BROKEN)
            }
            mainHandler.post(::leave)
        }, "lab").apply { isDaemon = true }.also(Thread::start)
    }

    override fun onDestroy() {
        super.onDestroy()
        leave()
    }

    /** The engines and what the preferences said at the start go away together with the process. */
    private fun leave() {
        stopSelf()
        lab?.end()
        awake?.takeIf { it.isHeld }?.release()
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        // CT-I07-12.1b (INV14.2, B16/P14): flushing the journal may take up to a second on slow flash
        // and must never sit on the main thread. The process ends when the flush is done and we kill
        // it ourselves; if the system reaps us first, at most a second of journal tail is lost - the
        // final status above is already written.
        Thread {
            journal.close()
            Process.killProcess(Process.myPid())
        }.start()
    }

    private fun check(): CheckState {
        val networkName = currentNetworkType(this).name.lowercase()
        val prefs = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val selection = domainSelection()
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // Our own VPN leaves our package out, so for us the active network is a VPN only if it is somebody else's.
        if (connectivity?.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            strategyChecks().begin(CheckStatus(networkName, CheckState.OTHER_VPN, System.currentTimeMillis(), progress = null, trying = null))
            return CheckState.OTHER_VPN
        }
        val settings = LabSettingsStore(File(filesDir, LabSettingsStore.FILE)).load()
        val engine = LabEngine(
            copies = List(EnginePorts.COPIES, ::NativeEngineCopy),
            tcpState = { address, port -> TcpSocketState.parse(ByedpiNativeBridge.nativeTcpSockets(address.address, port)) },
            network = { networkName },
            log = journal::selected,
            answerMs = settings.answerMs,
            patienceMs = settings.patienceMs,
            dialAttempts = settings.dialAttempts,
            startGate = Any(),
        )
        val controlId = { "$networkName/${connectivity?.activeNetwork}" }
        controlNetworkId = controlId
        return engine.use {
            Lab(
                strategies = NextShortlist.ordered(
                    UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load(),
                    nextFacts(selection),
                ),
                services = CheckTargets.of(selection, ConnectionJournal.read(connectionJournalDirectory()), networkName),
                engine = engine,
                checks = strategyChecks(),
                network = networkName,
                networkId = controlId,
                control = { probe() },
                settings = settings,
            ).also { lab = it }.run()
        }
    }

    /**
     * CT-I07-20.1/20.3 (INV11.22/11.26, A1-1): the control probe asks the adaptive endpoint set
     * (all of them on a network's first probes) and counts only EXACT answers — an empty body
     * for generate_204, the marker text for the rest. Any 2xx (a captive portal's page) no
     * longer passes as "the network is alive"; example.com is gone — one foreign site decided
     * too much. One shared deadline bounds the whole probe: a dead network must not cost five
     * seconds per endpoint at every control point.
     */
    private fun probe(): Probe {
        val networkId = controlNetworkId()
        val loaded = controlStatsStore.load()
        val seq = loaded.seq + 1
        val deadline = System.nanoTime() + CONTROL_BUDGET_MS * 1_000_000L
        val results = ControlEndpoints.active(loaded, networkId, seq)
            .associate { it.id to opensExact(it, deadline) }
        controlStatsStore.save(ControlEndpoints.record(loaded, networkId, seq, results))
        return if (results.values.any { it }) Probe.ONLINE else Probe.INCONCLUSIVE
    }

    /**
     * One exact-answer check over ordinary HTTPS, direct (no bypass): the baseline itself.
     * The body is read bounded and to its end — a deadline cut-off or an oversize body is
     * unproven, never an exact empty answer.
     */
    private fun opensExact(target: ControlEndpoints.Target, deadlineNanos: Long): Boolean = try {
        val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
        if (remainingMs <= 0) {
            false
        } else {
            val connection = URL(target.url).openConnection() as HttpsURLConnection
            val timeout = minOf(CONTROL_MS, remainingMs.toInt().coerceAtLeast(1))
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.instanceFollowRedirects = false
            try {
                val code = connection.responseCode
                if (code != 200 && code != 204) {
                    false
                } else {
                    val body = ByteArrayOutputStream()
                    val buffer = ByteArray(512)
                    val input = connection.inputStream
                    var complete = false
                    while (true) {
                        if (System.nanoTime() >= deadlineNanos) break
                        val read = input.read(buffer)
                        if (read < 0) {
                            complete = true
                            break
                        }
                        body.write(buffer, 0, read)
                        if (body.size() > BODY_CAP) break
                    }
                    complete && ControlEndpoints.exact(target, code, body.toByteArray())
                }
            } finally {
                connection.disconnect()
            }
        }
    } catch (_: IOException) {
        false
    }

    private fun notification(): Notification = Notification.Builder(this, ContourShadeRenderer.SHARED_CHANNEL)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle(getString(R.string.lab_notification_title))
        .setContentText(getString(R.string.lab_notification_text))
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, DiagnosticsActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )
        .build()

    companion object {
        private const val TAG = "StrategyLab"
        private const val ACTION_STOP = "io.github.firstagentdev.byezapret.lab.STOP"
        private const val NOTIFICATION_ID = 3109
        private const val CONTROL_MS = 5_000
        /** CT-I07-20.1 (A1-1): one shared deadline for a whole control probe, all endpoints. */
        private const val CONTROL_BUDGET_MS = 10_000
        /** Exact answers are tiny; anything past this is not one of them. */
        private const val BODY_CAP = 4_096

        /** From a visible activity. A second start while a check is running changes nothing. */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, LabService::class.java))
        }

        /** From `:engine`, without a notification. [connection] hears the end as a disconnect and must unbind then. */
        fun bind(context: Context, connection: ServiceConnection): Boolean =
            context.bindService(Intent(context, LabService::class.java), connection, Context.BIND_AUTO_CREATE)

        /** A command, not stopService: that one crashes the process if it overtakes startForeground. */
        fun stop(context: Context) {
            context.startService(Intent(context, LabService::class.java).setAction(ACTION_STOP))
        }
    }
}
