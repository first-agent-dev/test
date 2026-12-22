package io.github.firstagentdev.byezapret

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.widget.RemoteViews
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.ResultReceiver
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Owns the Android TUN fd and the single native HEV runner for VPN mode. */
class VpnModeService : VpnService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val readinessExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hev-vpn-readiness").apply { isDaemon = true }
    }
    private val upstreamMonitorExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "hev-vpn-upstream-monitor").apply { isDaemon = true }
    }
    private val upstreamHealthTracker = VpnUpstreamHealthTracker()
    private var upstreamMonitorTask: ScheduledFuture<*>? = null
    private var pendingFailureReason: String? = null
    private val stopRequested = AtomicBoolean(false)
    private var tunDescriptor: ParcelFileDescriptor? = null
    private var nativeThread: Thread? = null
    private var receiver: ResultReceiver? = null
    private var finishStarted = false
    private var startupInProgress = false
    private var startupGeneration = 0
    private val tunnelServiceInstanceId = java.util.UUID.randomUUID().toString()
    private val tunnelSupervisor = HevTunnelSupervisor()
    private val telemetrySampler = HevTelemetrySampler()
    private val rxZeroDetector = RxZeroWindowDetector()
    private data class RxZeroWindowContext(val runId: Long, val segmentId: Long, val txId: String)
    private data class TelemetryProbeSample(val delta: HevTelemetryDelta?, val elapsedMs: Long)
    private var rxZeroWindowContext: RxZeroWindowContext? = null
    private var telemetrySampleSegmentId: Long? = null
    private var tunnelSequence = 0L
    @Volatile private var tunnelEpoch: TunnelEpoch? = null
    private var stopWaitInProgress = false
    private var lifecyclePhase = VpnLifecyclePhase.STOPPED
    private var terminalFailure: String? = null
    private var outcomePersistenceFailure: String? = null
    private val outcomeStore by lazy { LifecycleOutcomeStore(this, LifecycleContour.HEV_VPN) }
    private var currentRunId = 0L
    @Volatile private var nativeReady = false
    private var notificationVisible = false
    // Task 2026-12-21: the coalescer quiet-window sleep is REMOVED («уведомление ещё
    // спит»): the shade is a projection of engine state and re-renders exactly when its
    // input changes — the apply+hello sync step included — so posts are immediate and
    // tap claims never drive renders at all (they go to the diagnostics journal).
    /** Last rendered projection input; the shade re-renders only when this changes. */
    // F2 (adversarial review 2026-12-21): atomic latest-wins gate — the plain
    // compare-then-act on a @Volatile fingerprint raced across the two emitter threads.
    private val shadeRenderGate = ShadeRenderGate<Triple<String, ShadeRenderModel, ContourSections>>()
    // CT-I05-3.2 guard window: edges are state-derived from the orchestrator's sticky
    // DTO (never from the switch task's own callbacks); SWITCH_GAP_TIMEOUT_MS bounds
    // the window even if a terminal edge never arrives (cancel/timeout/process death
    // all end here or in closeExpectedGap).
    @Volatile private var gapWindowOpId: String? = null
    private var gapWindowSeq = 0
    private val gapTimeoutTask = Runnable {
        val opId = gapWindowOpId ?: return@Runnable
        gapWindowOpId = null
        upstreamHealthTracker.closeExpectedGap(opId)
        tunnelSupervisor.onGapClosed()
        DpiTelemetry.onSwitchGap(open = false)
        telemetrySampler.reset()
        closeRxZeroWindowForGap()
    }

    private val stateListener: (DpiUiState) -> Unit = { state ->
        renderNotificationFromState(state)
        observeSwitchGapWindow(state.expectedGapOpen)
    }

    override fun onCreate() {
        super.onCreate()
        when (val saved = outcomeStore.read()) {
            LifecycleOutcomeRead.Missing -> Unit
            is LifecycleOutcomeRead.Corrupt -> {
                lifecyclePhase = VpnLifecyclePhase.TERMINAL
                terminalFailure = "Не удалось прочитать сохранённое состояние VPN: ${saved.reason}"
                finishStarted = true
            }
            is LifecycleOutcomeRead.Found -> {
                currentRunId = saved.record.runId
                when (saved.record.phase) {
                    LifecycleOutcomePhase.STOPPED -> lifecyclePhase = VpnLifecyclePhase.STOPPED
                    LifecycleOutcomePhase.FAILED -> {
                        lifecyclePhase = VpnLifecyclePhase.TERMINAL
                        terminalFailure = saved.record.failureMessage
                        finishStarted = true
                    }
                    LifecycleOutcomePhase.STARTING, LifecycleOutcomePhase.READY, LifecycleOutcomePhase.STOPPING -> {
                        lifecyclePhase = VpnLifecyclePhase.TERMINAL
                        terminalFailure = "VPN service process ended unexpectedly in ${saved.record.phase}; start the tunnel again"
                        finishStarted = true
                        persistOutcome(LifecycleOutcomePhase.FAILED, terminalFailure)
                    }
                }
            }
        }
        // STEP-I05-2.2: the service observes the orchestrator's sticky state and
        // re-renders its notification from the DTO (notification render from SSOT).
        AppContainer.orchestrator?.attachListener(stateListener)
        registerShadeReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val commandReceiver = intent.resultReceiverOrNull()
        when (intent?.action) {
            ACTION_START -> {
                // Only lifecycle commands own the long-lived callback slot.
                receiver = commandReceiver
                startTunnel(intent?.getBooleanExtra(EXTRA_REPLACE_EXISTING, false) == true)
            }
            ACTION_STOP -> {
                receiver = commandReceiver
                stopTunnel(RESULT_STOPPED, null, startId)
            }
            ACTION_STATUS -> reportStatus(
                queryId = intent?.getLongExtra(EXTRA_STATUS_QUERY_ID, -1L) ?: -1L,
                startId = startId,
                resultReceiver = commandReceiver,
            )
            ShadeActionRouter.ACTION_NEXT_STRATEGY,
            ShadeActionRouter.ACTION_FEEDBACK_VOTE -> relayShadeAction(intent)
            else -> {
                receiver = commandReceiver
                finishFailure("Некорректная команда VPN")
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun Intent?.resultReceiverOrNull(): ResultReceiver? = if (Build.VERSION.SDK_INT >= 33) {
        this?.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
    } else {
        @Suppress("DEPRECATION") // typed overload requires API 33; minSdk 29 keeps the platform fallback
        this?.getParcelableExtra(EXTRA_RECEIVER)
    }

    private fun reportStatus(queryId: Long, startId: Int, resultReceiver: ResultReceiver?) {
        val result = when (lifecyclePhase) {
            VpnLifecyclePhase.STOPPING -> RESULT_STOPPING
            VpnLifecyclePhase.READY -> RESULT_READY
            VpnLifecyclePhase.STARTING -> RESULT_STARTING
            VpnLifecyclePhase.STOPPED -> RESULT_STOPPED
            VpnLifecyclePhase.TERMINAL -> if (terminalFailure == null) RESULT_STOPPED else RESULT_FAILED
        }
        // A query is an isolated read-only snapshot: it neither changes the active
        // lifecycle receiver nor feeds a duplicate phase edge back into the orchestrator.
        sendResultTo(
            target = resultReceiver,
            code = result,
            message = terminalFailure.takeIf { result == RESULT_FAILED },
            queryId = queryId,
            publishLifecyclePhase = false,
        )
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
            // A request rejected before Android VPN consent is not an accepted run and
            // must not erase the last completed outcome from durable status.
            sendResult(RESULT_FAILED, "Сначала подтвердите системный запрос VPN")
            stopSelf()
            return
        }
        val previous = outcomeStore.read()
        if (previous is LifecycleOutcomeRead.Corrupt) {
            sendResult(RESULT_FAILED, "Сохранённое состояние VPN повреждено: ${previous.reason}")
            stopSelf()
            return
        }
        currentRunId = try {
            LifecycleOutcomeCodec.nextRunId((previous as? LifecycleOutcomeRead.Found)?.record)
        } catch (failure: IOException) {
            sendResult(RESULT_FAILED, failure.message ?: "Не удалось создать номер запуска VPN")
            stopSelf()
            return
        }
        outcomePersistenceFailure = null
        if (!persistOutcome(LifecycleOutcomePhase.STARTING)) {
            sendResult(RESULT_FAILED, "Не удалось сохранить состояние запуска VPN; запуск отменён")
            stopSelf()
            return
        }

        stopRequested.set(false)
        finishStarted = false
        pendingFailureReason = null
        stopWaitInProgress = false
        lifecyclePhase = VpnLifecyclePhase.STARTING
        terminalFailure = null
        nativeReady = false
        startupInProgress = true
        tunnelSupervisor.invalidate()
        tunnelEpoch = null
        telemetrySampler.reset()
        resetRxZeroWindow()
        val generation = ++startupGeneration
        Log.i(TAG, "Starting VPN run=$currentRunId generation=$generation")
        try {
            updateNotification(
                getString(R.string.vpn_notification_starting),
                request = true,
                immediate = true,
            )
            notificationVisible = true
            Log.i(TAG, "VPN starting shade posted run=$currentRunId generation=$generation")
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
        if (!isCurrentVpnCallbackGeneration(startupGeneration, generation) || !startupInProgress || stopRequested.get() || finishStarted) return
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
            Log.i(TAG, "VPN TUN established run=$currentRunId generation=$generation")
            Log.i(TAG, "Starting native HEV runner run=$currentRunId generation=$generation")
            nativeThread = Thread({
                val result = try {
                    HevNativeBridge.nativeRun(
                        HevVpnConfig.yaml(),
                        descriptor.fd,
                        HevNativeBridge.InitializationCallback { initResult ->
                            mainHandler.post { onNativeInitialized(initResult, generation) }
                        },
                    )
                } catch (failure: Throwable) {
                    Log.e(TAG, "Pinned HEV runner terminated", failure)
                    HevNativeBridge.INITIALIZATION_FAILED
                }
                mainHandler.post { onNativeReturned(result, generation) }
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
        // allNetworks is deprecated (API 31, racy snapshot advisory); the synchronous
        // any-network VPN probe cannot use the callback API without changing semantics.
        @Suppress("DEPRECATION")
        val allNetworks = connectivity.allNetworks
        return allNetworks.any { network ->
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
        // app-owned TgRelayService runs under this package's UID, which is
        // already excluded above via addDisallowedApplication(packageName), so
        // no separate relay UID is guessed or synthesized here.
        for (tgPackage in listOf(TELEGRAM_PACKAGE, TELEGRAM_WEB_PACKAGE)) {
            try {
                builder.addDisallowedApplication(tgPackage)
            } catch (_: PackageManager.NameNotFoundException) {
                // Package not installed on this device; nothing to exclude.
            }
        }
        return builder.establish()
    }

    private fun onNativeInitialized(result: Int, generation: Int) {
        if (!isCurrentVpnCallbackGeneration(startupGeneration, generation)) {
            Log.w(TAG, "Ignoring stale HEV initialization callback run=$currentRunId generation=$generation currentGeneration=$startupGeneration result=$result")
            return
        }
        Log.i(
            TAG,
            "HEV initialization callback run=$currentRunId generation=$generation result=$result " +
                "lifecycle=$lifecyclePhase stopRequested=${stopRequested.get()}",
        )
        if (result == HevNativeBridge.INITIALIZED) {
            nativeReady = true
            isActive = true
            if (stopRequested.get() || lifecyclePhase == VpnLifecyclePhase.STOPPING || finishStarted) {
                lifecyclePhase = VpnLifecyclePhase.STOPPING
                persistOutcome(LifecycleOutcomePhase.STOPPING)
                HevNativeBridge.nativeStop()
                return
            }
            lifecyclePhase = VpnLifecyclePhase.READY
            if (!persistOutcome(LifecycleOutcomePhase.READY)) {
                lifecyclePhase = VpnLifecyclePhase.STOPPING
                stopRequested.set(true)
                persistOutcome(LifecycleOutcomePhase.STOPPING)
                sendResult(RESULT_STOPPING, outcomePersistenceFailure)
                HevNativeBridge.nativeStop()
                return
            }
            tunnelEpoch = tunnelSupervisor.onNativeReady(
                serviceInstanceId = tunnelServiceInstanceId,
                tunnelGeneration = ++tunnelSequence,
            )
            DpiTelemetry.onTunnelReady(requireNotNull(tunnelEpoch))
            telemetrySampler.reset()
            telemetrySampler.sample(HevNativeBridge.nativeStats(), android.os.SystemClock.elapsedRealtime())
            resetRxZeroWindow()
            recordRxZeroEdge(
                rxZeroDetector.onBaseline(android.os.SystemClock.elapsedRealtime()),
                runId = null,
                segmentId = null,
            )
            sendResult(RESULT_READY)
            updateNotification(getString(R.string.vpn_running))
            startUpstreamMonitor(generation)
        } else {
            // nativeRun() owns cleanup and returns only after it has released its
            // workers; report failure from onNativeReturned(), not mid-cleanup.
            Log.e(TAG, "HEV initialization failed with status $result")
        }
    }

    private fun onNativeReturned(result: Int, generation: Int) {
        Log.i(
            TAG,
            "Native HEV runner returned run=$currentRunId generation=$generation result=$result " +
                "currentGeneration=$startupGeneration stopRequested=${stopRequested.get()} lifecycle=$lifecyclePhase",
        )
        if (!isCurrentVpnCallbackGeneration(startupGeneration, generation)) return
        if (outcomePersistenceFailure != null) {
            finishFailure(outcomePersistenceFailure!!)
            return
        }
        if (pendingFailureReason != null) {
            val reason = pendingFailureReason!!
            pendingFailureReason = null
            finishFailure(reason)
            return
        }
        when (vpnNativeOutcome(stopRequested.get(), result)) {
            VpnNativeOutcome.STOPPED -> finishStopped()
            VpnNativeOutcome.FAILED -> {
                val detail = when {
                    result == HevNativeBridge.INITIALIZATION_FAILED -> "HEV не смог инициализировать TUN-интерфейс"
                    stopRequested.get() -> "HEV завершил очистку с ошибкой (код $result)"
                    else -> "Нативный HEV-движок неожиданно завершился (код $result)"
                }
                finishFailure(detail)
            }
        }
    }

    private fun stopTunnel(resultCode: Int, message: String?, startId: Int = 0) {
        tunnelSupervisor.invalidate()
        resetRxZeroWindow()
        DpiTelemetry.onTunnelLost()
        tunnelEpoch = null
        telemetrySampler.reset()
        stopUpstreamMonitor()
        val decision = vpnStopDecision(lifecyclePhase)
        when (decision) {
            VpnStopDecision.REQUEST_NATIVE_STOP -> {
                lifecyclePhase = VpnLifecyclePhase.STOPPING
                stopRequested.set(true)
                persistOutcome(LifecycleOutcomePhase.STOPPING)
                if (nativeReady) HevNativeBridge.nativeStop()
            }
            VpnStopDecision.WAIT_FOR_TERMINAL -> Unit
            VpnStopDecision.ALREADY_TERMINAL -> {
                val acknowledgement = vpnStopAcknowledgement(lifecyclePhase, terminalFailure != null)
                val terminalCode = if (acknowledgement == VpnStopAcknowledgement.FAILED) RESULT_FAILED else RESULT_STOPPED
                sendResult(terminalCode, message ?: terminalFailure.takeIf { terminalCode == RESULT_FAILED })
                if (startId > 0) stopSelf(startId) else stopSelf()
                return
            }
        }
        if (message != null) sendResult(RESULT_FAILED, message)
        else sendResult(RESULT_STOPPING, outcomePersistenceFailure)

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
                    updateNotification(getString(R.string.vpn_notification_stopping))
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

    /** Opens/closes the expected-gap window on orchestrator state edges (CT-I05-3.2). */
    private fun observeSwitchGapWindow(open: Boolean) {
        val current = gapWindowOpId
        when {
            open && current == null -> {
                val opId = "switch-${++gapWindowSeq}"
                gapWindowOpId = opId
                upstreamHealthTracker.beginExpectedGap(opId)
                tunnelSupervisor.onGapOpened()
                closeRxZeroWindowForGap()
                DpiTelemetry.onSwitchGap(open = true)
                telemetrySampler.reset()
                mainHandler.postDelayed(gapTimeoutTask, SWITCH_GAP_TIMEOUT_MS)
            }
            !open && current != null -> {
                mainHandler.removeCallbacks(gapTimeoutTask)
                upstreamHealthTracker.closeExpectedGap(current)
                tunnelSupervisor.onGapClosed()
                DpiTelemetry.onSwitchGap(open = false)
                telemetrySampler.reset()
                closeRxZeroWindowForGap()
                gapWindowOpId = null
            }
        }
    }

    private fun closeRxZeroWindowForGap(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        recordRxZeroEdge(rxZeroDetector.onGap(nowMs), runId = null, segmentId = null)
    }

    private fun resetRxZeroWindow(nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        recordRxZeroEdge(rxZeroDetector.reset(nowMs), runId = null, segmentId = null)
    }

    /** All detector transitions and journal edges run on the service looper in sample order. */
    private fun recordRxZeroEdge(event: RxZeroWindowEvent?, runId: Long?, segmentId: Long?) {
        if (event == null) return
        val window = when (event.phase) {
            RxZeroPhase.STARTED -> {
                val edgeRunId = runId ?: return
                val edgeSegmentId = segmentId ?: return
                RxZeroWindowContext(
                    runId = edgeRunId,
                    segmentId = edgeSegmentId,
                    txId = rxZeroWindowTxId(edgeRunId, edgeSegmentId, event.startedAtMs),
                )
            }
            RxZeroPhase.ENDED -> rxZeroWindowContext ?: return
        }
        DpiTelemetry.sink(applicationContext).offer(
            rxZeroWindowTelemetryEvent(
                event = event,
                runId = window.runId,
                txId = window.txId,
                segmentId = window.segmentId,
                timestampMs = System.currentTimeMillis(),
            ),
        )
        when (event.phase) {
            RxZeroPhase.STARTED -> rxZeroWindowContext = window
            RxZeroPhase.ENDED -> rxZeroWindowContext = null
        }
    }

    private fun startUpstreamMonitor(generation: Int) {
        stopUpstreamMonitor()
        telemetrySampleSegmentId = null
        upstreamHealthTracker.reset()
        upstreamMonitorTask = upstreamMonitorExecutor.scheduleWithFixedDelay(
            {
                // Stamp the epoch BEFORE the probe runs: a result that raced across a
                // window boundary is discarded instead of counting (CT-I05-3.2 matrix 2).
                // A stale epoch view from this thread only fails safe (DISCARD).
                val epochAtProbeStart = upstreamHealthTracker.currentEpoch
                val tunnelAtProbeStart = tunnelEpoch
                val gapEpochAtProbeStart = tunnelSupervisor.gapEpoch
                val engineRunAtProbeStart = AppContainer.orchestrator?.uiState?.stableRunId
                val telemetrySegmentAtProbeStart = DpiTelemetry.currentSegmentId()
                val telemetrySegmentChanged = telemetrySegmentAtProbeStart != telemetrySampleSegmentId
                if (telemetrySegmentChanged) {
                    telemetrySampler.reset()
                    telemetrySampleSegmentId = telemetrySegmentAtProbeStart
                }
                val telemetryProbeSample = if (
                    tunnelAtProbeStart != null && telemetrySegmentAtProbeStart != null && engineRunAtProbeStart != null &&
                    gapWindowOpId == null &&
                    AppContainer.orchestrator?.uiState?.attributionStatus == AttributionStatus.VERIFIED
                ) {
                    runCatching {
                        val rawStats = HevNativeBridge.nativeStats()
                        val sampledAtElapsedMs = android.os.SystemClock.elapsedRealtime()
                        TelemetryProbeSample(
                            delta = telemetrySampler.sample(rawStats, sampledAtElapsedMs),
                            elapsedMs = sampledAtElapsedMs,
                        )
                    }.getOrNull()
                } else null
                val reachable = try {
                    hasReadySocksListener()
                } catch (_: Exception) {
                    false
                }
                mainHandler.post {
                    if (!isCurrentVpnCallbackGeneration(startupGeneration, generation)) return@post
                    if (lifecyclePhase != VpnLifecyclePhase.READY) return@post
                    val sampledAtElapsedMs = telemetryProbeSample?.elapsedMs ?: android.os.SystemClock.elapsedRealtime()
                    if (telemetrySegmentChanged) closeRxZeroWindowForGap(sampledAtElapsedMs)
                    val currentEngineRun = AppContainer.orchestrator?.uiState?.stableRunId
                    if (tunnelAtProbeStart != null && engineRunAtProbeStart != null &&
                        (currentEngineRun != engineRunAtProbeStart ||
                            AppContainer.orchestrator?.uiState?.attributionStatus != AttributionStatus.VERIFIED ||
                            !tunnelSupervisor.acceptCallback(
                            epoch = tunnelAtProbeStart,
                            gapEpoch = gapEpochAtProbeStart,
                            runId = engineRunAtProbeStart,
                            expectedRunId = currentEngineRun,
                        )
                    )) return@post
                    val telemetrySegmentStillCurrent = telemetrySegmentAtProbeStart != null &&
                        telemetrySegmentAtProbeStart == DpiTelemetry.currentSegmentId()
                    val telemetryDelta = telemetryProbeSample?.delta
                    if (telemetrySegmentStillCurrent && telemetryDelta != null &&
                        telemetryDelta.intervalMs in MIN_VALID_SAMPLE_MS..MAX_VALID_SAMPLE_MS && telemetryDelta.rebasedFields.isEmpty()
                    ) {
                        DpiTelemetry.recordHevDelta(telemetryDelta, telemetrySegmentAtProbeStart!!)
                    }
                    if (telemetrySegmentStillCurrent && telemetryProbeSample != null) {
                        val edge = when (val delta = telemetryDelta) {
                            null -> rxZeroDetector.onBaseline(telemetryProbeSample.elapsedMs)
                            else -> if (delta.intervalMs in MIN_VALID_SAMPLE_MS..MAX_VALID_SAMPLE_MS) {
                                rxZeroDetector.onSample(delta, telemetryProbeSample.elapsedMs)
                            } else {
                                val ended = rxZeroDetector.onGap(telemetryProbeSample.elapsedMs)
                                DpiTelemetry.onSchedulingGap()
                                ended
                            }
                        }
                        recordRxZeroEdge(edge, engineRunAtProbeStart, telemetrySegmentAtProbeStart)
                    }
                    val action = upstreamHealthTracker.recordProbe(reachable, epochAtProbeStart)
                    if (action == VpnUpstreamHealthAction.UPSTREAM_LOST) {
                        val reason = "Локальный ByeDPI SOCKS5 upstream недоступен"
                        Log.w(TAG, reason)
                        pendingFailureReason = reason
                        terminalFailure = reason
                        stopTunnel(RESULT_FAILED, reason)
                    }
                }
            },
            UPSTREAM_MONITOR_INTERVAL_MS,
            UPSTREAM_MONITOR_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun stopUpstreamMonitor() {
        upstreamMonitorTask?.cancel(false)
        upstreamMonitorTask = null
        upstreamHealthTracker.reset()
    }

    override fun onDestroy() {
        cancelPendingSharedShadePost()
        AppContainer.orchestrator?.detachListener(stateListener)
        unregisterShadeReceiver()
        // Process death / service teardown clears any open guard window (matrix 5).
        gapWindowOpId?.let { opId ->
            mainHandler.removeCallbacks(gapTimeoutTask)
            upstreamHealthTracker.closeExpectedGap(opId)
            tunnelSupervisor.onGapClosed()
            telemetrySampler.reset()
            gapWindowOpId = null
        }
        tunnelSupervisor.invalidate()
        resetRxZeroWindow()
        DpiTelemetry.onTunnelLost()
        tunnelEpoch = null
        startupInProgress = false
        startupGeneration++
        stopUpstreamMonitor()
        upstreamMonitorExecutor.shutdownNow()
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
        notificationVisible = false
        lifecyclePhase = VpnLifecyclePhase.STOPPED
        terminalFailure = null
        val outcomeSaved = persistOutcome(LifecycleOutcomePhase.STOPPED)
        if (!outcomeSaved) {
            terminalFailure = outcomePersistenceFailure ?: "Не удалось сохранить итог VPN"
            lifecyclePhase = VpnLifecyclePhase.TERMINAL
            persistOutcome(LifecycleOutcomePhase.FAILED, terminalFailure)
        }
        stopWaitInProgress = false
        startupInProgress = false
        startupGeneration++
        closeTun()
        nativeThread = null
        nativeReady = false
        isActive = false
        sendResult(if (outcomeSaved) resultCode else RESULT_FAILED, terminalFailure.takeIf { !outcomeSaved })
        releaseShadeForeground()
        stopSelf()
    }

    private fun finishFailure(message: String) {
        if (finishStarted) return
        finishStarted = true
        notificationVisible = false
        lifecyclePhase = VpnLifecyclePhase.TERMINAL
        terminalFailure = message
        if (!persistOutcome(LifecycleOutcomePhase.FAILED, message)) {
            terminalFailure = "$message; ${outcomePersistenceFailure ?: "итог не сохранён"}".take(400)
            persistOutcome(LifecycleOutcomePhase.FAILED, terminalFailure)
        }
        stopWaitInProgress = false
        startupInProgress = false
        startupGeneration++
        stopRequested.set(true)
        closeTun()
        nativeReady = false
        isActive = false
        sendResult(RESULT_FAILED, terminalFailure)
        releaseShadeForeground()
        stopSelf()
    }

    private fun persistOutcome(phase: LifecycleOutcomePhase, error: String? = null): Boolean {
        if (currentRunId <= 0L) return false
        return try {
            outcomeStore.write(
                LifecycleOutcomeRecord(
                    runId = currentRunId,
                    phase = phase,
                    failureMessage = if (phase == LifecycleOutcomePhase.FAILED) error?.take(400) ?: "Ошибка VPN" else null,
                ),
            )
            true
        } catch (failure: Exception) {
            outcomePersistenceFailure = "Не удалось сохранить состояние VPN ($phase): ${failure.message ?: failure.javaClass.simpleName}".take(400)
            Log.e(TAG, "Could not persist VPN lifecycle phase=$phase run=$currentRunId", failure)
            false
        }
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
        sendResultTo(
            target = receiver,
            code = code,
            message = message,
            queryId = queryId,
            publishLifecyclePhase = true,
        )
    }

    private fun sendResultTo(
        target: ResultReceiver?,
        code: Int,
        message: String? = null,
        queryId: Long? = null,
        publishLifecyclePhase: Boolean,
    ) {
        val data = android.os.Bundle().apply {
            if (message != null) putString(EXTRA_ERROR, message)
            if (queryId != null && queryId >= 0L) putLong(EXTRA_STATUS_QUERY_ID, queryId)
            putLong(EXTRA_RUN_ID, currentRunId)
        }
        if (publishLifecyclePhase) {
            // A real lifecycle edge publishes before the callback; a status snapshot
            // deliberately does not re-enter the lifecycle reducer.
            vpnPhaseForResult(code)?.let { phase -> AppContainer.orchestrator?.onVpnPhase(phase) }
        }
        runCatching { target?.send(code, data) }
            .onFailure { Log.w(TAG, "VPN state callback failed", it) }
    }

    private fun vpnPhaseForResult(resultCode: Int): VpnUiPhase? = when (resultCode) {
        RESULT_READY -> VpnUiPhase.RUNNING
        RESULT_STOPPED -> VpnUiPhase.STOPPED
        RESULT_FAILED -> VpnUiPhase.FAILED
        RESULT_STARTING -> VpnUiPhase.STARTING
        RESULT_STOPPING -> VpnUiPhase.STOPPING
        else -> null
    }

    /** Single shade-entry relay: stale/malformed actions are dropped (CT-I05-3.2/3.3). */
    private fun relayShadeAction(intent: Intent?) {
        val orchestrator = AppContainer.orchestrator ?: return
        val renderedRunId = intent?.getLongExtra(ShadeActionRouter.EXTRA_RENDERED_RUN_ID, -1L) ?: -1L
        val decision = ShadeActionRouter.decide(
            action = intent?.action,
            renderedRunId = renderedRunId,
            activeRunId = orchestrator.uiState.activeRunId,
            group = intent?.getStringExtra(ShadeActionRouter.EXTRA_VOTE_GROUP),
            vote = intent?.getStringExtra(ShadeActionRouter.EXTRA_VOTE_KIND),
            stableAttribution = stableAttributionFromUi(orchestrator.uiState),
            attributionStatus = orchestrator.uiState.attributionStatus,
            expectedGapOpen = orchestrator.uiState.expectedGapOpen,
            pendingTransition = orchestrator.uiState.pendingTransition,
            renderedConfigToken = intent?.getStringExtra(ShadeActionRouter.EXTRA_RENDERED_CONFIG_TOKEN)
                ?.let(::parseConfigIdentityToken)?.let(::voteConfigToken),
        )
        when (decision) {
            ShadeActionRouter.Decision.NextStrategy -> {
                val admission = orchestrator.requestNextFromShade(renderedRunId)
                orchestrator.reportShadeNextAdmission(admission)
            }
            ShadeActionRouter.Decision.StaleAction ->
                orchestrator.reportShadeNextAdmission(NextAdmission.StaleAction)
            is ShadeActionRouter.Decision.Vote -> recordShadeVote(decision)
            ShadeActionRouter.Decision.Drop -> Unit
        }
    }

    private fun recordShadeVote(vote: ShadeActionRouter.Decision.Vote) {
        val snapshot = strategySnapshot() ?: return
        val line = snapshot.line ?: return
        val record = feedbackRecordFor(
            sessionRunId = snapshot.runId,
            timestamp = System.currentTimeMillis(),
            strategyLine = line,
            entryId = snapshot.entryId,
            group = vote.group,
            vote = vote.vote,
            networkType = currentNetworkType(this),
            activeDomainSetHash = StrategyScope.effectiveHash(activeDomainSelection().activeDomainSetHash, line),
            engineRevision = ByedpiEngineClient.REVISION,
        )
        val outcome = DpiFeedbackStore(SharedPrefsFeedbackPersistence(feedbackPrefs())).toggleTyped(record)
        if (outcome.persisted) {
            DpiTelemetry.recordAcceptedVote(this, snapshot.runId, vote.group, vote.vote, outcome, record.strategyHash.take(12))
        } else {
            Log.w(TAG, "Shade vote persistence failed; telemetry was not recorded")
            updateNotification("Голос не сохранён: ошибка записи")
        }
    }

    private val userListStore by lazy {
        UserStrategyListStore(SharedPrefsUserStrategyListPersistence(feedbackPrefs()))
    }

    /**
 * SLICE-I05-6 (CT-I05-6.1): the shade renders from the same snapshot seam as the Activity.
 * Feedback #2 (F-I): assembled through the single [StrategySnapshot.fromUiState] seam so the
 * two hosts cannot drift (previously a hand-copied mirror missing the staged-selection fallback).
 */
    private fun strategySnapshot(state: DpiUiState): StrategySnapshot {
        val hostlistFallback = when (val read = SharedSessionStateWriter(feedbackPrefs()).read()) {
            is SessionLoadResult.Valid -> read.state.hostlistDomains.joinToString("\n")
            else -> ""
        }
        return StrategySnapshot.fromUiState(state, hostlistFallback, userListStore.load(), WsRankingWiring.rankingSnapshot(this))
    }

    private fun strategySnapshot(): StrategySnapshot? =
        AppContainer.orchestrator?.uiState?.let { strategySnapshot(it) }

    private fun feedbackRowSpecs(line: String?): List<FeedbackRowSpec> {
        val votes = line?.let { activeLine ->
            DpiFeedbackStore(SharedPrefsFeedbackPersistence(feedbackPrefs()))
                .votesForStrategy(strategyHashOf(activeLine))
        } ?: emptyMap()
        val selection = activeDomainSelection()
        val rows = selection.groups.filter { group -> group.enabled }
            .map { group -> FeedbackRowSpec(group.id, group.name, votes[group.id]) }
            .toMutableList()
        if (selection.customDomains.isNotEmpty()) {
            rows += FeedbackRowSpec("custom", getString(R.string.feedback_custom_group), votes["custom"])
        }
        return rows
    }

    private fun feedbackPrefs() = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)

    private fun activeDomainSelection(): DomainSetSelection = when (
        val read = DomainSetStore(FileDomainSetPersistence(java.io.File(filesDir, "domain-sets.json"))).load()
    ) {
        is DomainSetRead.Valid -> read.selection
        else -> DomainSetStore.selectionOf(DomainSetDefaults.groups())
    }

    /** Single «Следующая стратегия» action (compact + expanded) → the same owner entry (CT-I05-3.5 N3). */
    private fun nextStrategyPendingIntent(runId: Long): PendingIntent {
        val nextIntent = Intent(this, VpnModeService::class.java)
            .setAction(ShadeActionRouter.ACTION_NEXT_STRATEGY)
            // Intent extras do not participate in PendingIntent identity. Include the
            // rendered run in data so an old notification keeps its old, rejectable token.
            .setData(android.net.Uri.parse("byezapret://shade/next/$runId"))
            .putExtra(ShadeActionRouter.EXTRA_RENDERED_RUN_ID, runId)
        return PendingIntent.getService(
            this,
            NOTIFICATION_REQUEST_NEXT,
            nextIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Task 2026-12-21: the shade is a PROJECTION of shared engine state — it re-renders
     * exactly when its input (phase line + render model + contour sections) changes. The
     * apply+hello sync step lands here: publishStableAttribution flips the projection and
     * run identity right after the SOCKS5 greeting, and that fresh render reaches the live
     * engine process. The old render-on-every-emission + quiet-window band are gone; tap
     * claims never render — they go to the diagnostics journal.
     */
    private fun renderNotificationFromState(state: DpiUiState) {
        // F2: stamp the attempt at ENTRY — later entry is the fresher intent, so the
        // gate's newest-wins decision is well-defined even when emitters interleave.
        val attempt = shadeRenderGate.begin()
        if (!notificationVisible) return
        val phase = when (state.vpnPhase) {
            VpnUiPhase.STARTING, VpnUiPhase.RUNNING, VpnUiPhase.STOPPING, VpnUiPhase.FAILED -> state.vpnPhase
            VpnUiPhase.UNKNOWN, VpnUiPhase.STOPPED, VpnUiPhase.CONSENT_PENDING -> when (lifecyclePhase) {
                VpnLifecyclePhase.STARTING -> VpnUiPhase.STARTING
                VpnLifecyclePhase.READY -> VpnUiPhase.RUNNING
                VpnLifecyclePhase.STOPPING -> VpnUiPhase.STOPPING
                VpnLifecyclePhase.TERMINAL -> VpnUiPhase.FAILED
                VpnLifecyclePhase.STOPPED -> return
            }
        }
        val content = when (phase) {
            VpnUiPhase.STARTING -> getString(R.string.vpn_notification_starting)
            VpnUiPhase.RUNNING -> getString(R.string.vpn_running)
            VpnUiPhase.STOPPING -> getString(R.string.vpn_notification_stopping)
            VpnUiPhase.FAILED -> getString(R.string.vpn_notification_failed)
            else -> return
        }
        val model = shadeRenderModel()
        val sections = ContourShadeState.sections
        val fingerprint = Triple(content, model, sections)
        if (!shadeRenderGate.shouldRender(attempt, fingerprint)) return
        // updateNotification records the authoritative post-render key itself (the
        // pre-render fingerprint here would clobber it and re-open the duplicate-post
        // window — device-20261222T090554Z).
        updateNotification(content)
    }

    /** CT-I05-3.5 N1: build the merged notification from the shared sections. */
    private fun shadeNotification(content: ShadeContent, ongoing: Boolean, model: ShadeRenderModel): Notification {
        val renderedRunId = model.runId
        val stepIntent =
            if (renderedRunId > 0L && content.stepAction) nextStrategyPendingIntent(renderedRunId) else null
        val openFeedback = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_PANEL, PANEL_FEEDBACK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val rowFactory: ((Int, String, FeedbackVote) -> PendingIntent)? =
            if (stepIntent != null) { index, group, vote ->
                votePendingIntent(
                    renderedRunId,
                    model.configToken,
                    group,
                    vote,
                    NOTIFICATION_REQUEST_VOTES + index * 2 + if (vote == FeedbackVote.REJECTED) 1 else 0,
                )
            } else {
                null
            }
        return ContourShadeRenderer.build(
            context = this,
            content = content,
            ongoing = ongoing,
            stepIntent = stepIntent,
            rowIntent = rowFactory,
            openIntent = openFeedback,
        )
    }

    /**
     * Feedback #2 (F-I): ONE immutable model per composition pass — feedback rows and the
     * Next/Vote PendingIntents must never render from different runs (the old path read
     * `uiState` for the intents and re-read snapshot state for the rows).
     */
    private data class ShadeRenderModel(
        val runId: Long,
        val configToken: String?,
        val feedback: FeedbackSection?,
    )

    private fun shadeRenderModel(): ShadeRenderModel {
        val state = AppContainer.orchestrator?.uiState
        val snapshot = state?.let { strategySnapshot(it) }
        return ShadeRenderModel(
            runId = state?.activeRunId ?: 0L,
            configToken = state?.stableConfigToken,
            feedback = if (state != null && snapshot != null) feedbackSectionFor(state, snapshot) else null,
        )
    }

    /**
     * Task 2026-12-21: the shade block carries the TWO-STATE engine projection as its
     * anchor — «стратегия #N <flags>» or the coarse phase (stopped/running/switching).
     * Transient tap claims never render here; they are diagnostics-journal rows.
     */
    private fun feedbackSectionFor(state: DpiUiState, snapshot: StrategySnapshot): FeedbackSection {
        val anchor = ContourShadeRenderer.projectionText(this, engineStatusProjection(state, snapshot))
        val model = FeedbackNotificationContent.build(anchor, feedbackRowSpecs(snapshot.line))
        return FeedbackSection(
            anchor = model.activeStrategy,
            rows = model.rows,
            stepAction = model.stepActionLabel.isNotEmpty(),
            overflowMessage = model.overflowMessage,
        )
    }

    private fun renderShade(vpnLine: String, ongoing: Boolean, request: Boolean = false): Notification {
        val model = shadeRenderModel()
        ContourShadeState.depositVpn(vpnLine, model.feedback)
        broadcastShadeSync(line = vpnLine, renderer = true, request = request)
        return shadeNotification(ContourShadePolicy.buildContent(ContourShadeState.sections), ongoing, model)
    }

    private fun startForegroundWithSharedShade(
        notification: Notification,
        immediate: Boolean = false,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startForegroundWithSharedShade(notification, immediate) }
            return
        }
        // Task 2026-12-21: no coalescer sleep — post now. The render cadence is bounded
        // by engine-state changes, so the apply+hello sync render always lands on a live
        // engine process (nothing batches behind a quiet window anymore).
        postSharedShadeNow(notification, forceMainForeground = immediate)
    }

    private fun postSharedShadeNow(notification: Notification, forceMainForeground: Boolean = false) {
        // Once the isolated engine has advertised its line, let that FGS be the sole
        // writer for the shared notification id. Concurrent startForeground calls from
        // both services can leave NotificationManager holding an older snapshot.
        if (forceMainForeground || ContourShadeState.sections.engineLine == null) {
            startForeground(
                ContourShadeRenderer.SHARED_NOTIFICATION_ID,
                notification,
                foregroundType(),
            )
        }
        // Give the engine the complete renderer output, including its run-bound action
        // and sticky admission feedback; it owns the shared id while its line is present.
        broadcastShadeSync(renderer = true, sharedNotification = notification)
    }

    private fun cancelPendingSharedShadePost() {
        // Task 2026-12-21: the coalescer band is gone — nothing pending to cancel.
    }

    /** CT-I05-3.5 N1 stop protocol: DETACH for survivors, REMOVE as the last contour. */
    private fun releaseShadeForeground() {
        ContourShadeState.depositVpn(null, null)
        val remaining = ContourShadeState.sections
        val rendererAlive = remaining.tgLine != null
        broadcastShadeSync(line = null, gone = true, renderer = rendererAlive)
        if (ContourShadePolicy.stopOp(Contour.VPN, remaining, mainRendererAlive = true) == ShadeRenderOp.REMOVE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            return
        }
        if (remaining.tgLine == null && remaining.engineLine != null) {
            // Engine-only survivor: no other main renderer — post its line before DETACH.
            getSystemService(NotificationManager::class.java).notify(
                ContourShadeRenderer.SHARED_NOTIFICATION_ID,
                shadeNotification(ContourShadePolicy.buildContent(remaining), ongoing = true, shadeRenderModel()),
            )
        }
        stopForeground(STOP_FOREGROUND_DETACH)
    }

    private fun broadcastShadeSync(
        line: String? = null,
        gone: Boolean = false,
        renderer: Boolean? = null,
        request: Boolean = false,
        sharedNotification: Notification? = null,
    ) {
        val intent = Intent(ContourShadeSync.ACTION).setPackage(packageName)
            .putExtra(ContourShadeSync.EXTRA_CONTOUR, ContourShadeSync.VPN_NAME)
            .putExtra(ContourShadeSync.EXTRA_GONE, gone)
            .putExtra(ContourShadeSync.EXTRA_REQUEST, request)
        if (line != null) intent.putExtra(ContourShadeSync.EXTRA_LINE, line)
        if (renderer != null) intent.putExtra(ContourShadeSync.EXTRA_RENDERER, renderer)
        if (sharedNotification != null) {
            intent.putExtra(ContourShadeSync.EXTRA_NOTIFICATION, sharedNotification)
        }
        sendBroadcast(intent, ContourShadeSync.permissionFor(packageName))
    }

    private var shadeReceiver: BroadcastReceiver? = null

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
                if (intent.getBooleanExtra(ContourShadeSync.EXTRA_REQUEST, false)) {
                    ContourShadeState.sections.vpnLine?.let { line ->
                        broadcastShadeSync(line = line, renderer = true)
                    }
                }
                when (intent.getStringExtra(ContourShadeSync.EXTRA_CONTOUR)) {
                    ContourShadeSync.ENGINE_NAME -> {
                        val gone = intent.getBooleanExtra(ContourShadeSync.EXTRA_GONE, false)
                        ContourShadeState.depositEngine(
                            if (gone) null else intent.getStringExtra(ContourShadeSync.EXTRA_LINE),
                        )
                        refreshFromStateIfVisible()
                    }
                    ContourShadeSync.TG_NAME -> refreshFromStateIfVisible()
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

    private fun refreshFromStateIfVisible() {
        if (!notificationVisible) return
        val state = AppContainer.orchestrator?.uiState ?: return
        renderNotificationFromState(state)
    }

    private fun unregisterShadeReceiver() {
        shadeReceiver?.let { runCatching { unregisterReceiver(it) } }
        shadeReceiver = null
    }

    private fun votePendingIntent(
        runId: Long,
        configToken: String?,
        group: String,
        vote: FeedbackVote,
        requestCode: Int,
    ): PendingIntent {
        // Intent extras do not participate in PendingIntent identity. Request codes are
        // based on row position, which is reused when the rendered group changes; without
        // data identity Android updates the old token and a retained RemoteViews row can
        // cast its old vote against the replacement group/run/config.
        val identity = android.net.Uri.Builder()
            .scheme("byezapret")
            .authority("shade")
            .appendPath("vote")
            .appendPath(runId.toString())
            .appendPath(configToken.orEmpty())
            .appendPath(group)
            .appendPath(vote.name)
            .build()
        val intent = Intent(this, VpnModeService::class.java)
            .setAction(ShadeActionRouter.ACTION_FEEDBACK_VOTE)
            .setData(identity)
            .putExtra(ShadeActionRouter.EXTRA_RENDERED_RUN_ID, runId)
            .putExtra(ShadeActionRouter.EXTRA_RENDERED_CONFIG_TOKEN, configToken)
            .putExtra(ShadeActionRouter.EXTRA_VOTE_GROUP, group)
            .putExtra(ShadeActionRouter.EXTRA_VOTE_KIND, vote.name)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun updateNotification(text: String, request: Boolean = false, immediate: Boolean = false) {
        Log.i(
            TAG,
            "Shared notification update run=$currentRunId lifecycle=$lifecyclePhase " +
                "uiPhase=${AppContainer.orchestrator?.uiState?.vpnPhase} visible=$notificationVisible " +
                "stopRequested=${stopRequested.get()} content=${text.take(120)}",
        )
        // Imperative lifecycle renders (start/stop edges, vote errors) bypass the
        // projection fingerprint and invalidate it so the next state render refreshes.
        shadeRenderGate.reset()
        val notification = renderShade(text, ongoing = !stopRequested.get(), request = request)
        // device-20261222T090554Z: record what THIS post actually rendered (content +
        // model + sections AFTER renderShade's deposit) so an identical follow-up
        // projection render stays suppressed. Without this record each state change
        // burst-posts 2-3 identical enqueues; the NMS enqueue-rate limiter then sheds
        // one mid-burst and the shared notification freezes on stale content
        // («Restarted VPN must reclaim the merged shared notification»).
        shadeRenderGate.markRendered(Triple(text, shadeRenderModel(), ContourShadeState.sections))
        startForegroundWithSharedShade(notification, immediate = immediate)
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
        const val EXTRA_RUN_ID = "vpn.run_id"
        const val EXTRA_RECEIVER = "vpn.result.receiver"
        const val EXTRA_ERROR = "vpn.error"
        const val NOTIFICATION_REQUEST_NEXT = 1001
        const val NOTIFICATION_REQUEST_VOTES = 2000
        const val EXTRA_REPLACE_EXISTING = "vpn.replace.existing"
        const val RESULT_READY = EngineResults.VPN_READY
        private const val UPSTREAM_MONITOR_INTERVAL_MS = 5_000L
        private const val MIN_VALID_SAMPLE_MS = 4_000L
        private const val MAX_VALID_SAMPLE_MS = 10_000L

        /** CT-I05-3.2: stop 2 s + ready 8 s + margin — the guard window is time-bounded. */
        private const val SWITCH_GAP_TIMEOUT_MS = 12_000L
        const val RESULT_STOPPED = EngineResults.VPN_STOPPED
        const val RESULT_FAILED = EngineResults.VPN_FAILED
        const val RESULT_STARTING = EngineResults.VPN_STARTING
        const val RESULT_STOPPING = EngineResults.VPN_STOPPING
        private const val TELEGRAM_PACKAGE = "org.telegram.messenger"
        private const val TELEGRAM_WEB_PACKAGE = "org.telegram.messenger.web"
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
