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
                lab?.end()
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
        journal.close()
        awake?.takeIf { it.isHeld }?.release()
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        Process.killProcess(Process.myPid())
    }

    private fun check(): CheckState {
        val network = currentNetworkType(this)
        val networkName = network.name.lowercase()
        val prefs = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val domains = DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json")))
        val selection = (domains.load() as? DomainSetRead.Valid)?.selection ?: DomainSetStore.selectionOf(DomainSetDefaults.groups())
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // Our own VPN leaves our package out, so for us the active network is a VPN only if it is somebody else's.
        if (connectivity?.getNetworkCapabilities(connectivity.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            strategyChecks().begin(CheckStatus(networkName, CheckState.OTHER_VPN, System.currentTimeMillis(), progress = null, trying = null))
            return CheckState.OTHER_VPN
        }
        val engine = LabEngine(
            copies = List(EnginePorts.COPIES, ::NativeEngineCopy),
            tcpState = { address, port -> TcpSocketState.parse(ByedpiNativeBridge.nativeTcpSockets(address.address, port)) },
            network = { networkName },
            log = journal::selected,
        )
        return engine.use {
            Lab(
                strategies = NextShortlist.ordered(
                    entries = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load(),
                    votes = DpiFeedbackStore(SharedPrefsFeedbackPersistence(prefs)).records(),
                    network = network,
                    nowMs = System.currentTimeMillis(),
                    checks = strategyChecks().read().checks.filter { check -> selection.groups.any { it.enabled && it.id == check.service } },
                ),
                services = CheckTargets.of(selection, ConnectionJournal.read(connectionJournalDirectory()), networkName),
                engine = engine,
                checks = strategyChecks(),
                network = networkName,
                networkId = { "$networkName/${connectivity?.activeNetwork}" },
                control = { CONTROLS.any(::opens) },
            ).also { lab = it }.run()
        }
    }

    /** A site nobody blocks, over ordinary HTTPS and without bypass: is there internet at all? */
    private fun opens(address: String): Boolean = try {
        val connection = URL(address).openConnection() as HttpsURLConnection
        connection.connectTimeout = CONTROL_MS
        connection.readTimeout = CONTROL_MS
        connection.instanceFollowRedirects = false
        try {
            connection.responseCode in 200..299
        } finally {
            connection.disconnect()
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
        private val CONTROLS = listOf("https://example.com/", "https://www.gstatic.com/generate_204")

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
