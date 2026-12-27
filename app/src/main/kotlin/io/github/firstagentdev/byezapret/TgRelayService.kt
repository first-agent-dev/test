package io.github.firstagentdev.byezapret

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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
    // CZ-24: bounded - any co-resident app can open sockets on the loopback port, and the pool
    // must refuse rather than grow the process without a ceiling.
    private val sessionExecutor = TgSessionExecutors.newBounded()
    /** CZ-24: how fast rejects arrive, so the shade can show a storm instead of hiding it. */
    private val rejectWindow = TgRejectWindow()

    /** CZ-30: rejects of this storm by class, so the shade can name the mistake instead of a count. */
    private val rejectReasons = java.util.concurrent.ConcurrentHashMap<TgRejectReason, Int>()

    /** CZ-30: sessions that actually reached upstream while the storm was running. */
    private val liveSinceStorm = java.util.concurrent.atomic.AtomicInteger(0)

    /** CZ-28: the network label written into the journal (cellular / wifi / vpn / none). */
    @Volatile private var networkLabelCache: String = "unknown"
    /** CZ-24: bounds the handshake phase, not the pool the transfer pumps live in. */
    private val handshakeGate = TgHandshakeGate()
    /** CZ-25: rate-limited measurement of dials cut by our own WebSocket budget. */
    private val dialProbe = TgDialProbe()
    private val startingOrRunning = AtomicBoolean(false)
    private val activeClientSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var transportResources: TgTransportResources? = null
    @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var activeConfig: TgRelayConfig? = null
    /** CZ-24: the run's journal, so a stop can push its last partial second to disk. */
    @Volatile private var journal: TgJournal? = null
    @Volatile private var receiver: ResultReceiver? = null
    @Volatile private var activeGeneration: Int = 0
    /** CT-I04-9.1 (H-03): identity of the run owning the fields and the accept task; adoption
     *  changes activeGeneration but never the token, a superseding start replaces it. */
    @Volatile private var activeRunToken: Any? = null
    @Volatile private var stopRequested: Boolean = false

    /**
     * F-rc10-1: when the main looper last ran. The beat line is written from a background scheduler, so
     * a frozen main thread still produces evidence - which is exactly what an ANR-class death looks like
     * from outside (no crash, no stop marker, nothing).
     */
    private val mainTickMs = java.util.concurrent.atomic.AtomicLong(0L)

    /** Storm instrumentation: when the owner of a rejecting socket was last named in the journal. */
    private val lastOwnerMs = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile private var heartbeatExecutor: java.util.concurrent.ScheduledExecutorService? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        receiver = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        } else {
            @Suppress("DEPRECATION") // typed overload requires API 33; minSdk 29 keeps the platform fallback
            intent?.getParcelableExtra(EXTRA_RECEIVER)
        }
        val gen = intent?.getIntExtra(EXTRA_GENERATION, 0) ?: 0
        when (intent?.action) {
            ACTION_START -> {
                // Always enter foreground immediately on ACTION_START to satisfy Android 12+ FGS contract.
                registerShadeReceiver()
                createNotificationChannel()
                ContourShadeState.depositTg("TG-прокси запускается...")
                startForegroundCompat(mergedShadeNotification(), immediate = true)
                broadcastShadeSync(line = "TG-прокси запускается...", renderer = true, request = true)
                val decoded = TgRelayConfigCodec.decode(intent.getStringExtra(EXTRA_CONFIG_JSON))
                // CZ-23: a config from another schema version is refused by name, never guessed at.
                val refusal = TgStartupRefusal.of(decoded)
                val config = (decoded as? TgConfigValidation.Accepted)?.config
                if (config == null) {
                    sendResult(RESULT_FAILED, TgRelayConfig.DEFAULT_PORT, refusal ?: "Конфигурация TG-прокси отклонена", gen)
                    releaseShadeForeground()
                    stopSelf(startId)
                } else {
                    startRelay(config, gen)
                }
            }
            ACTION_STOP -> stopRelay(startId, gen)
            else -> {
                registerShadeReceiver()
                createNotificationChannel()
                ContourShadeState.depositTg("TG-прокси остановлен")
                startForegroundCompat(mergedShadeNotification(), immediate = true)
                sendResult(RESULT_FAILED, activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT, "Неизвестная команда TG-релея", gen)
                releaseShadeForeground()
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startRelay(config: TgRelayConfig, generation: Int) {
        if (!startingOrRunning.compareAndSet(false, true)) {
            val busyPort = activeConfig?.port
            when {
                busyPort == config.port -> {
                    // CT-I04-9.1 (H-03): same port while starting/running — adopt this
                    // generation. The owning task announces READY with the CURRENT
                    // generation once bound (its post reads activeGeneration); if the
                    // relay is already up, READY goes out now.
                    activeGeneration = generation
                    if (isActive) {
                        updateNotification("TG-прокси активен: 127.0.0.1:${config.port}")
                        sendResult(RESULT_READY, config.port, null, generation)
                    }
                }
                busyPort != null -> {
                    // CT-I04-9.1 (H-03): another port while busy — this start loses
                    // honestly instead of vanishing; running configuration untouched.
                    sendResult(RESULT_FAILED, config.port, "TG-релей уже запущен на порту $busyPort", generation)
                }
            }
            return
        }
        stopRequested = false
        activeConfig = config
        activeGeneration = generation
        // CT-I04-9.1 (H-03): this run's ownership token — the accept task's guards compare
        // identity, so a same-port adoption (newer generation, same run) never kills it.
        val runToken = Any()
        activeRunToken = runToken
        updateNotification("TG-прокси запускается (127.0.0.1:${config.port})")

        acceptExecutor.execute {
            if (stopRequested || activeRunToken !== runToken) {
                // CT-I04-8.2 (CZ-03): never clear startingOrRunning here — after a superseding
                // start it belongs to the new run, after a stop stopRelay already cleared it.
                // CT-I04-9.1 (H-03): ownership is the token, not the generation — an adopted
                // generation must not read as supersession.
                return@execute
            }
            val effectiveDomains = config.effectiveCfDomains()
            val socket = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(TgRelayConfig.DEFAULT_HOST, config.port), 64)
                }
            } catch (failure: IOException) {
                val safeMsg = TgLogCensor.censor(
                    failure.message ?: "Не удалось открыть порт 127.0.0.1:${config.port}",
                    secrets = listOf(config.secretHex),
                    sensitiveDomains = effectiveDomains,
                )
                Log.e(TAG, "Failed to bind TG listener: $safeMsg")
                // CT-I04-8.2 (CZ-03): a superseded run's bind failure must neither clear the
                // current run's flags nor stop the service from under it.
                // CT-I04-9.1 (H-03): report to whoever owns the run now (adopted generation included).
                if (activeRunToken === runToken) startingOrRunning.set(false)
                mainHandler.post {
                    if (activeRunToken === runToken) {
                        sendResult(RESULT_FAILED, config.port, safeMsg, activeGeneration)
                        releaseShadeForeground()
                        stopSelf()
                    }
                }
                return@execute
            }

            if (stopRequested || activeRunToken !== runToken) {
                // CT-I04-9.1 (H-03): token guard — see the task-entry guard.
                try {
                    socket.close()
                } catch (_: IOException) {
                }
                // CT-I04-8.2 (CZ-03): flags belong to the superseding run (or were cleared by stopRelay).
                return@execute
            }

            serverSocket = socket
            val resources = TgTransportResources()
            transportResources = resources
            val stats = TgStats()
            networkLabelCache = currentNetworkLabel()
            val tgJournal = TgJournal(
                directory = tgJournalDirectory(),
                networkLabel = { networkLabelCache },
                extended = extendedDiagnosticsEnabled(),
            )
            journal = tgJournal
            val schemePreference = TgSchemePreference()
            val h2Health = TgRouteHealthStore()
            val balancer = TgDomainBalancer(effectiveDomains)
            val debugMediaHostMode = resolveDebugMediaHostMode()
            val wsTransport = TgWsTransport(
                client = resources.httpClient,
                schemePreference = schemePreference,
                directMediaHostMode = debugMediaHostMode,
                frontingClient = resources.frontingWsClient,
                stats = stats,
                dialProbe = dialProbe,
                onDialProbe = { route, elapsedMs, opened -> tgJournal.recordProbe(route, elapsedMs, opened) },
            )
            val wsPool = TgWsPool(
                connector = wsTransport,
                executor = sessionExecutor,
                stats = stats,
            )
            val h2Transport = TgH2MediaTransport(
                client = resources.h2HttpClient,
                stats = stats,
                onRouteFailure = { dc, dom -> h2Health.markFailure(dc, dom) },
                // CZ-32: a cooled (dc, domain) must not be re-entered; the chain then falls through to
                // DIRECT_WS/CF_WS instead of repeating a silent POST until Telegram gives up.
                routeAvailable = { dc, dom -> h2Health.isAvailable(dc, dom) },
                schemePreference = schemePreference,
            )
            val tcpTransport = TgDirectTcpTransport()
            val chain = TgTransportChain(
                h2MediaConnector = h2Transport,
                directWsConnector = wsPool.asConnector(),
                cfWsConnector = wsTransport,
                directTcpConnector = tcpTransport,
                cfBalancer = balancer,
                secretsToCensor = listOf(config.secretHex),
                sensitiveDomains = effectiveDomains,
                h2Health = h2Health,
                skipDirectWsForMedia = (debugMediaHostMode == TgDirectMediaHostMode.SKIP_DIRECT_MEDIA),
                onRouteDecision = { line ->
                    Log.i(TAG, "tg route: $line")
                    // CZ-28: a decision that only exists in logcat cannot be audited from the file.
                    tgJournal.recordRouteDecision(line)
                },
            )
            val relaySession = TgRelaySession(
                secretHex = config.secretHex,
                h2MediaEnabled = config.h2MediaEnabled,
                transportChain = chain,
                relayExecutor = sessionExecutor,
                sensitiveDomains = effectiveDomains,
                stats = stats,
                journal = tgJournal,
            )
            registerNetworkResetCallback(
                schemePreference = schemePreference,
                h2Transport = h2Transport,
                wsTransport = wsTransport,
                chain = chain,
                wsPool = wsPool,
                stats = stats,
            )
            isActive = true
            // CZ-28: a restart is a fact the file must carry - it resets every route's state.
            tgJournal.recordRun("start", activeGeneration)
            startHeartbeat()
            wsPool.warmup()
            val modeSuffix = if (debugMediaHostMode == TgDirectMediaHostMode.DEFAULT) {
                ""
            } else {
                " [debugMediaHostMode=$debugMediaHostMode]"
            }
            Log.i(TAG, "TG local listener bound on 127.0.0.1:${config.port}$modeSuffix")
            mainHandler.post {
                // CT-I04-9.1 (H-03): announce the CURRENT generation — a second start on the
                // same port while this run was binding adopts its generation (activeGeneration).
                if (!stopRequested && activeRunToken === runToken) {
                    // SLICE-I07-18 (INV8, Q1): a non-default debug media mode stays visible in the shade.
                    updateNotification("TG-прокси активен: 127.0.0.1:${config.port}$modeSuffix")
                    sendResult(RESULT_READY, config.port, null, activeGeneration)
                }
            }

            // CT-I04-8.2 (CZ-03): this run's own clients — teardown of a superseded run must
            // never close (or wait for) sockets the current run accepted.
            val runClients = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()
            try {
                while (!stopRequested && startingOrRunning.get() && !socket.isClosed) {
                    val client = socket.accept()
                    activeClientSockets.add(client)
                    runClients.add(client)
                    // Storm instrumentation: the port must be read before the session closes the socket.
                    val remotePort = runCatching { client.port }.getOrDefault(-1)
                    val admitted = try {
                        sessionExecutor.execute {
                            // Wall-clock lifetime of the session, including teardown. setupMs alone
                            // cannot answer "did every media session die at ~25 s?" - the question the
                            // 2026-12-02 office Wi-Fi log left open (Q43).
                            val sessionStartNs = System.nanoTime()
                            if (!handshakeGate.tryEnter()) {
                                // CZ-24: too many handshakes in flight - refuse this socket quickly
                                // rather than let a silent flood eat the threads the pumps need.
                                stats.increment("handshake_refused")
                                Log.w(TAG, "TG session refused: handshake gate is full")
                                journal?.record(
                                    TgSessionSummary(
                                        dcIdx = null,
                                        transportKind = null,
                                        bytesClientToUpstream = 0,
                                        bytesUpstreamToClient = 0,
                                        error = "handshake gate full",
                                        closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
                                        rejectReason = TgRejectReason.OTHER,
                                    ),
                                )
                                runCatching { client.close() }
                                activeClientSockets.remove(client)
                                runClients.remove(client)
                                return@execute
                            }
                            // CZ-34: the gate bounds the *handshake*, as its contract says. Before this,
                            // the permit was held for the whole session (dur up to 207 s), so the 25th
                            // concurrent connection was closed instantly and invisibly - not even a journal
                            // line - exactly what a media burst looks like from Telegram's side.
                            val gateReleased = java.util.concurrent.atomic.AtomicBoolean(false)
                            val releaseGate = {
                                if (gateReleased.compareAndSet(false, true)) handshakeGate.exit()
                            }
                            try {
                                val summary = try {
                                    relaySession.handle(client, onHandshake = releaseGate)
                                } finally {
                                    releaseGate()
                                }
                                // INV3: every emitted string (session error and each attempt error) goes
                                // through the same censor, including the new CT-I04-6.1 attempt list.
                                val censor: (String?) -> String? = { raw ->
                                    raw?.let {
                                        TgLogCensor.censor(
                                            it,
                                            secrets = listOf(config.secretHex),
                                            sensitiveDomains = effectiveDomains,
                                        )
                                    }
                                }
                                val line = TgSessionLog.formatLine(
                                    summary = summary,
                                    durationMs = (System.nanoTime() - sessionStartNs) / 1_000_000,
                                    censor = censor,
                                )
                                if (summary.transportKind != null) liveSinceStorm.incrementAndGet()
                                if (summary.error != null) {
                                    Log.w(TAG, line)
                                } else {
                                    Log.i(TAG, line)
                                }
                                // CZ-24: a storm must be visible in the shade, at most one redraw per
                                // refresh interval - the per-socket cost stays a counter increment.
                                if (summary.rejectReason != null) {
                                    val reason = summary.rejectReason
                                    rejectReasons[reason] = (rejectReasons[reason] ?: 0) + 1
                                    rejectWindow.record()
                                    nameTheStormOnce(remotePort)
                                    if (rejectWindow.takeRefresh()) {
                                        val lastMinute = rejectWindow.lastMinute()
                                        val reasons = HashMap(rejectReasons)
                                        val live = liveSinceStorm.get()
                                        val hint = TgStaleLinkHint.choose(reasons, live)
                                        mainHandler.post {
                                            if (hint != null) {
                                                // CZ-30: name the mistake, not just its size.
                                                showTgShadeLine(TgStaleLinkHint.text(hint))
                                            } else {
                                                showTgShadeLine("TG-прокси активен: 127.0.0.1:${config.port} · отказов за минуту: $lastMinute")
                                            }
                                        }
                                    }
                                } else if (rejectWindow.takeRestore()) {
                                    rejectReasons.clear()
                                    liveSinceStorm.set(0)
                                    // The storm is over: a stale count in the shade would lie about now.
                                    mainHandler.post {
                                        showTgShadeLine("TG-прокси активен: 127.0.0.1:${config.port}")
                                    }
                                }
                            } finally {
                                activeClientSockets.remove(client)
                                runClients.remove(client)
                            }
                        }
                        true
                    } catch (_: RejectedExecutionException) {
                        false
                    }
                    if (!admitted) {
                        // CZ-24: the pool is at its ceiling - refuse this client instead of growing.
                        runCatching { client.close() }
                        activeClientSockets.remove(client)
                        runClients.remove(client)
                        stats.increment("admission_rejected")
                        Log.w(TAG, "TG session refused: admission ceiling reached")
                    }
                }
            } catch (_: SocketException) {
                // Expected when stopRelay() closes serverSocket.
            } catch (failure: IOException) {
                val safeMsg = TgLogCensor.censor(
                    failure.message ?: "Ошибка TG listener",
                    secrets = listOf(config.secretHex),
                    sensitiveDomains = effectiveDomains,
                )
                Log.e(TAG, "TG accept loop error: $safeMsg")
            } finally {
                unregisterNetworkResetCallback()
                wsPool.close()
                for (client in runClients.toList()) {
                    try {
                        client.close()
                    } catch (_: IOException) {
                    }
                    activeClientSockets.remove(client)
                }
                runClients.clear()
                // Wait briefly for closing sessions to finish emitting their TgSessionSummary
                // into stats so the final "TG stats summary" includes their transferred bytes.
                val drainDeadlineNs = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1_500L)
                while (runClients.isNotEmpty() && System.nanoTime() < drainDeadlineNs) {
                    try {
                        Thread.sleep(25L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                // Defence in depth for INV3: TgStats keys are enum/metric identifiers only, but
                // increment(name) is public, so the summary is censored like every other emission.
                Log.i(
                    TAG,
                    "TG stats summary: " + TgLogCensor.censor(
                        stats.formatSummary(),
                        secrets = listOf(config.secretHex),
                        sensitiveDomains = effectiveDomains,
                    ),
                )
                // CT-I04-8.2 (CZ-03): shared flags and resources are cleared only while the fields
                // still belong to this run. After a stop, stopRelay already cleared them (and the
                // async teardown closed the captured resources); after a superseding start, the
                // fields point at the new run and are not this task's to touch.
                if (transportResources === resources) {
                    transportResources = null
                    isActive = false
                    startingOrRunning.set(false)
                    if (activeRunToken === runToken) activeRunToken = null
                    try {
                        resources.close()
                    } catch (_: Throwable) {
                    }
                }
                if (serverSocket === socket) serverSocket = null
                try {
                    socket.close()
                } catch (_: IOException) {
                }
            }
        }
    }


    private fun closeSocketsAndResourcesAsync() {
        // Loopback ServerSocket.close() performs no network I/O and frees port 1443 immediately
        // so a rapid Stop -> Start never hits BindException (EADDRINUSE).
        val srv = serverSocket
        serverSocket = null
        try {
            srv?.close()
        } catch (_: IOException) {
        }
        // Snapshot active clients before handing off to the background thread so an old teardown
        // can never close sockets belonging to a subsequent startRelay() run.
        val clientsSnapshot = activeClientSockets.toList()
        activeClientSockets.clear()
        val res = transportResources
        transportResources = null
        if (clientsSnapshot.isEmpty() && res == null) return
        Thread(
            {
                for (client in clientsSnapshot) {
                    try {
                        client.close()
                    } catch (_: IOException) {
                    }
                }
                try {
                    res?.close()
                } catch (_: Throwable) {
                }
            },
            "tg-relay-teardown",
        ).start()
    }

    private fun stopRelay(startId: Int, generation: Int) {
        stopRequested = true
        activeGeneration = generation
        activeRunToken = null
        isActive = false
        startingOrRunning.set(false)
        stopHeartbeat()
        journal?.recordRun("stop", activeGeneration)
        journal?.flush()
        closeSocketsAndResourcesAsync()
        sendResult(RESULT_STOPPED, activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT, null, generation)
        releaseShadeForeground()
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep foreground TG relay alive when swiped from Recents (INV6 / INV7).
        Log.i(TAG, "Task removed; keeping foreground TG relay alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        unregisterShadeReceiver()
        stopRequested = true
        isActive = false
        startingOrRunning.set(false)
        stopHeartbeat()
        unregisterNetworkResetCallback()
        journal?.recordRun("stop", activeGeneration)
        journal?.flush()
        closeSocketsAndResourcesAsync()
        acceptExecutor.shutdownNow()
        sessionExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun registerNetworkResetCallback(
        schemePreference: TgSchemePreference,
        h2Transport: TgH2MediaTransport,
        wsTransport: TgWsTransport,
        chain: TgTransportChain,
        wsPool: TgWsPool,
        stats: TgStats,
    ) {
        unregisterNetworkResetCallback()
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val tracker = TgNetworkGenerationTracker()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val hasVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val handle = network.networkHandle
                when (val decision = tracker.onNetworkEvent(hasVpn, validated, System.currentTimeMillis(), handle)) {
                    is GenerationDecision.NewGeneration -> {
                        // CT-I04-4.5b: reset ONLY scheme preference, verifiedApiUrls, directWsBlockedUntil,
                        // fronting preference, and the idle WS warmup pool. Never clear per-domain cooldowns
                        // or cancel active sockets.
                        // CZ-35 (N2): a flap on the *same* network must not wipe what the last dials proved -
                        // otherwise every generation pays 2.5-4 s again to re-learn that TLS is cut and
                        // KWS_MAIN never opens (rc8: one 7 764 ms setup and four 4 198-4 230 ms ones against
                        // a 220 ms median). Only the caches that depend on addresses are dropped.
                        val previousLabel = networkLabelCache
                        val newLabel = currentNetworkLabel()
                        val keepsMemory = TgNetworkResetPolicy.keepsRouteMemory(previousLabel, newLabel)
                        if (keepsMemory) {
                            h2Transport.clearVerifiedUrls()
                            wsTransport.resetFrontingPreference()
                            wsPool.resetForNetworkChange()
                        } else {
                            schemePreference.resetForGeneration(decision.id)
                            h2Transport.clearVerifiedUrls()
                            wsTransport.resetFrontingPreference()
                            chain.resetDirectWsCooldowns()
                            wsPool.resetForNetworkChange()
                        }
                        // CZ-36 (D3): a changed network leaves the old sockets dead. Upstream OkHttp keeps
                        // them in the pool and hands them out again - a recycled dead socket is exactly the
                        // "bytes went up, nothing came back" shape this contour spent days chasing. The
                        // eviction is unconditional: it costs one handshake per route on the next dial.
                        val evicted = runCatching { transportResources?.httpClient?.connectionPool?.evictAll() }.isSuccess
                        journal?.recordRouteDecision(
                            "network generation ${decision.id} ($previousLabel -> $newLabel): " +
                                "okhttp pools evicted=$evicted, " +
                                if (keepsMemory) "route memory kept" else "route memory reset",
                        )
                        // CZ-28: the next session line must say which network it ran on.
                        networkLabelCache = newLabel
                        stats.increment(if (keepsMemory) "network_generation_same" else "network_generation_resets")
                        Log.i(
                            TAG,
                            "TG network generation ${decision.id} ($previousLabel -> $newLabel): " +
                                if (keepsMemory) {
                                    "same network - scheme preference and directWs parking kept"
                                } else {
                                    "reset scheme/preflight/directWs/wsPool caches"
                                },
                        )
                    }
                    GenerationDecision.Ignore,
                    GenerationDecision.Debounce,
                    -> Unit
                }
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register TG network callback: ${t.javaClass.simpleName}")
        }
    }

    private fun unregisterNetworkResetCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
    }

    /**
     * F-rc10-1: one beat line every half minute, written from a background scheduler. Reader value:
     * the last beat before a death pins it to +/-30 s, `main_stall_ms` separates a frozen main thread
     * from a dead process, and `heap_mb` shows whether memory was climbing.
     */
    private fun startHeartbeat() {
        stopHeartbeat()
        mainTickMs.set(System.currentTimeMillis())
        val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "tg-relay-beat").apply { isDaemon = true }
        }
        heartbeatExecutor = scheduler
        runCatching {
            scheduler.scheduleAtFixedRate(
                {
                    runCatching {
                        val runtime = Runtime.getRuntime()
                        val heapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
                        val stall = System.currentTimeMillis() - mainTickMs.get()
                        journal?.recordBeat(activeGeneration, stall, heapMb)
                    }
                },
                TgJournal.BEAT_EVERY_MS,
                TgJournal.BEAT_EVERY_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS,
            )
        }
        val tick = object : Runnable {
            override fun run() {
                mainTickMs.set(System.currentTimeMillis())
                if (isActive) mainHandler.postDelayed(this, MAIN_TICK_MS)
            }
        }
        mainHandler.post(tick)
    }

    private fun stopHeartbeat() {
        heartbeatExecutor?.let { runCatching { it.shutdownNow() } }
        heartbeatExecutor = null
    }

    /**
     * Storm instrumentation (2026-12-27): name the app that owns a refusing socket, at most once per
     * [TgJournal.OWNER_EVERY_MS]. The 2026-12-27 journal held 57 642 rejects and not one word about who
     * sent them; guessing "a stale Telegram entry" cost the owner a wasted check.
     */
    private fun nameTheStormOnce(remotePort: Int) {
        val now = System.currentTimeMillis()
        val last = lastOwnerMs.get()
        if (last != 0L && now - last < TgJournal.OWNER_EVERY_MS) return
        if (!lastOwnerMs.compareAndSet(last, now)) return
        val uid = connectionOwnerUid(remotePort)
        val packages = runCatching { packageManager.getPackagesForUid(uid)?.toList().orEmpty() }
            .getOrDefault(emptyList())
        val rate = runCatching { rejectWindow.lastMinute() }.getOrDefault(0)
        val label = TgPeerOwner.label(uid, packages, android.os.Process.myUid())
        journal?.recordRejectOwner(uid, if (uid < 0) listOf(label) else packages, remotePort, rate)
        Log.i(TAG, "TG storm owner: $label port=$remotePort rate=$rate")
    }

    /** The platform's answer for one loopback 4-tuple; -1 when it refuses or the call is unavailable. */
    private fun connectionOwnerUid(remotePort: Int): Int {
        if (remotePort <= 0) return -1
        return runCatching {
            val manager = getSystemService(ConnectivityManager::class.java) ?: return -1
            val loopback = java.net.InetAddress.getLoopbackAddress()
            val local = java.net.InetSocketAddress(loopback, activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT)
            val remote = java.net.InetSocketAddress(loopback, remotePort)
            manager.getConnectionOwnerUid(android.system.OsConstants.IPPROTO_TCP, local, remote)
        }.getOrDefault(-1)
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
        ContourShadeRenderer.ensureChannel(this)
    }

    private fun mergedShadeNotification(): Notification =
        ContourShadeRenderer.build(
            context = this,
            content = ContourShadePolicy.buildContent(ContourShadeState.sections),
            ongoing = true,
        )

    /** CT-I05-3.5 N1 stop protocol: DETACH for survivors, REMOVE as the last contour. */
    private fun releaseShadeForeground() {
        ContourShadeState.depositTg(null)
        val remaining = ContourShadeState.sections
        val vpnAlive = remaining.vpnLine != null
        broadcastShadeSync(line = null, gone = true, renderer = vpnAlive)
        if (ContourShadePolicy.stopOp(Contour.TG, remaining, mainRendererAlive = true) == ShadeRenderOp.REMOVE) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            return
        }
        if (!vpnAlive && remaining.engineLine != null) {
            // Engine-only survivor: post its line before DETACH (renderer=false told engine to take over).
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(
                ContourShadeRenderer.SHARED_NOTIFICATION_ID,
                mergedShadeNotification(),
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
            .putExtra(ContourShadeSync.EXTRA_CONTOUR, ContourShadeSync.TG_NAME)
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
                    val mainAlive = ContourShadeState.sections.vpnLine != null ||
                        ContourShadeState.sections.tgLine != null
                    ContourShadeState.sections.tgLine?.let { line ->
                        broadcastShadeSync(line = line, renderer = mainAlive)
                    }
                }
                when (intent.getStringExtra(ContourShadeSync.EXTRA_CONTOUR)) {
                    ContourShadeSync.ENGINE_NAME -> {
                        depositEngine(intent)
                        refreshOwnShadeIfRendering()
                    }
                    ContourShadeSync.VPN_NAME -> refreshOwnShadeIfRendering()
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

    private fun refreshOwnShadeIfRendering() {
        // We only render while the VPN contour is absent; the VPN renderer owns the shade otherwise.
        if (ContourShadeState.sections.vpnLine != null || ContourShadeState.sections.tgLine == null) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        startForegroundCompat(mergedShadeNotification())
    }

    private fun unregisterShadeReceiver() {
        shadeReceiver?.let { runCatching { unregisterReceiver(it) } }
        shadeReceiver = null
    }

    private fun startForegroundCompat(notification: Notification, immediate: Boolean = false) {
        // Enter foreground synchronously on ACTION_START; later, when the engine line is
        // present, let its FGS be the sole writer for this shared notification id.
        if (immediate || ContourShadeState.sections.engineLine == null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(ContourShadeRenderer.SHARED_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(ContourShadeRenderer.SHARED_NOTIFICATION_ID, notification)
            }
        }
        broadcastShadeSync(renderer = true, sharedNotification = notification)
    }

    /**
     * CZ-24: a status line that never fights over the shared notification. The engine or the VPN may
     * own it, so the text is deposited and the notification is re-rendered only when this service is
     * the sole writer - a storm must not turn into a notification tug of war.
     */
    /** CZ-28: the owner's checkbox, read at run start so one run has one verbosity. */
    private fun extendedDiagnosticsEnabled(): Boolean = runCatching {
        getSharedPreferences(TgDiagnosticsSettings.PREFS, MODE_PRIVATE)
            .getBoolean(TgDiagnosticsSettings.KEY_EXTENDED_LOGGING, false)
    }.getOrDefault(false)

    /** CZ-28: which network this run is on - shape only, never a carrier name or an address. */
    private fun currentNetworkLabel(): String = runCatching {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "unknown"
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
        when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }.getOrDefault("unknown")

    private fun showTgShadeLine(text: String) {
        ContourShadeState.depositTg(text)
        broadcastShadeSync(line = text, renderer = true)
        refreshOwnShadeIfRendering()
    }

    private fun updateNotification(text: String) {
        ContourShadeState.depositTg(text)
        broadcastShadeSync(line = text, renderer = true)
        if (ContourShadeState.sections.vpnLine != null) return // the VPN renderer owns the shade
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        startForegroundCompat(mergedShadeNotification())
    }

    private fun resolveDebugMediaHostMode(): TgDirectMediaHostMode {
        if (!BuildConfig.DEBUG) return TgDirectMediaHostMode.DEFAULT
        return try {
            val file = java.io.File(filesDir, DEBUG_MEDIA_HOST_MODE_FILE)
            if (!file.isFile) return TgDirectMediaHostMode.DEFAULT
            TgDirectMediaHostMode.parseOrDefault(file.readText())
        } catch (_: Throwable) {
            TgDirectMediaHostMode.DEFAULT
        }
    }

    companion object {
        private const val DEBUG_MEDIA_HOST_MODE_FILE = "debug_tg_media_host_mode.txt"
        private const val TAG = "TgRelayService"

        /** F-rc10-1: how often the main looper proves it is alive; the beat reports the gap. */
        private const val MAIN_TICK_MS = 5_000L

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_TG_RELAY"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_TG_RELAY"
        const val EXTRA_RECEIVER = "receiver"
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_PORT = "port"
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
                putExtra(EXTRA_CONFIG_JSON, TgRelayConfigCodec.encode(config))
                putExtra(EXTRA_RECEIVER, receiver)
                putExtra(EXTRA_GENERATION, generation)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context, receiver: ResultReceiver, generation: Int) {
            if (!isActive) {
                val bundle = Bundle().apply {
                    putInt(EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                    putInt(EXTRA_GENERATION, generation)
                }
                receiver.send(RESULT_STOPPED, bundle)
                return
            }
            val intent = Intent(context, TgRelayService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECEIVER, receiver)
                putExtra(EXTRA_GENERATION, generation)
            }
            try {
                context.startService(intent)
            } catch (_: IllegalStateException) {
                val bundle = Bundle().apply {
                    putInt(EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                    putInt(EXTRA_GENERATION, generation)
                }
                receiver.send(RESULT_STOPPED, bundle)
            }
        }
    }
}
