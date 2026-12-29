package io.github.firstagentdev.byezapret

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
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
    /**
     * CZ-24: how fast rejects arrive, so the shade can show a storm instead of hiding it.
     * rc17 (H1): replaced at every run start - a rate belongs to a run, not to the service.
     */
    @Volatile private var rejectWindow = TgRejectWindow()

    /** CZ-30: sessions that actually reached upstream while the storm was running. */
    private val liveSinceStorm = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * CT-I07-23.10 (INV19): sockets whose close the storm policy delayed. Owned by
     * [stormScheduler] - never by a session thread - and present here until the delay elapses
     * (or run teardown closes them): the session task's finally leaves a member socket in
     * `activeClientSockets`/`runClients` untouched, so teardown still sees and closes it.
     */
    private val heldStormSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()

    /**
     * CT-I07-23.10 (INV19.2): the single daemon thread that closes held sockets after their
     * delay. A delayed close must never occupy the session pool or a handshake permit.
     */
    private val stormScheduler = java.util.concurrent.ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "tg-storm-scheduler").apply { isDaemon = true }
    }

    /**
     * CT-I07-23.5 (INV18): the collision detector + rotation core. Fed at every verdict from the
     * session summaries; reset per run alongside the reject window (H1).
     */
    private val collisionPolicy = TgCollisionPolicy()

    /** One thread for rotations: bind + persist + swap must never run on a session thread. */
    private val collisionRotationExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tg-collision-rotation").apply { isDaemon = true }
    }

    /** True while a rotation task is queued/running - a storm feeds the executor once, not per reject. */
    private val collisionRotationInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * CT-I07-23.5 (INV18): the run's CURRENT listener socket. The accept loop reads it per
     * iteration; a rotation publishes the candidate here and closes the previous socket.
     */
    private val listenerSocketRef = java.util.concurrent.atomic.AtomicReference<java.net.ServerSocket?>()

    /** A rotation candidate bound but not yet adopted by the swap (or aborted). */
    private val pendingRotationSocket = java.util.concurrent.atomic.AtomicReference<java.net.ServerSocket?>()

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
    /**
     * L2 (round-2 review): the last start's receiver, held weakly. A ResultReceiver carries the
     * activity's Handler, so a strong field here kept the whole pre-rotation activity (and its view
     * hierarchy) alive for as long as the relay ran - hours. The activity itself holds the receiver as a
     * field, so it stays reachable exactly as long as it is alive.
     */
    @Volatile private var receiverRef: java.lang.ref.WeakReference<ResultReceiver>? = null
    @Volatile private var activeGeneration: Int = 0
    /** Highest request id seen by this service instance; run identity remains in activeRunToken. */
    @Volatile private var latestRequestGeneration: Int = 0
    /** CT-I04-9.1 (H-03): identity of the run owning the fields and the accept task; adoption
     *  changes activeGeneration but never the token, a superseding start replaces it. */
    @Volatile private var activeRunToken: Any? = null
    @Volatile private var stopRequested: Boolean = false

    /**
     * rc16 (D-rc16-4): the listener socket and the run's visibility are published under one lock, so a
     * stop can never slip between "the socket exists" and "the run is visible".
     */
    private val runLock = Any()

    /**
     * F-rc10-1: when the main looper last ran. The beat line is written from a background scheduler, so
     * a frozen main thread still produces evidence - which is exactly what an ANR-class death looks like
     * from outside (no crash, no stop marker, nothing).
     */
    private val mainTickUptimeMs = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * F-rc11-4 (round-2 review): the beat's own window, in the two clocks that differ by deep sleep.
     * `elapsedRealtime` counts while the device sleeps, `uptimeMillis` does not - their difference over
     * one beat period is exactly the time the device spent asleep, which the field journal of
     * 2026-12-27 could not separate from a frozen main thread.
     */
    @Volatile private var lastBeatElapsedMs: Long = 0L
    @Volatile private var lastBeatUptimeMs: Long = 0L

    @Volatile private var heartbeatExecutor: java.util.concurrent.ScheduledExecutorService? = null

    /** L4 (round-2 review): heartbeat start (accept thread) and stop (main thread) must not race. */
    private val heartbeatLock = Any()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val incomingReceiver = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        } else {
            @Suppress("DEPRECATION") // typed overload requires API 33; minSdk 29 keeps the platform fallback
            intent?.getParcelableExtra(EXTRA_RECEIVER)
        }
        if (incomingReceiver != null) {
            receiverRef = java.lang.ref.WeakReference(incomingReceiver)
        }
        val gen = intent?.getIntExtra(EXTRA_GENERATION, 0) ?: 0
        val action = intent?.action
        val hasActiveRun = activeRunToken != null || startingOrRunning.get()
        if (action == ACTION_START && TgRunLifecycle.startRequestIsStale(
                incomingGeneration = gen,
                latestRequestGeneration = latestRequestGeneration,
                activeGeneration = activeGeneration,
                hasActiveRun = hasActiveRun,
            )
        ) {
            // A late start must not adopt a newer run or resurrect an older config. Its own caller
            // still gets an honest refusal; the current run and its token remain untouched.
            sendResult(
                RESULT_REFUSED,
                activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT,
                "TG start request is stale",
                gen,
                active = isActive,
                activeGeneration = activeGeneration,
            )
            return START_STICKY
        }
        if (gen > 0) latestRequestGeneration = maxOf(latestRequestGeneration, gen)
        when (action) {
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
                val config = if (refusal != null) null else resolveStartConfig(decoded)
                if (config == null) {
                    sendResult(RESULT_FAILED, TgRelayConfig.DEFAULT_PORT, refusal ?: "Конфигурация TG-прокси отклонена", gen)
                    releaseShadeForeground()
                    stopSelf(startId)
                } else {
                    startRelay(config, gen)
                }
            }
            ACTION_STOP -> stopRelay(startId, gen)
            null -> {
                // rc13: this is the system redelivering a sticky start after the process died -
                // the very case L7 could only answer from a foreground activity. Nothing is passed
                // in, so the answer comes from the two owners that survive a kill: the intent flag
                // (was it switched on?) and the config store (with which secret?).
                if (!restoreAfterProcessDeath(startId)) return START_NOT_STICKY
            }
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
        // rc13: START_STICKY is what lets the relay come back on its own after the system or a
        // native crash killed the process, instead of waiting for MainActivity to be opened. The
        // null-intent branch above refuses when the owner had switched the relay off, so nothing
        // restarts behind their back; a self-stop is not restarted by the platform either.
        return START_STICKY
    }

    /**
     * rc14: the intent carries a **hint**, the store carries the secret.
     *
     * The activity and the service can disagree - a stale activity instance, an intent queued across a
     * process death, a config the owner changed while the service was busy. Starting from the intent
     * alone would let the relay listen with a secret the store no longer has, which is exactly the
     * "an old secret is being processed" case this contour forbids (INV16). The store wins whenever it
     * has an answer.
     */
    private fun resolveStartConfig(decoded: TgConfigValidation): TgRelayConfig? {
        val fromIntent = (decoded as? TgConfigValidation.Accepted)?.config
        val store = runCatching { TgConfigHolder.of(this) }.getOrNull() ?: return null
        val storedResult = runCatching { store.peek() }
        // An unreadable store is not an empty store. Refuse before trying to mint a replacement.
        if (storedResult.isFailure) return null
        val stored = storedResult.getOrNull()
        if (stored != null) {
            if (fromIntent != null && fromIntent != stored) {
                Log.w(TAG, "TG start: the intent config is not the stored one, the store wins")
            }
            return TgStartConfig.resolve(stored)
        }

        // A direct ACTION_START can arrive before MainActivity has performed its first load. Keep
        // the store-only rule, but use the store's normal first-run path instead of refusing a valid
        // owner start solely because the file is empty. load() mints and read-back-persists a fresh
        // config; UNREADABLE, OLD_SCHEMA and a failed persistence still return no authorised config.
        val loaded = runCatching { store.load() }.getOrNull() ?: return null
        if (!loaded.persisted) {
            Log.w(TAG, "TG start: refusing an ephemeral config")
            return null
        }
        val config = loaded.config ?: return null
        if (fromIntent != null && fromIntent != config) {
            Log.w(TAG, "TG start: the empty store minted its own config; the intent is only a hint")
        }
        return TgStartConfig.resolve(config)
    }

    /**
     * rc13: rebuild a run from persistent state alone. Used when the platform restarts this service
     * with a null intent; refuses (and stops) unless the owner had the relay switched on and the
     * store can produce a config to listen with.
     */
    private fun restoreAfterProcessDeath(startId: Int): Boolean {
        // A null-intent redelivery is not a new run. Never let it adopt/reset a live positive
        // generation; a genuinely recreated service has no active run and may restore with zero.
        if (startingOrRunning.get() || isActive) return true
        if (!tgRelayIntentFlag().shouldRestore()) {
            stopSelf(startId)
            return false
        }
        if (latestRequestGeneration > 0) {
            // Only a genuinely recreated service (latestRequestGeneration == 0) may perform a
            // zero-generation restoration. A redelivery in an older instance must not resurrect
            // a run after a newer request or explicit stop.
            stopSelf(startId)
            return false
        }
        // Recovery is a read, not a second config-creation path: use the same store-only
        // authorisation as ACTION_START and refuse when there is no persisted value.
        val config = TgStartConfig.resolve(
            runCatching { TgConfigHolder.of(this).peek() }.getOrNull(),
        )
        if (config == null) {
            Log.w(TAG, "TG relay restart refused: no usable stored config")
            stopSelf(startId)
            return false
        }
        // The platform restarted a service that used to be in the foreground. On Android 12+ that is
        // not the same permission as an owner-initiated start, so a refusal here must not become the
        // next crash: the relay comes up either way, the shade line is what is lost.
        runCatching {
            registerShadeReceiver()
            createNotificationChannel()
            ContourShadeState.depositTg("TG-прокси восстанавливается...")
            startForegroundCompat(mergedShadeNotification(), immediate = true)
            broadcastShadeSync(line = "TG-прокси восстанавливается...", renderer = true, request = true)
        }.onFailure { failure ->
            Log.w(TAG, "TG relay restart: foreground refused (${failure.javaClass.simpleName})")
        }
        Log.i(TAG, "TG relay restart after process death, port=${config.port}")
        startRelay(config, generation = 0)
        return true
    }

    private fun startRelay(config: TgRelayConfig, generation: Int) {
        val runToken = Any()
        val acquired = synchronized(runLock) {
            if (startingOrRunning.compareAndSet(false, true)) {
                // Acquisition, config and ownership are one transition. Stop and collision swap
                // take this same lock, so neither can observe a half-published new run.
                stopRequested = false
                activeConfig = config
                activeGeneration = generation
                activeRunToken = runToken
                true
            } else {
                false
            }
        }
        if (!acquired) {
            // rc16 (D-rc16-1, D-rc16-5): one named decision instead of a port comparison. Adopting a
            // start that asks for a different config would announce READY for a run that does not
            // exist; silence (the old fall-through) would leave the screen in STARTING.
            when (val decision = TgBusyStart.decide(activeConfig, config)) {
                TgBusyStart.Adopt -> {
                    // CT-I04-9.1 (H-03): same run while starting/running — adopt this generation. The
                    // owning task announces READY with the CURRENT generation once bound; if the relay
                    // is already up, READY goes out now.
                    activeGeneration = generation
                    if (isActive) {
                        updateNotification("TG-прокси активен: 127.0.0.1:${config.port}")
                        sendResult(RESULT_READY, config.port, null, generation)
                    }
                }
                is TgBusyStart.Refuse -> {
                    // CT-I04-9.1 (H-03): the running configuration stays untouched and the request
                    // loses honestly, with a reason the owner can act on. rc17: the code is REFUSED, not
                    // FAILED - the relay is still running exactly as before, so a screen that says
                    // "ошибка" would be as untrue as the false READY this replaced.
                    sendResult(
                        RESULT_REFUSED,
                        activeConfig?.port ?: config.port,
                        decision.reason,
                        generation,
                        active = isActive,
                        activeGeneration = activeGeneration,
                    )
                }
            }
            return
        }
        // rc17 (H1): storm instrumentation is run-scoped. A quick restart used to carry the previous run's
        // reject rate, "live since storm" count into the new run's lines, which made the
        // journal accuse the wrong window.
        rejectWindow = TgRejectWindow()
        liveSinceStorm.set(0)
        collisionPolicy.resetRun()
        ContourShadeState.depositTgConnectPending(false)
        // CT-I04-9.1 (H-03): this run's ownership token — the accept task's guards compare
        // identity, so a same-port adoption (newer generation, same run) never kills it.
        updateNotification("TG-прокси запускается (127.0.0.1:${config.port})")

        acceptExecutor.execute {
            // Keep the effective configuration (including a freshened mint port) in scope for
            // both the accept loop's cleanup and the outer failure handler.
            var runConfig = config
            // Initialization can fail or return before the accept-loop finally is installed.
            // Keep run-local owners here so the outer finally can always release them, without
            // touching fields which may already belong to a newer run.
            var initializationListener: ServerSocket? = null
            var initializationResources: TgTransportResources? = null
            var initializationJournal: TgJournal? = null
            var initializationPool: TgWsPool? = null
            var initializationCallback: ConnectivityManager.NetworkCallback? = null
            var initializationClients: MutableSet<java.net.Socket>? = null
            // Set only after the inner finally completes; otherwise the outer finally is the
            // fallback for early initialization exits and exceptional inner cleanup.
            var acceptLoopCleanupCompleted = false
            try {
                if (stopRequested || activeRunToken !== runToken) {
                    // CT-I04-8.2 (CZ-03): never clear startingOrRunning here — after a superseding
                    // start it belongs to the new run, after a stop stopRelay already cleared it.
                    // CT-I04-9.1 (H-03): ownership is the token, not the generation — an adopted
                    // generation must not read as supersession.
                    return@execute
                }
                val effectiveDomains = config.effectiveCfDomains()
                // Adversarial F5 fix (INV18.1): a port this process just minted that turns out
                // busy is re-picked (same secret, persisted via the store) and the bind retried,
                // bounded. A LOADED config keeps its port: busy there is an honest failure
                // (the F5 senior pass confirmed there is no in-app port editor to recover with,
                // so re-picking only the untouched mint is what keeps a fresh install startable).
                var boundSocket: ServerSocket? = null
                var mintBindAttempts = 0
                while (boundSocket == null) {
                    try {
                        boundSocket = ServerSocket().apply {
                            reuseAddress = true
                            bind(InetSocketAddress(TgRelayConfig.DEFAULT_HOST, runConfig.port), 64)
                        }
                    } catch (failure: IOException) {
                        mintBindAttempts++
                        val freshened = if (mintBindAttempts <= MAX_MINT_BIND_ATTEMPTS &&
                            !stopRequested && activeRunToken === runToken
                        ) {
                            runCatching { TgConfigHolder.of(this@TgRelayService).freshenMintedPort() }.getOrNull()
                        } else {
                            null
                        }
                        if (freshened != null) {
                            runConfig = freshened
                            continue
                        }
                        val safeMsg = TgLogCensor.censor(
                            failure.message ?: "Не удалось открыть порт 127.0.0.1:${runConfig.port}",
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
                                sendResult(RESULT_FAILED, runConfig.port, safeMsg, activeGeneration)
                                releaseShadeForeground()
                                stopSelf()
                            }
                        }
                        return@execute
                    }
                }
                val socket = boundSocket!!
                initializationListener = socket

                if (stopRequested || activeRunToken !== runToken) {
                    // CT-I04-9.1 (H-03): token guard — see the task-entry guard.
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    // CT-I04-8.2 (CZ-03): flags belong to the superseding run (or were cleared by stopRelay).
                    return@execute
                }

                if (!claimListener(runToken, socket)) {
                    // rc16 (D-rc16-4): stopped between bind and publication - the socket goes away here and
                    // the run never becomes visible.
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    return@execute
                }
                // Adversarial F5 fix: a re-picked mint port becomes this run's config from here on
                // (journal, shade, READY and rotation all follow runConfig.port below). Do not let
                // a stopped/superseded task write it over the next run's config.
                if (runConfig !== config) {
                    synchronized(runLock) {
                        if (TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                            activeConfig = runConfig
                        }
                    }
                }
                val resources = TgTransportResources()
                initializationResources = resources
                val stats = TgStats()
                networkLabelCache = currentNetworkLabel()
                val tgJournal = TgJournal(
                    directory = tgJournalDirectory(),
                    networkLabel = { networkLabelCache },
                    extended = extendedDiagnosticsEnabled(),
                )
                initializationJournal = tgJournal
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
                initializationPool = wsPool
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
                // CT-I04-8.2 (CZ-03): this run's own clients — teardown of a superseded run must
                // never close (or wait for) sockets the current run accepted. The storm scheduler
                // also removes a held socket here when its delayed close fires.
                val runClients = java.util.concurrent.ConcurrentHashMap.newKeySet<java.net.Socket>()
                initializationClients = runClients
                // CT-I07-23.10 (INV19): one storm policy per run (storm state is run-scoped, H1).
                val stormPolicy = TgStormPolicy()
                val relaySession = TgRelaySession(
                    secretHex = config.secretHex,
                    h2MediaEnabled = config.h2MediaEnabled,
                    transportChain = chain,
                    relayExecutor = sessionExecutor,
                    sensitiveDomains = effectiveDomains,
                    stats = stats,
                    journal = tgJournal,
                    stormPolicy = stormPolicy,
                    stormHold = { socket, delayMs ->
                        // INV19.2: above the cap the socket closes at once (the parse already
                        // happened - it is the only discriminator, and its price is accepted);
                        // storm_overflow in stats shows the overflow regime on the device.
                        if (heldStormSockets.size >= HELD_STORM_CAP) {
                            stats.increment("storm_overflow")
                            false
                        } else {
                            heldStormSockets.add(socket)
                            try {
                                stormScheduler.schedule(
                                    {
                                        heldStormSockets.remove(socket)
                                        activeClientSockets.remove(socket)
                                        runClients.remove(socket)
                                        runCatching { socket.close() }
                                    },
                                    delayMs,
                                    java.util.concurrent.TimeUnit.MILLISECONDS,
                                )
                                true
                            } catch (_: RejectedExecutionException) {
                                heldStormSockets.remove(socket)
                                false
                            }
                        }
                    },
                )
                // Publish the run-owned transport and journal together only while this token still
                // owns the run. Constructors above remain run-local; a Stop can therefore never
                // snapshot a half-published initialization or observe stale objects after supersede.
                val resourcesPublished = synchronized(runLock) {
                    if (!TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                        false
                    } else {
                        transportResources = resources
                        journal = tgJournal
                        true
                    }
                }
                if (!resourcesPublished) return@execute
                val resetCallback = registerNetworkResetCallback(
                    schemePreference = schemePreference,
                    h2Transport = h2Transport,
                    wsTransport = wsTransport,
                    chain = chain,
                    wsPool = wsPool,
                    stats = stats,
                )
                initializationCallback = resetCallback
                if (!claimActive(runToken)) {
                    // rc16 (D-rc16-4): the owner already stopped this run while it was initialising. Close
                    // what was built and do NOT write the persistent ACTIVE flag: a later app open must not
                    // restore a run that was explicitly stopped. If another run owns the shared fields now,
                    // the outer finally cleans only the objects captured by this task.
                    return@execute
                }
                // L7: claimActive wrote the persistent owner flag under runLock, when the listener was
                // actually bound. A kill leaves it active and restorable; an explicit stop clears it.
                // CZ-28: a restart is a fact the file must carry - it resets every route's state.
                val previousUncleanStartMs = tgJournal.recordRun("start", activeGeneration)
                // rc15: which storage and revision this run actually uses - the evidence INV16.7 needs,
                // without a secret and without asking anybody to believe a comment.
                runCatching {
                    val store = TgConfigHolder.of(this)
                    // D-rc16-2: `persisted:false` is the honest note that this run's config is not what the
                    // storage holds (a failed write), so it exists only in memory. The owner is warned on the
                    // screen; the journal keeps the fact next to the revision that actually landed.
                    val durable = runCatching { store.peek() == runConfig }.getOrDefault(false)
                    tgJournal.recordConfig(
                        rev = store.revision(),
                        store = store.storeKind,
                        port = runConfig.port,
                        persisted = durable,
                        state = store.lastLoadState?.name,
                    )
                }
                // F-rc11-3: the previous run left no marker, so the process died. Ask the platform why -
                // "the system killed us" and "we crashed natively" produce the same silence in this file.
                if (previousUncleanStartMs != null) {
                    tgJournal.recordProcessExit(readProcessExitSince(previousUncleanStartMs))
                }
                startHeartbeat()
                wsPool.warmup()
                val modeSuffix = if (debugMediaHostMode == TgDirectMediaHostMode.DEFAULT) {
                    ""
                } else {
                    " [debugMediaHostMode=$debugMediaHostMode]"
                }
                Log.i(TAG, "TG local listener bound on 127.0.0.1:${runConfig.port}$modeSuffix")
                mainHandler.post {
                    // CT-I04-9.1 (H-03): announce the CURRENT generation — a second start on the
                    // same port while this run was binding adopts its generation (activeGeneration).
                    if (!stopRequested && activeRunToken === runToken) {
                        // SLICE-I07-18 (INV8, Q1): a non-default debug media mode stays visible in the shade.
                        updateNotification("TG-прокси активен: 127.0.0.1:${runConfig.port}$modeSuffix")
                        sendResult(RESULT_READY, runConfig.port, null, activeGeneration)
                    }
                }

                var listenerDeath: String? = null
                // CT-I07-23.5 (INV18): the accept loop always accepts on the run's CURRENT
                // listener, published through listenerSocketRef. A collision rotation swaps it
                // mid-run (bind candidate -> persist -> publish -> close old): the blocked
                // accept() on the old socket throws, the catch below sees the swap, and the loop
                // continues on the candidate with the same run token - INV17 fencing untouched,
                // no restart, and no session dies (the zero-accepts gate guarantees none carries
                // traffic).
                var currentListener = socket
                synchronized(runLock) {
                    // A stop/supersede may have landed after claimActive. Never publish this old
                    // socket over the next run's listener reference in that case.
                    if (TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                        listenerSocketRef.set(socket)
                    }
                }
                try {
                    while (!stopRequested && startingOrRunning.get() && activeRunToken === runToken) {
                        val client = try {
                            currentListener.accept()
                        } catch (failure: java.net.SocketException) {
                            val swapped = listenerSocketRef.get()
                            if (!stopRequested && activeRunToken === runToken &&
                                swapped != null && swapped !== currentListener
                            ) {
                                currentListener = swapped
                                continue
                            }
                            throw failure
                        }
                        var runOwned = false
                        val admitted = synchronized(runLock) {
                            if (!TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                                false
                            } else {
                                runOwned = true
                                activeClientSockets.add(client)
                                runClients.add(client)
                                try {
                                    sessionExecutor.execute {
                                // Wall-clock lifetime of the session, including teardown. setupMs alone
                                // cannot answer "did every media session die at ~25 s?" - the question the
                                // 2026-12-02 office Wi-Fi log left open (Q43).
                                val sessionStartNs = System.nanoTime()
                                if (!handshakeGate.tryEnter()) {
                                    // CZ-24: too many handshakes in flight - refuse this socket quickly
                                    // rather than let a silent flood eat the threads the pumps need.
                                    stats.increment("handshake_refused")
                                    // CT-I07-23.2 (INV15, CHK-9): logcat gets at most one refusal line per
                                    // refresh window - a storm must not pay a Log.w per socket.
                                    if (rejectWindow.takeRefresh()) {
                                        Log.w(TAG, "TG session refused: handshake gate is full")
                                    }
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
                                        // rc13: the window is the single owner of storm bookkeeping - it
                                        // counts, it names the reasons, and it is thread-safe. rc12 kept
                                        // the reasons in a second mutable map here and recorded into an
                                        // unsynchronized deque, which is the NPE that killed the process
                                        // three times in the owner's 2026-12-27 journal.
                                        rejectWindow.record(summary.rejectReason)
                                        if (rejectWindow.takeRefresh()) {
                                            val lastMinute = rejectWindow.lastMinute()
                                            val reasons = rejectWindow.reasons()
                                            val live = liveSinceStorm.get()
                                            val hint = TgStaleLinkHint.choose(reasons, live)
                                            mainHandler.post {
                                                if (hint != null) {
                                                    // CZ-30: name the mistake, not just its size.
                                                    showTgShadeLine(TgStaleLinkHint.text(hint))
                                                } else {
                                                    showTgShadeLine("TG-прокси активен: 127.0.0.1:${activeConfig?.port ?: config.port} · отказов за минуту: $lastMinute")
                                                }
                                            }
                                        }
                                    } else if (rejectWindow.takeRestore()) {
                                        liveSinceStorm.set(0)
                                        // The storm is over: a stale count in the shade would lie about now.
                                        mainHandler.post {
                                            showTgShadeLine("TG-прокси активен: 127.0.0.1:${activeConfig?.port ?: config.port}")
                                        }
                                    }
                                    // CT-I07-23.5 (INV18): collision detector counters at the verdict
                                    // (INV19.4 - fed from the summary; the tarpit already decided the
                                    // socket's delay, this counting is never masked by it).
                                    val acceptedParse = summary.rejectReason == null && summary.dcIdx != null
                                    val noticeWasPending = collisionPolicy.noticePending
                                    collisionPolicy.onVerdict(
                                        acceptedParse = acceptedParse,
                                        badInit = summary.rejectReason == TgRejectReason.BAD_INIT,
                                    )
                                    if (acceptedParse && noticeWasPending && !collisionPolicy.noticePending) {
                                        ContourShadeState.depositTgConnectPending(false)
                                        // CT-I07-23.8 (INV18.5): the rotation notice goes out on the
                                        // first accepted parse after the rotation.
                                        mainHandler.post {
                                            if (activeRunToken === runToken && !stopRequested) {
                                                updateNotification("TG-прокси активен: 127.0.0.1:${activeConfig?.port ?: config.port}")
                                            }
                                        }
                                    }
                                    if (collisionPolicy.rotationAllowed()) {
                                        maybeRotateCollision(runToken)
                                    }
                                } catch (failure: Throwable) {
                                    // rc13: a connection that fails is a fact about that connection, not a
                                    // reason for the process to end. Before this, anything thrown past the
                                    // session body reached the default uncaught handler - and the handler
                                    // installed in rc11 kills the process on purpose - so one bad socket
                                    // could take the whole relay with it. The owner's rule for this contour
                                    // is that processes behave: the fault becomes a journal line.
                                    reportSessionFault(failure, config, effectiveDomains, stats)
                                } finally {
                                    // CT-I07-23.10 (INV19): a socket handed to the storm scheduler
                                    // stays in both sets until the scheduler actually closes it
                                    // (runClients is closed and cleared by the accept-loop teardown).
                                    if (client !in heldStormSockets) {
                                        activeClientSockets.remove(client)
                                        runClients.remove(client)
                                    }
                                }
                                    }
                                    true
                                } catch (_: RejectedExecutionException) {
                                    false
                                }
                            }
                        }
                        if (!runOwned) {
                            // Stop won the registration lock: this socket was never admitted to the
                            // run and is not part of its teardown snapshot.
                            runCatching { client.close() }
                            continue
                        }
                        if (!admitted) {
                            // CZ-24: the pool is at its ceiling - refuse this client instead of growing.
                            runCatching { client.close() }
                            activeClientSockets.remove(client)
                            runClients.remove(client)
                            stats.increment("admission_rejected")
                            // CT-I07-23.2 (INV15, CHK-9): throttled for the same reason as the gate-full line.
                            if (rejectWindow.takeRefresh()) {
                                Log.w(TAG, "TG session refused: admission ceiling reached")
                            }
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
                    listenerDeath = safeMsg
                    Log.e(TAG, "TG accept loop error: $safeMsg")
                } catch (failure: Throwable) {
                    // L1 (round-2 review): anything that escapes the loop ends the run - it must not end it
                    // silently. Errors (an OOM in the accept thread) are reported the same way as IO failures.
                    val safeMsg = TgLogCensor.censor(
                        failure.message ?: failure.javaClass.simpleName,
                        secrets = listOf(config.secretHex),
                        sensitiveDomains = effectiveDomains,
                    )
                    listenerDeath = safeMsg
                    Log.e(TAG, "TG accept loop died: $safeMsg")
                } finally {
                    // L1: identity is read before the cleanup below can clear it.
                    val listenerGoneWithoutStop = !stopRequested && activeRunToken === runToken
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
                        // The next run may already have published its token while this old task
                        // was finishing on the single accept thread. Only this run may retire the
                        // shared running flag; otherwise its finally would clear the new run before
                        // the new accept loop's first iteration.
                        if (activeRunToken === runToken) {
                            isActive = false
                            startingOrRunning.set(false)
                            activeRunToken = null
                        }
                        try {
                            resources.close()
                        } catch (_: Throwable) {
                        }
                    }
                    // CT-I07-23.5 (INV18): publish-null and close follow the run's LAST listener
                    // (a rotation may have swapped it), not the socket this run bound first.
                    if (serverSocket === currentListener) serverSocket = null
                    if (listenerSocketRef.get() === currentListener) listenerSocketRef.set(null)
                    try {
                        currentListener.close()
                    } catch (_: IOException) {
                    }
                    // L1 (round-2 review): the run is over either way, but only a death needs a story. A stop
                    // request or a superseding start owns the shutdown; anything else leaves the app saying
                    // "активен" about a port nobody listens on.
                    if (listenerGoneWithoutStop) {
                        // Called right here, not posted: the cleanup above has already cleared the run token,
                        // so a posted guard would read "superseded" and the death would vanish - the exact
                        // silence this finding is about. Every call below is thread-safe on Android.
                        reportListenerDeath(runConfig.port, listenerDeath ?: "listener closed")
                    }
                    acceptLoopCleanupCompleted = true
                }
            } catch (failure: Throwable) {
                // rc17 (H3): everything between the bind and the accept loop used to sit outside any
                // guard. A constructor or an unexpected runtime failure there left the port bound, the
                // ACTIVE flag unset and the shade claiming "запускается" forever - a run that neither
                // works nor ends. One owner for that failure: release this run's fields (only while they
                // are still ours), tell the owner, and stop the service.
                Log.e(
                    TAG,
                    "TG relay init failed: " + TgLogCensor.censor(
                        failure.message ?: failure.javaClass.simpleName,
                        secrets = listOf(config.secretHex),
                        sensitiveDomains = config.effectiveCfDomains(),
                    ),
                )
                // CT-I04-8.2 (CZ-03) holds here too: a superseded task must not clear the run that replaced
                // it. Only the owner of the token releases the shared fields.
                val cleanupOwned = synchronized(runLock) {
                    if (activeRunToken === runToken) {
                        // Snapshot and clear while still owning the run. A new start cannot publish
                        // between the token check and the resource snapshot.
                        closeSocketsAndResourcesAsync()
                        startingOrRunning.set(false)
                        true
                    } else {
                        false
                    }
                }
                // The next accept task cannot start until this task returns, so stopping the old
                // heartbeat here cannot stop a heartbeat belonging to the next run.
                if (cleanupOwned) stopHeartbeat()
                mainHandler.post {
                    // The failure, its notification and the service stop all belong to this run.
                    // A stop or a newer start may have changed ownership while this was queued.
                    if (TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                        activeRunToken = null
                        sendResult(RESULT_FAILED, runConfig.port, "Не удалось запустить TG-прокси", activeGeneration)
                        releaseShadeForeground()
                        stopSelf()
                    }
                }
            } finally {
                // This also covers early returns and initialization exceptions before the accept-loop
                // finally is installed. All global clears below are identity-checked, so a newer run
                // can never have its listener, transport, journal or callback cleaned by this task.
                if (!acceptLoopCleanupCompleted) {
                    closeRunResourcesAsync(
                        listener = initializationListener,
                        clients = initializationClients,
                        resources = initializationResources,
                        runJournal = initializationJournal,
                        wsPool = initializationPool,
                        resetCallback = initializationCallback,
                    )
                }
            }
        }
    }

    /**
     * L1 (round-2 review): the accept loop ended on its own - `EMFILE` after a storm, a socket error, a
     * bind that later went away. The notification has to stop claiming the relay is up, the owner's
     * journal needs the cause, the activity needs a failure instead of a stale "running", and the service
     * has to go away instead of holding a foreground notification over a dead port.
     */
    private fun reportListenerDeath(port: Int, cause: String) {
        // The accept task's own `finally` has already cleared `isActive`, `startingOrRunning` and the run
        // token for this run (its guard is the same token that let us get here) - a second clear site would
        // be a second owner of the same flag, which is exactly what CT-I04-8.2 exists to prevent.
        stopHeartbeat()
        journal?.recordRunDied(cause, activeGeneration)
        journal?.flush()
        sendResult(RESULT_FAILED, port, "TG-прокси остановлен: $cause", activeGeneration)
        releaseShadeForeground()
        stopSelf()
    }


    /** rc16 (D-rc16-4): publishes the listener socket only if this run still owns the relay. */
    private fun claimListener(runToken: Any, socket: ServerSocket): Boolean = synchronized(runLock) {
        if (!TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) return false
        serverSocket = socket
        true
    }

    /** rc16 (D-rc16-4): the one place a run becomes visible - gated, and in the same lock as the socket. */
    private fun claimActive(runToken: Any): Boolean = synchronized(runLock) {
        if (!TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) return false
        isActive = true
        // The persistent owner flag is part of the same publication decision. A Stop between
        // isActive=true and this write used to leave ACTIVE set after an explicit stop.
        tgRelayIntentFlag().markActive()
        true
    }

    private fun closeSocketsAndResourcesAsync() {
        // Loopback ServerSocket.close() performs no network I/O and frees port 1443 immediately
        // so a rapid Stop -> Start never hits BindException (EADDRINUSE).
        // Capture the listener, clients and transport in one critical section. A stop followed by
        // a rapid start must hand the background teardown an old-run snapshot, never a mixture of
        // the old run and sockets/resources published by the new run.
        val snapshot = synchronized(runLock) {
            val current = serverSocket
            serverSocket = null
            val clients = activeClientSockets.toList()
            activeClientSockets.clear()
            // Held sockets are in the snapshot above (the session finally left them in
            // activeClientSockets), so teardown closes them like any other client; pending
            // scheduler closes afterwards are harmless no-ops.
            heldStormSockets.clear()
            val resources = transportResources
            transportResources = null
            Triple(current, clients, resources)
        }
        val (srv, clientsSnapshot, res) = snapshot
        try {
            srv?.close()
        } catch (_: IOException) {
        }
        closeClientsAndResourcesAsync(clientsSnapshot, res)
    }

    /**
     * Cleanup for one accept task, including initialization which failed before the accept-loop
     * finally was installed. Every global field is cleared only by identity with an object captured
     * by this task. Identity checks are required even when the token is still present: after
     * onDestroy has already run there may be no later global cleanup, and leaving a closed transport
     * or journal in those fields would leak the service through its network callback.
     */
    private fun closeRunResourcesAsync(
        listener: ServerSocket?,
        clients: MutableSet<java.net.Socket>?,
        resources: TgTransportResources?,
        runJournal: TgJournal?,
        wsPool: TgWsPool?,
        resetCallback: ConnectivityManager.NetworkCallback?,
    ) {
        // These objects are local to this task, even when another run now owns the shared fields.
        // Closing the pool is idempotent and cannot affect the new run.
        wsPool?.let { pool -> runCatching { pool.close() } }
        if (resetCallback != null) unregisterNetworkResetCallback(resetCallback)

        val clientSnapshot = synchronized(runLock) {
            if (listener != null && serverSocket === listener) serverSocket = null
            if (resources != null && transportResources === resources) transportResources = null
            if (runJournal != null && journal === runJournal) journal = null
            if (listener != null && listenerSocketRef.get() === listener) {
                listenerSocketRef.compareAndSet(listener, null)
            }
            val snapshot = clients?.toList().orEmpty()
            clients?.clear()
            for (client in snapshot) {
                activeClientSockets.remove(client)
                heldStormSockets.remove(client)
            }
            snapshot
        }
        try {
            listener?.close()
        } catch (_: IOException) {
        }
        closeClientsAndResourcesAsync(clientSnapshot, resources)
    }

    private fun closeClientsAndResourcesAsync(
        clientsSnapshot: List<java.net.Socket>,
        res: TgTransportResources?,
    ) {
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
        var stoppedJournal: TgJournal? = null
        var stoppedPort = TgRelayConfig.DEFAULT_PORT
        val decision = synchronized(runLock) {
            if (generation > 0) latestRequestGeneration = maxOf(latestRequestGeneration, generation)
            val hasActiveRun = activeRunToken != null || startingOrRunning.get()
            val current = TgRunLifecycle.stopDecision(
                activeGeneration = activeGeneration,
                incomingGeneration = generation,
                hasActiveRun = hasActiveRun,
                latestRequestGeneration = latestRequestGeneration,
            )
            if (current == TgRunLifecycle.StopDecision.STOP) {
                // Stop and a collision swap are serialized here. If the swap won the lock, this
                // teardown closes its candidate; if Stop won, the swap's token check refuses it.
                stopRequested = true
                activeGeneration = generation
                activeRunToken = null
                isActive = false
                startingOrRunning.set(false)
                ContourShadeState.depositTgConnectPending(false)
                // Keep the owner flag in the same critical section as the token/state transition;
                // claimActive uses this lock too, so ACTIVE cannot be written after this Stop.
                tgRelayIntentFlag().markStopped()
                stoppedJournal = journal
                stoppedPort = activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT
            }
            current
        }
        if (decision == TgRunLifecycle.StopDecision.STALE) {
            // The stop belongs to an older request. Do not clear the current token, close its
            // sockets, or emit STOPPED for a run that is still alive; answer with its snapshot.
            sendResult(
                RESULT_REFUSED,
                activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT,
                "TG stop request is stale",
                generation,
                active = isActive,
                activeGeneration = activeGeneration,
            )
            return
        }
        stopHeartbeat()
        stoppedJournal?.recordRun("stop", generation)
        stoppedJournal?.flush()
        closeSocketsAndResourcesAsync()
        sendResult(RESULT_STOPPED, stoppedPort, null, generation)
        releaseShadeForeground()
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep foreground TG relay alive when swiped from Recents (INV6 / INV7).
        Log.i(TAG, "Task removed; keeping foreground TG relay alive")
        super.onTaskRemoved(rootIntent)
    }

    override fun onCreate() {
        super.onCreate()
        serviceAlive = true
        startPending = false
    }

    override fun onDestroy() {
        serviceAlive = false
        startPending = false
        synchronized(runLock) {
            activeRunToken = null
            stopRequested = true
            isActive = false
            startingOrRunning.set(false)
        }
        unregisterShadeReceiver()
        stopHeartbeat()
        unregisterNetworkResetCallback()
        journal?.recordRun("stop", activeGeneration)
        journal?.flush()
        closeSocketsAndResourcesAsync()
        acceptExecutor.shutdownNow()
        sessionExecutor.shutdownNow()
        stormScheduler.shutdownNow()
        collisionRotationExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun registerNetworkResetCallback(
        schemePreference: TgSchemePreference,
        h2Transport: TgH2MediaTransport,
        wsTransport: TgWsTransport,
        chain: TgTransportChain,
        wsPool: TgWsPool,
        stats: TgStats,
    ): ConnectivityManager.NetworkCallback? {
        unregisterNetworkResetCallback()
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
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
        return try {
            cm.registerDefaultNetworkCallback(cb)
            networkCallback = cb
            cb
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register TG network callback: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun unregisterNetworkResetCallback() {
        val cb = synchronized(runLock) {
            val current = networkCallback ?: return
            networkCallback = null
            current
        }
        unregisterNetworkCallback(cb)
    }

    /** Unregister only the callback captured by this initialization task. */
    private fun unregisterNetworkResetCallback(expected: ConnectivityManager.NetworkCallback) {
        val cb = synchronized(runLock) {
            if (networkCallback !== expected) return
            networkCallback = null
            expected
        }
        unregisterNetworkCallback(cb)
    }

    private fun unregisterNetworkCallback(cb: ConnectivityManager.NetworkCallback) {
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
        val tickNow = android.os.SystemClock.uptimeMillis()
        val scheduler = synchronized(heartbeatLock) {
            heartbeatExecutor?.let { runCatching { it.shutdownNow() } }
            mainTickUptimeMs.set(tickNow)
            lastBeatUptimeMs = tickNow
            lastBeatElapsedMs = android.os.SystemClock.elapsedRealtime()
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "tg-relay-beat").apply { isDaemon = true }
            }.also { heartbeatExecutor = it }
        }
        runCatching {
            scheduler.scheduleAtFixedRate(
                {
                    runCatching {
                        // L4: a stop racing the start of this scheduler must not keep writing beats.
                        if (!isActive) return@runCatching
                        val nowUptime = android.os.SystemClock.uptimeMillis()
                        val nowElapsed = android.os.SystemClock.elapsedRealtime()
                        val awakeMs = (nowUptime - lastBeatUptimeMs).coerceAtLeast(0L)
                        val wallMs = (nowElapsed - lastBeatElapsedMs).coerceAtLeast(0L)
                        lastBeatUptimeMs = nowUptime
                        lastBeatElapsedMs = nowElapsed
                        // F-rc11-1: ticks the main thread MISSED. The old form measured the phase of two
                        // independent timers and read ~5 000 ms on a perfectly healthy process.
                        val missedMs = (nowUptime - mainTickUptimeMs.get() - MAIN_TICK_MS).coerceAtLeast(0L)
                        // F-rc11-4: time the device spent asleep inside this window; a frozen main
                        // thread leaves it at 0.
                        val sleepMs = (wallMs - awakeMs).coerceAtLeast(0L)
                        val runtime = Runtime.getRuntime()
                        val heapMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
                        journal?.recordBeat(activeGeneration, missedMs, heapMb, sleepMs)
                    }
                },
                TgJournal.BEAT_EVERY_MS,
                TgJournal.BEAT_EVERY_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS,
            )
        }
        val tick = object : Runnable {
            override fun run() {
                mainTickUptimeMs.set(android.os.SystemClock.uptimeMillis())
                if (isActive) mainHandler.postDelayed(this, MAIN_TICK_MS)
            }
        }
        mainHandler.post(tick)
    }

    private fun stopHeartbeat() {
        synchronized(heartbeatLock) {
            heartbeatExecutor?.let { runCatching { it.shutdownNow() } }
            heartbeatExecutor = null
        }
    }

    /**
     * rc13: turns an escaped session exception into a `session` line with `closed:"LOCAL_ERROR"` and
     * an `internal:` error, censored like every other emitted string (INV3). One bad connection must
     * never be able to end the process, and a failing one must never be able to hide.
     */
    private fun reportSessionFault(
        failure: Throwable,
        config: TgRelayConfig,
        effectiveDomains: List<String>,
        stats: TgStats,
    ) {
        val kind = failure.javaClass.simpleName
        val text = runCatching {
            TgLogCensor.censor(
                failure.message ?: "",
                secrets = listOf(config.secretHex),
                sensitiveDomains = effectiveDomains,
            )
        }.getOrDefault("")
        stats.increment("session_fault")
        Log.w(TAG, "TG session fault: $kind${if (text.isBlank()) "" else ": $text"}")
        runCatching { journal?.record(TgSessionSummary.internal(kind, text)) }
    }

    /**
     * F-rc11-3 (round-2 review): the platform's own record of why a process ended. API 30+; on 29 the
     * journal says NOT_REPORTED rather than pretending there was nothing to find. Runs on the accept
     * thread - a binder call has no business on the main thread.
     */
    private fun readProcessExitSince(afterMs: Long): TgProcessExitRecord? {
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = runCatching { getSystemService(ActivityManager::class.java) }.getOrNull()
            if (manager != null) {
                // The relay runs in the default process, and the platform names that process with the
                // package name (the manifest gives TgRelayService no `android:process`). Matching on it
                // keeps the routine deaths of `:engine`/`:lab`/`:validator` out of the answer.
                val processName = packageName
                val records = runCatching {
                    manager.getHistoricalProcessExitReasons(packageName, 0, 8).map { info ->
                        TgProcessExitRecord(
                            timestampMs = info.timestamp,
                            reason = info.reason,
                            processName = info.processName,
                            importance = info.importance,
                            description = runCatching { info.description }.getOrNull(),
                        )
                    }
                }.getOrDefault(emptyList())
                return TgProcessExit.pick(records, processName, afterMs)
            }
        }
        return null
    }

    private fun sendResult(
        code: Int,
        port: Int,
        error: String?,
        generation: Int,
        active: Boolean? = null,
        activeGeneration: Int? = null,
    ) {
        val bundle = Bundle().apply {
            putInt(EXTRA_PORT, port)
            putInt(EXTRA_GENERATION, generation)
            if (error != null) putString(EXTRA_ERROR, error)
            if (active != null) putBoolean(EXTRA_ACTIVE, active)
            if (activeGeneration != null) putInt(EXTRA_ACTIVE_GENERATION, activeGeneration)
        }
        receiverRef?.get()?.send(code, bundle)
    }

    private fun createNotificationChannel() {
        ContourShadeRenderer.ensureChannel(this)
    }

    private fun mergedShadeNotification(): Notification =
        ContourShadeRenderer.build(
            context = this,
            content = ContourShadePolicy.buildContent(ContourShadeState.sections),
            ongoing = true,
            // CT-I07-23.8 (INV18.5) + PR-1 fix: while a rotation notice is pending, the shared
            // FGS notification carries the connect action - in EVERY contour's render (the flag
            // is mirrored into ContourShadeState; the VPN renderer attaches the same action).
            connectAction = if (ContourShadeState.tgConnectPending) rotationConnectAction(this) else null,
        )

    /**
     * CT-I07-23.5 (INV18): queues at most one rotation task (the in-flight flag collapses a
     * storm's worth of triggers into one), tagged with the run token that observed the storm.
     */
    private fun maybeRotateCollision(runToken: Any) {
        if (!collisionRotationInFlight.compareAndSet(false, true)) return
        try {
            collisionRotationExecutor.execute {
                try {
                    rotateCollision(runToken)
                } finally {
                    collisionRotationInFlight.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            collisionRotationInFlight.set(false)
        }
    }

    /**
     * CT-I07-23.5 (INV18.3): make-before-break on the rotation thread - bind the candidate port,
     * persist it (the store's save read-backs), and only then swap the listener. The secret never
     * changes. Any failure aborts with the current listener untouched; a superseded run's
     * rotation does nothing at all.
     */
    private fun rotateCollision(runToken: Any) {
        if (stopRequested || activeRunToken !== runToken) return
        val store = TgConfigHolder.of(this)
        val baseConfig = activeConfig ?: return
        val newPort = collisionPolicy.rotate(
            currentPort = baseConfig.port,
            bindCandidate = { candidate ->
                try {
                    val bound = java.net.ServerSocket().apply {
                        reuseAddress = true
                        bind(java.net.InetSocketAddress(TgRelayConfig.DEFAULT_HOST, candidate), 64)
                    }
                    pendingRotationSocket.set(bound)
                    true
                } catch (_: java.io.IOException) {
                    false
                }
            },
            // Adversarial F3 fix: re-check ownership before persisting - a stop/supersede that
            // landed after the entry check must not move the stored port under a run that is
            // already gone (the swap's claimListener re-checks again; this closes the wide
            // bind->persist window, leaving only the microseconds persist->claim gap).
            persistPort = { candidate ->
                if (stopRequested || activeRunToken !== runToken) false
                else store.save(baseConfig.copy(port = candidate))
            },
            closeCurrent = { swapCollisionListener(runToken) },
            abortCandidate = {
                pendingRotationSocket.getAndSet(null)?.let { runCatching { it.close() } }
            },
        ) ?: return
        // The listener and activeConfig were committed atomically by swapCollisionListener.
        // A stop/supersede after that commit owns the next state; this old run must not write its
        // journal or shade over the newer run's state.
        if (stopRequested || activeRunToken !== runToken) return
        runCatching {
            journal?.recordConfig(
                rev = store.revision(),
                store = store.storeKind,
                port = newPort,
                persisted = true,
                state = TgConfigState.LOADED.name,
            )
        }
        Log.i(TAG, "TG listener port rotated to $newPort (a stale entry held the old port)")
        mainHandler.post {
            if (activeRunToken === runToken && !stopRequested) {
                updateNotification(getString(R.string.tg_rotation_notice))
            }
        }
    }

    /**
     * CT-I07-23.5 (INV18.3): the swap itself. Publishes the candidate through the same
     * claimListener gate a fresh bind uses (token + stop checks under runLock), points the
     * accept loop at it, and only then closes the previous listener - its blocked accept()
     * throws and the loop continues on the candidate. If the run was stopped or superseded
     * meanwhile, the candidate is closed unadopted instead.
     */
    private fun swapCollisionListener(runToken: Any): Boolean {
        val candidate = pendingRotationSocket.getAndSet(null) ?: return false
        synchronized(runLock) {
            val current = activeConfig
            if (current == null || !claimListener(runToken, candidate)) {
                runCatching { candidate.close() }
                return false
            }
            // The listener reference and activeConfig are committed together with the token check.
            // Start/Stop take the same lock, so a superseding run cannot observe a half-swapped
            // listener or have its config overwritten by this rotation afterwards.
            val previous = listenerSocketRef.get()
            listenerSocketRef.set(candidate)
            activeConfig = current.copy(port = candidate.localPort)
            ContourShadeState.depositTgConnectPending(true)
            if (previous !== candidate) {
                runCatching { previous?.close() }
            }
            return true
        }
    }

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

        /** CT-I07-23.10 (INV19.2): at most this many delayed closes are held at once. */
        private const val HELD_STORM_CAP = 96

        /** Adversarial F5 fix (INV18.1): bound on mint-port re-picks when the bind keeps losing. */
        private const val MAX_MINT_BIND_ATTEMPTS = 3

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_TG_RELAY"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_TG_RELAY"
        const val EXTRA_RECEIVER = "receiver"
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_PORT = "port"
        const val EXTRA_GENERATION = "generation"
        const val EXTRA_ACTIVE = "active"
        const val EXTRA_ACTIVE_GENERATION = "active_generation"
        const val EXTRA_ERROR = "error"
        /** CT-I07-23.8 (INV18.5): set by the rotation notice's button; MainActivity runs its connect flow. */
        const val EXTRA_OPEN_CONNECT = "io.github.firstagentdev.byezapret.extra.OPEN_CONNECT"

        private const val ROTATION_CONNECT_REQUEST_CODE = 4711

        /**
         * CT-I07-23.8 (INV18.5): the rotation notice's button. A projection of MainActivity's own
         * connect button - the same `R.string.connect_telegram` title, and the intent opens
         * MainActivity with [EXTRA_OPEN_CONNECT], which runs the very same `connectTelegram()`.
         * Companion-level so every contour renderer (TG-owned or VPN-owned) attaches the identical
         * action while the notice is pending (adversarial PR-1 fix).
         */
        fun rotationConnectAction(context: Context): Notification.Action {
            val intent = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_OPEN_CONNECT, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val pending = PendingIntent.getActivity(
                context,
                ROTATION_CONNECT_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_send),
                context.getString(R.string.connect_telegram),
                pending,
            ).build()
        }

        const val RESULT_READY = 30
        const val RESULT_STOPPED = 31
        const val RESULT_FAILED = 32

        /**
         * rc17 (D-rc16-1 follow-up): the request was refused while the relay keeps running. Neither
         * READY (nothing changed) nor FAILED (nothing broke) is true, so it gets its own answer.
         */
        const val RESULT_REFUSED = 33

        @Volatile var isActive: Boolean = false

        /** rc16 (D-rc16-4): does a service instance exist right now? Set by [onCreate], cleared by [onDestroy]. */
        @Volatile private var serviceAlive: Boolean = false
            private set

        /**
         * RC18-N4: `startForegroundService` has returned, but Android has not run `onCreate` yet.
         * The request still owns a possible listener, so Stop must not answer STOPPED and skip it.
         */
        @Volatile private var startPending: Boolean = false
            private set

        fun start(context: Context, config: TgRelayConfig, receiver: ResultReceiver, generation: Int) {
            val intent = Intent(context, TgRelayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CONFIG_JSON, TgRelayConfigCodec.encode(config))
                putExtra(EXTRA_RECEIVER, receiver)
                putExtra(EXTRA_GENERATION, generation)
            }
            startPending = true
            try {
                context.startForegroundService(intent)
            } catch (failure: Throwable) {
                startPending = false
                throw failure
            }
        }

        fun stop(context: Context, receiver: ResultReceiver, generation: Int) {
            // rc16 (D-rc16-4): existence of the service instance decides, not `isActive`. Asking
            // `isActive` answered "stopped" during STARTING without delivering ACTION_STOP, so the start
            // task went on to bind, mark ACTIVE and announce READY - the owner's Stop was a lie.
            if (TgRunLifecycle.stopAction(serviceAlive, startPending) == TgRunLifecycle.StopAction.ANSWER_STOPPED) {
                // There is no service instance to clear the persistent owner flag. An explicit Stop
                // must still win over a previous process's ACTIVE marker, or the next app open would
                // silently resurrect a run the owner just switched off.
                context.tgRelayIntentFlag().markStopped()
                answerStopped(receiver, generation)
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
                // A pending start may still bind. Never turn a failed dispatch into a false STOPPED.
                answerFailed(receiver, generation, context.getString(R.string.tg_stop_failed))
            }
        }

        private fun answerStopped(receiver: ResultReceiver, generation: Int) {
            val bundle = Bundle().apply {
                putInt(EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                putInt(EXTRA_GENERATION, generation)
            }
            receiver.send(RESULT_STOPPED, bundle)
        }

        private fun answerFailed(receiver: ResultReceiver, generation: Int, error: String) {
            val bundle = Bundle().apply {
                putInt(EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                putInt(EXTRA_GENERATION, generation)
                putString(EXTRA_ERROR, error)
            }
            receiver.send(RESULT_FAILED, bundle)
        }
    }
}
