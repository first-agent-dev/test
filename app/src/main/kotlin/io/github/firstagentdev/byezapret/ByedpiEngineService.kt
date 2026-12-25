package io.github.firstagentdev.byezapret

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal fun Context.connectionJournalDirectory() = File(noBackupFilesDir, ConnectionJournal.DIRECTORY)

/** One start per process in :engine, any number of switches; the process is the reset and final stop fallback. */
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
    private val outcomeStore by lazy { LifecycleOutcomeStore(this, LifecycleContour.BYEDPI_ENGINE) }
    @Volatile private var callback: ResultReceiver? = null
    @Volatile private var startIdForStop = 0
    @Volatile private var currentRunId = 0L
    @Volatile private var currentDispatchId: String? = null
    @Volatile private var currentArgsDigest: String? = null
    /** INV7: the in-flight stop command's request id, echoed in every later acknowledgement. */
    @Volatile private var ackStopRequestId: Long? = null
    @Volatile private var terminalCode: Int? = null
    @Volatile private var terminalError: String? = null
    @Volatile private var outcomePersistenceFailure: String? = null
    @Volatile private var relay: EngineRelay? = null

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
            ACTION_SWITCH -> switchEngine(intent)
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
        val queryId = intent.getLongExtra(EXTRA_STATUS_QUERY_ID, -1L)
        val current = state.get()
        val result: Int
        val error: String?
        if (current == EngineLifecycleState.IDLE || current == EngineLifecycleState.TERMINAL) {
            if (current == EngineLifecycleState.TERMINAL && terminalCode != null) {
                result = terminalCode!!
                error = terminalError
            } else {
                val outcome = lifecycleOutcomeAfterOwnerExit(outcomeStore.read())
                val (resolvedCode, resolvedError) = outcome.toEngineStatus()
                result = resolvedCode
                error = resolvedError
                if (outcome is LifecycleOwnerOutcome.Failed) {
                    currentRunId = outcome.runId ?: currentRunId
                    state.compareAndSet(EngineLifecycleState.IDLE, EngineLifecycleState.TERMINAL)
                    terminalCode = RESULT_FAILED
                    terminalError = outcome.message
                } else if (outcome is LifecycleOwnerOutcome.Stopped) {
                    currentRunId = outcome.runId
                }
            }
        } else {
            result = when (current) {
                EngineLifecycleState.STARTING -> RESULT_STARTING
                EngineLifecycleState.READY -> RESULT_READY
                EngineLifecycleState.STOPPING -> RESULT_STOPPING
                else -> RESULT_STOPPED
            }
            error = null
        }
        if (current == EngineLifecycleState.TERMINAL) terminalResultSent.set(true)
        sendResult(receiver, result, error, queryId)
        if (current == EngineLifecycleState.IDLE || current == EngineLifecycleState.TERMINAL) {
            // A status query acknowledges persisted owner state and never schedules a kill.
            stopSelfResult(startId)
        }
    }

    private fun startEngine(intent: Intent, startId: Int) {
        val receiver = intent.resultReceiver()
        val command = try {
            requireNotNull(receiver) { "Некому ответить о запуске ByeDPI" }
            Command(intent)
        } catch (failure: IllegalArgumentException) {
            Log.w(TAG, "start rejected: ${failure.message}")
            sendResult(receiver, RESULT_FAILED, failure.message)
            stopSelf(startId)
            return
        }
        if (!state.compareAndSet(EngineLifecycleState.IDLE, EngineLifecycleState.STARTING)) {
            Log.w(TAG, "start rejected: CAS IDLE->STARTING failed, state=${state.get()}")
            sendResult(receiver, RESULT_FAILED, "Процесс ByeDPI уже запускался")
            return
        }

        val previous = outcomeStore.read()
        if (previous is LifecycleOutcomeRead.Corrupt) {
            state.set(EngineLifecycleState.IDLE)
            Log.w(TAG, "start rejected: outcome store corrupt: ${previous.reason}")
            sendResult(receiver, RESULT_FAILED, "Сохранённое состояние ByeDPI повреждено: ${previous.reason}")
            stopSelf(startId)
            return
        }
        currentRunId = try {
            LifecycleOutcomeCodec.nextRunId((previous as? LifecycleOutcomeRead.Found)?.record)
        } catch (failure: IOException) {
            state.set(EngineLifecycleState.IDLE)
            Log.w(TAG, "start rejected: nextRunId failed: ${failure.message ?: failure.javaClass.simpleName}")
            sendResult(receiver, RESULT_FAILED, failure.message ?: "Не удалось создать номер запуска ByeDPI")
            stopSelf(startId)
            return
        }
        if (!persistOutcome(LifecycleOutcomePhase.STARTING)) {
            state.set(EngineLifecycleState.IDLE)
            Log.w(TAG, "start rejected: persist STARTING failed (runId=$currentRunId, detail=$outcomePersistenceFailure)")
            sendResult(receiver, RESULT_FAILED, "Не удалось сохранить состояние запуска ByeDPI; запуск отменён")
            stopSelf(startId)
            return
        }
        currentDispatchId = command.ticket?.dispatchId
        currentArgsDigest = command.ticket?.argsDigest
        terminalCode = null
        terminalError = null
        outcomePersistenceFailure = null
        callback = receiver
        sendResult(receiver, RESULT_STARTING, null)
        startIdForStop = startId
        mainRendererAlive = intent.getBooleanExtra(EXTRA_MAIN_RENDERER_ALIVE, false)
        Log.i(
            TAG,
            "Starting isolated engine run=$currentRunId with ${command.line.arguments.size} native arguments " +
                "mainRendererAlive=$mainRendererAlive",
        )
        createNotificationChannel()
        startForegroundCompat(initialForegroundNotification())
        ownLine = getString(R.string.engine_notification_starting)
        health.restart(command.strategyId, command.strategyHash)
        registerShadeReceiver()
        broadcastShadeSync(line = ownLine, request = true)

        runner.execute {
            val result = runCatching {
                engineRelay().also { relay = it }.run(command.strategyId, command.line, servicesOf(command.line))
            }
            val (code, error) = synchronized(lifecycleLock) {
                val readinessExpired = readinessTimedOut.get()
                val outcome = engineTerminalOutcome(stopRequested.get(), readinessExpired)
                var terminalMessage = when {
                    outcomePersistenceFailure != null -> outcomePersistenceFailure
                    readinessExpired -> "ByeDPI не подтвердил SOCKS5 readiness до истечения срока"
                    outcome == EngineTerminalOutcome.STOPPED -> null
                    result.isFailure -> result.exceptionOrNull()?.message ?: "Ошибка запуска ByeDPI"
                    else -> "ByeDPI завершился неожиданно до остановки"
                }
                var terminalResult = if (terminalMessage == null && outcome == EngineTerminalOutcome.STOPPED) RESULT_STOPPED else RESULT_FAILED
                val terminalPhase = if (terminalResult == RESULT_STOPPED) LifecycleOutcomePhase.STOPPED else LifecycleOutcomePhase.FAILED
                if (!persistOutcome(terminalPhase, terminalMessage)) {
                    terminalResult = RESULT_FAILED
                    terminalMessage = outcomePersistenceFailure ?: "Не удалось сохранить итог ByeDPI"
                    persistOutcome(LifecycleOutcomePhase.FAILED, terminalMessage)
                }
                terminalCode = terminalResult
                terminalError = terminalMessage
                state.set(EngineLifecycleState.TERMINAL)
                terminalResult to terminalMessage
            }
            sendTerminal(code, error)
            stopForegroundAndExit()
        }

        readiness.execute {
            val ready = awaitSocks5Readiness()
            var timeoutWon = false
            synchronized(lifecycleLock) {
                if (ready && state.compareAndSet(EngineLifecycleState.STARTING, EngineLifecycleState.READY)) {
                    if (persistOutcome(LifecycleOutcomePhase.READY)) {
                        Log.i(TAG, "SOCKS5 readiness greeting accepted")
                        updateNotification(getString(R.string.engine_notification_running))
                        sendResult(callback, RESULT_READY, null)
                    } else {
                        stopRequested.set(true)
                        state.set(EngineLifecycleState.STOPPING)
                        persistOutcome(LifecycleOutcomePhase.STOPPING)
                        timeoutWon = true
                    }
                } else if (!ready && state.compareAndSet(EngineLifecycleState.STARTING, EngineLifecycleState.STOPPING)) {
                    readinessTimedOut.set(true)
                    stopRequested.set(true)
                    persistOutcome(LifecycleOutcomePhase.STOPPING)
                    timeoutWon = true
                }
            }
            if (timeoutWon) {
                Log.w(TAG, "SOCKS5 readiness deadline expired; waiting for native cleanup")
                sendResult(callback, RESULT_STOPPING, outcomePersistenceFailure)
                requestNativeStop()
                scheduleKillFallback()
            }
        }
    }

    /**
     * CT-I07-2.5: another strategy without a restart. REFUSED means the engine goes on as before, so an
     * engine that is not running answers FAILED: there is nothing to go on with.
     */
    private fun switchEngine(intent: Intent) {
        val receiver = intent.resultReceiver() ?: return
        val dispatchId = intent.getStringExtra(EXTRA_DISPATCH_ID)
        val argsDigest = intent.getStringExtra(EXTRA_ARGS_DIGEST)
        val present = relay
        if (present == null || state.get() != EngineLifecycleState.READY) {
            Log.w(TAG, "switch without a running engine, state=${state.get()}")
            sendResult(receiver, RESULT_FAILED, "ByeDPI не работает", dispatchId = dispatchId, argsDigest = argsDigest)
            if (state.compareAndSet(EngineLifecycleState.IDLE, EngineLifecycleState.TERMINAL)) stopForegroundAndExit()
            return
        }
        readiness.execute { // not the main thread: a copy may take up to two seconds to start
            var reason = "ByeDPI не запустился с этой стратегией"
            val switched = try {
                val command = Command(intent)
                present.switchTo(command.strategyId, command.line, servicesOf(command.line)) {
                    synchronized(lifecycleLock) { beginSwitchedRun(command).also { if (!it) reason = "ByeDPI не принял переключение" } }
                }
            } catch (failure: IllegalArgumentException) {
                reason = failure.message ?: reason
                false
            }
            if (switched) {
                Log.i(TAG, "Strategy switched run=$currentRunId")
                callback = receiver
                sendResult(receiver, RESULT_READY, null)
            } else {
                Log.w(TAG, "Switch refused: $reason")
                sendResult(receiver, RESULT_SWITCH_REFUSED, reason, dispatchId = dispatchId, argsDigest = argsDigest)
            }
        }
    }

    /** A switch is a run of its own: votes and records must not mix two strategies under one number. */
    private fun beginSwitchedRun(command: Command): Boolean {
        if (state.get() != EngineLifecycleState.READY) return false // a stop came first
        currentRunId++
        if (!persistOutcome(LifecycleOutcomePhase.READY)) {
            currentRunId--
            outcomePersistenceFailure = null // the present run is not to blame when it ends
            return false
        }
        currentDispatchId = command.ticket?.dispatchId
        currentArgsDigest = command.ticket?.argsDigest
        health.restart(command.strategyId, command.strategyHash) // before the first connection through the new one
        return true
    }

    private fun stopEngine(intent: Intent, startId: Int) {
        Log.i(TAG, "Stop command received in state ${state.get()}")
        val requestReceiver = intent.resultReceiver()
        if (requestReceiver != null) callback = requestReceiver
        ackStopRequestId = intent.getLongExtra(EXTRA_STOP_REQUEST_ID, 0L).takeIf { it > 0L }
        startIdForStop = startId
        when (retryEngineStopTransition(state::get, state::compareAndSet) { stopRequested.set(true) }) {
            EngineStopTransition.REQUESTED -> {
                persistOutcome(LifecycleOutcomePhase.STOPPING)
                updateNotification(getString(R.string.engine_notification_stopping))
                // Every explicit caller gets an immediate acknowledgement; the one-shot
                // terminal callback remains a separate cleanup completion event.
                sendResult(requestReceiver, RESULT_STOPPING, outcomePersistenceFailure)
                requestNativeStop()
                scheduleKillFallback()
            }
            EngineStopTransition.ALREADY_STOPPING -> {
                sendResult(requestReceiver, RESULT_STOPPING, null)
                scheduleKillFallback()
            }
            EngineStopTransition.IDLE -> {
                val outcome = lifecycleOutcomeAfterOwnerExit(outcomeStore.read())
                val (code, error) = outcome.toEngineStatus()
                currentRunId = when (outcome) {
                    LifecycleOwnerOutcome.NoPriorRun -> 0L
                    is LifecycleOwnerOutcome.Stopped -> outcome.runId
                    is LifecycleOwnerOutcome.Failed -> outcome.runId ?: 0L
                }
                terminalCode = code
                terminalError = error
                state.set(EngineLifecycleState.TERMINAL)
                if (outcome is LifecycleOwnerOutcome.Failed && outcome.runId != null) {
                    persistOutcome(LifecycleOutcomePhase.FAILED, error)
                }
                sendResult(requestReceiver, code, error)
                // A Stop-only command may create this isolated service process. It receives
                // its own response, but never starts or duplicates the native stop operation.
                stopForegroundAndExit()
            }
            EngineStopTransition.TERMINAL -> {
                val (code, error) = terminalCode?.let { it to terminalError }
                    ?: lifecycleOutcomeAfterOwnerExit(outcomeStore.read()).toEngineStatus()
                terminalResultSent.set(true)
                sendResult(requestReceiver, code, error)
            }
        }
    }

    private fun awaitSocks5Readiness(): Boolean {
        val deadline = System.nanoTime() + READY_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline && state.get() == EngineLifecycleState.STARTING) {
            if (relay?.isServing != true) { // another app may be answering on this port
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

    /** What a start and a switch carry, checked: the line fits, and the ticket on disk is the one that was sent. */
    private inner class Command(intent: Intent) {
        val line: EngineLine
        val ticket: DispatchTicket?
        private val identity get() = ticket?.config as? ConfigIdentity.LegacyV1
        val strategyId: String get() = identity?.strategyId ?: "unknown"
        val strategyHash: String get() = identity?.strategyHash ?: "unknown"

        init {
            val arguments = intent.getStringArrayExtra(EXTRA_ARGUMENTS)?.toList().orEmpty()
            line = EngineDefaults.lineOf(arguments)
            require(arguments.isNotEmpty() && arguments.none { it.isEmpty() || '\u0000' in it } && line.fits) {
                "Некорректные аргументы запуска ByeDPI"
            }
            val dispatchId = intent.getStringExtra(EXTRA_DISPATCH_ID)
            val argsDigest = intent.getStringExtra(EXTRA_ARGS_DIGEST)
            require((dispatchId == null) == (argsDigest == null)) { "Неполная атрибуция запуска ByeDPI" }
            ticket = dispatchId?.let { FileDispatchTicketStore(noBackupFilesDir).read() }
            require(
                dispatchId == null || ticket != null && ticket.commitState == DispatchCommitState.PREPARED &&
                    ticket.dispatchId == dispatchId && ticket.argsDigest == argsDigest && argsDigestOf(arguments) == argsDigest,
            ) { "Не удалось подтвердить билет запуска ByeDPI" }
        }
    }

    private fun servicesOf(line: EngineLine) =
        ServiceHosts.of(line.hosts, DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json"))))

    private fun engineRelay(): EngineRelay {
        var network = ""
        var networkReadAt = 0L
        return EngineRelay(
            journalDirectory = connectionJournalDirectory(),
            network = {
                // Asked for every connection; the answer costs several calls to the system.
                val now = SystemClock.elapsedRealtime()
                if (network.isEmpty() || now - networkReadAt > NETWORK_MAX_AGE_MS) {
                    network = currentNetworkType(this).name.lowercase()
                    networkReadAt = now
                }
                network
            },
            onLinkFailure = { Log.e(TAG, "Relay lost one connection", it) },
            onSelectedTraffic = schedule::traffic,
            health = health,
            dialAttempts = LabSettingsStore(File(filesDir, LabSettingsStore.FILE)).load().dialAttempts,
        )
    }

    // ---- whether the services work (CT-I07-3.6), main thread ----

    private val health = ServiceHealth { mainHandler.post(::publishHealth) }

    /** While a service works badly the shade says so. Only here, and never a switch: that is the user's (INV13). */
    @Volatile private var trouble: LiveResult? = null
    private val publishAgain = Runnable(::publishHealth)

    private fun publishHealth() {
        mainHandler.removeCallbacks(publishAgain)
        val current = health.read(currentNetworkType(this).name.lowercase())
        val store = liveTraffic()
        val said = trouble != null || store.read().troubles.isNotEmpty()
        store.write(current)
        trouble = current.firstOrNull { !it.works }
        if (trouble == null && !said) return
        if (state.get() == EngineLifecycleState.READY) showNotification()
        // The network may change and the failures grow old without a single connection to tell us.
        if (trouble != null) mainHandler.postDelayed(publishAgain, PUBLISH_AGAIN_MS)
    }

    // ---- the check of strategies in the background (CT-I07-3.1), main thread ----

    private val schedule by lazy {
        CheckSchedule(
            later = { delay, action -> mainHandler.postDelayed(action, delay) },
            network = { currentNetworkType(this).name.lowercase() },
            starts = { strategyChecks().read().starts },
            ready = { state.get() == EngineLifecycleState.READY && getSystemService(PowerManager::class.java)?.isInteractive == true },
            start = ::startCheck,
        )
    }
    // CT-I07-16.3 (INV11.24, CZ-01): bind/unbind pairing — a failed bind registers nothing and
    // must never reach unbindService (an unregistered unbind crashes this process).
    private val labBinding = LabCheckBinding()
    private val check = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) = Unit

        /** The check is over: it leaves together with its process. While we are bound, Android would start it anew. */
        override fun onServiceDisconnected(name: ComponentName?) = leaveCheck()
    }

    private fun startCheck() {
        if (!labBinding.claim()) return
        Log.i(TAG, "Selected traffic: starting a strategy check")
        labBinding.bound(LabService.bind(this, check))
    }

    private fun leaveCheck() {
        if (labBinding.end()) unbindService(check)
    }

    private fun requestNativeStop() {
        relay?.stop()
    }

    private fun scheduleKillFallback() {
        mainHandler.postDelayed({
            if (state.get() != EngineLifecycleState.TERMINAL) {
                Log.w(TAG, "Engine stop deadline expired; killing isolated process")
                Process.killProcess(Process.myPid())
            }
        }, STOP_TIMEOUT_MS)
    }

    private fun persistOutcome(phase: LifecycleOutcomePhase, error: String? = null): Boolean {
        if (currentRunId <= 0L) return false
        return try {
            outcomeStore.write(
                LifecycleOutcomeRecord(
                    runId = currentRunId,
                    phase = phase,
                    failureMessage = if (phase == LifecycleOutcomePhase.FAILED) error?.take(400) ?: "Ошибка ByeDPI" else null,
                ),
            )
            true
        } catch (failure: Exception) {
            val detail = "Не удалось сохранить состояние ByeDPI ($phase): ${failure.message ?: failure.javaClass.simpleName}"
            outcomePersistenceFailure = detail.take(400)
            Log.e(TAG, "Could not persist ByeDPI lifecycle phase=$phase run=$currentRunId", failure)
            false
        }
    }

    private fun sendTerminal(code: Int, error: String?) {
        if (terminalResultSent.compareAndSet(false, true)) sendResult(callback, code, error)
    }

    private fun sendResult(
        receiver: ResultReceiver?,
        code: Int,
        error: String?,
        queryId: Long? = null,
        runId: Long = currentRunId,
        dispatchId: String? = currentDispatchId,
        argsDigest: String? = currentArgsDigest,
    ) {
        if (receiver == null) return
        val data = Bundle().apply {
            if (error != null) putString(EXTRA_ERROR, error)
            if (queryId != null && queryId >= 0L) putLong(EXTRA_STATUS_QUERY_ID, queryId)
            putLong(EXTRA_RUN_ID, runId)
            dispatchId?.let { putString(EXTRA_DISPATCH_ID, it) }
            argsDigest?.let { putString(EXTRA_ARGS_DIGEST, it) }
            // INV7: every stop acknowledgement is correlated by the caller's request id,
            // so a fresh/isolated service process (no run echo) still gives the Stop
            // caller a fresh, matchable acknowledgement (R4-06).
            ackStopRequestId?.let { if (it > 0L) putLong(EXTRA_STOP_REQUEST_ID, it) }
        }
        runCatching { receiver.send(code, data) }
            .onFailure { Log.w(TAG, "Engine state callback failed", it) }
    }

    @Volatile private var ownLine: String? = null
    @Volatile private var mainRendererAlive = false
    private var shadeReceiver: BroadcastReceiver? = null

    private fun broadcastShadeSync(line: String?, gone: Boolean = false, request: Boolean = false) {
        val intent = Intent(ContourShadeSync.ACTION).setPackage(packageName)
            .putExtra(ContourShadeSync.EXTRA_CONTOUR, ContourShadeSync.ENGINE_NAME)
            .putExtra(ContourShadeSync.EXTRA_GONE, gone)
            .putExtra(ContourShadeSync.EXTRA_REQUEST, request)
        if (line != null) intent.putExtra(ContourShadeSync.EXTRA_LINE, line)
        sendBroadcast(intent, ContourShadeSync.permissionFor(packageName))
    }

    private fun Intent.sharedNotification(): Notification? = runCatching {
        // R4-01 defense-in-depth: a malformed spoofed parcel must never crash :engine.
        if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(ContourShadeSync.EXTRA_NOTIFICATION, Notification::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(ContourShadeSync.EXTRA_NOTIFICATION) as? Notification
        }
    }.getOrNull()

    // Pre-33 has no export-flag semantics; the sync intent is package-targeted (setPackage),
    // every send/register site additionally requires the SHADE_SYNC signature permission
    // (R4-01), and on 33+ we pass RECEIVER_NOT_EXPORTED — lint cannot see through the
    // version branch.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerShadeReceiver() {
        if (shadeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                val rendererChanged = intent.hasExtra(ContourShadeSync.EXTRA_RENDERER)
                val wasMainRendererAlive = mainRendererAlive
                if (rendererChanged) {
                    mainRendererAlive = intent.getBooleanExtra(ContourShadeSync.EXTRA_RENDERER, false)
                    if (wasMainRendererAlive && !mainRendererAlive) {
                        // The last main renderer left: take the shared notification back.
                        ownLine?.let { line ->
                            if (Build.VERSION.SDK_INT < 33 ||
                                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                                    .notify(ContourShadeRenderer.SHARED_NOTIFICATION_ID, notification(line))
                            }
                        }
                    }
                }
                val sharedNotification = intent.sharedNotification()
                if (mainRendererAlive && sharedNotification != null && state.get() != EngineLifecycleState.TERMINAL) {
                    // On Android, the most recent startForeground caller owns updates for
                    // a shared id. Mirror the main renderer's full Notification into this
                    // isolated FGS so later action/feedback changes cannot stick on an old copy.
                    startForegroundCompat(sharedNotification)
                    Log.i(TAG, "Applied the main renderer's notification run=$currentRunId")
                }
                if (rendererChanged && !wasMainRendererAlive && mainRendererAlive) {
                    // A fresh :engine process may have posted its fallback notification
                    // before the main renderer's first reply. Re-request a merged render
                    // after learning who owns the shared shade, closing that handoff race.
                    // (The notification payload above, when present, is applied first.)
                    broadcastShadeSync(line = ownLine, request = true)
                }
                if (intent.getBooleanExtra(ContourShadeSync.EXTRA_REQUEST, false)) {
                    ownLine?.let { line -> broadcastShadeSync(line = line) }
                }
            }
        }
        shadeReceiver = receiver
        val filter = IntentFilter(ContourShadeSync.ACTION)
        val permission = ContourShadeSync.permissionFor(packageName)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, permission, null, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter, permission, null)
        }
    }

    private fun unregisterShadeReceiver() {
        shadeReceiver?.let { runCatching { unregisterReceiver(it) } }
        shadeReceiver = null
    }

    private fun stopForegroundAndExit() {
        mainHandler.post {
            broadcastShadeSync(line = null, gone = true)
            val op = ContourShadePolicy.stopOp(Contour.ENGINE, ContourSections(), mainRendererAlive)
            if (op == ShadeRenderOp.REMOVE) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                stopForeground(STOP_FOREGROUND_DETACH)
            }
            stopSelf(startIdForStop)
            mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, PROCESS_EXIT_GRACE_MS)
        }
    }

    private fun createNotificationChannel() {
        ContourShadeRenderer.ensureChannel(this)
    }

    private fun initialForegroundNotification(): Notification {
        if (mainRendererAlive) {
            // All contours deliberately share one notification id. Reusing the
            // main process's already-rendered notification avoids replacing its
            // run-bound actions with this process's engine-only startup fallback.
            val shared = runCatching {
                getSystemService(NotificationManager::class.java).activeNotifications
                    .firstOrNull { it.id == ContourShadeRenderer.SHARED_NOTIFICATION_ID }
                    ?.notification
            }.onFailure { failure ->
                Log.w(TAG, "Could not inspect the current shared notification", failure)
            }.getOrNull()
            if (shared != null) {
                Log.i(TAG, "Seeding engine foreground with the active main-renderer notification")
                return shared
            }
            Log.w(TAG, "Main renderer is active but has not posted the shared notification yet")
        }
        return notification(getString(R.string.engine_notification_starting))
    }

    private fun notification(text: String): Notification =
        ContourShadeRenderer.build(
            this,
            ShadeContent(lines = listOf(text), proposal = trouble?.let { "${troubleText(it)} ${getString(R.string.proposal_open_app)}" }),
            ongoing = true,
        )

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(ContourShadeRenderer.SHARED_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(ContourShadeRenderer.SHARED_NOTIFICATION_ID, notification)
        }
    }

    @Synchronized
    private fun updateNotification(text: String) {
        ownLine = text
        showNotification()
    }

    /** Two threads come here. The lock keeps an older line from going out after a newer one. */
    @Synchronized
    private fun showNotification() {
        val text = ownLine ?: return
        broadcastShadeSync(line = text)
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val renderOp = ContourShadePolicy.renderOp(Contour.ENGINE, mainRendererAlive)
        Log.i(
            TAG,
            "Shared notification update run=$currentRunId granted=$notificationsGranted " +
                "mainRendererAlive=$mainRendererAlive renderOp=$renderOp",
        )
        if (!notificationsGranted) return
        if (renderOp == ShadeRenderOp.RENDER) {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
                ContourShadeRenderer.SHARED_NOTIFICATION_ID,
                notification(text),
            )
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep the foreground :engine service alive when the user swipes the app
        // from Recents (INV7 / ARCH-3); explicit Stop or system destroy owns teardown.
        Log.i(TAG, "Task removed; keeping foreground ByeDPI engine alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        unregisterShadeReceiver()
        leaveCheck()
        mainHandler.removeCallbacks(publishAgain)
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
        private const val READY_TIMEOUT_MS = 8_000L
        private const val STOP_TIMEOUT_MS = 2_000L
        private const val PROCESS_EXIT_GRACE_MS = 250L
        private const val NETWORK_MAX_AGE_MS = 1_000L
        private const val PUBLISH_AGAIN_MS = 30_000L

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_BYEDPI"
        const val ACTION_SWITCH = "io.github.firstagentdev.byezapret.action.SWITCH_BYEDPI"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_BYEDPI"
        const val ACTION_STATUS = "io.github.firstagentdev.byezapret.action.STATUS_BYEDPI"
        const val EXTRA_STATUS_QUERY_ID = "byedpi.status_query_id"
        const val EXTRA_RUN_ID = "byedpi.run_id"
        const val EXTRA_ARGUMENTS = "byedpi.arguments"
        const val EXTRA_CALLBACK = "byedpi.callback"
        const val EXTRA_MAIN_RENDERER_ALIVE = "byedpi.main_renderer_alive"
        const val EXTRA_ERROR = "byedpi.error"
        const val EXTRA_DISPATCH_ID = "byedpi.dispatch_id"
        const val EXTRA_ARGS_DIGEST = "byedpi.args_digest"
        const val EXTRA_STOP_REQUEST_ID = "byedpi.stop_request_id"
        const val RESULT_READY = EngineResults.ENGINE_READY
        const val RESULT_FAILED = EngineResults.ENGINE_FAILED
        const val RESULT_STOPPED = EngineResults.ENGINE_STOPPED
        const val RESULT_STARTING = EngineResults.ENGINE_STARTING
        const val RESULT_STOPPING = EngineResults.ENGINE_STOPPING
        const val RESULT_SWITCH_REFUSED = EngineResults.ENGINE_SWITCH_REFUSED
    }
}
