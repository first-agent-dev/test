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

    /** Storm instrumentation: when the owner of a rejecting socket was last named in the journal. */
    private val lastOwnerMs = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile private var heartbeatExecutor: java.util.concurrent.ScheduledExecutorService? = null

    /** L4 (round-2 review): heartbeat start (accept thread) and stop (main thread) must not race. */
    private val heartbeatLock = Any()

    /**
     * L5 (round-2 review): what the platform said about a socket while it was still open. The kernel
     * forgets the connection the moment it closes, so the owner has to be sampled at accept time - which
     * is also when a storm's connections are born.
     */
    private class OwnerSample(val uid: Int, val packages: List<String>, val port: Int, val atMs: Long)

    @Volatile private var lastOwnerSample: OwnerSample? = null

    /** rc13: what the last sample answered; -1 means the platform refused and a retry is due. */
    @Volatile private var lastSampleUid: Int = -1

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
        val stored = runCatching { TgConfigHolder.of(this).peek() }.getOrNull()
        if (stored != null && fromIntent != null && fromIntent != stored) {
            Log.w(TAG, "TG start: the intent config is not the stored one, the store wins")
        }
        return TgStartConfig.resolve(stored)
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
        if (!startingOrRunning.compareAndSet(false, true)) {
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
        stopRequested = false
        activeConfig = config
        activeGeneration = generation
        // rc17 (H1): storm instrumentation is run-scoped. A quick restart used to carry the previous run's
        // reject rate, "live since storm" count and owner sample into the new run's lines, which made the
        // journal accuse the wrong window.
        rejectWindow = TgRejectWindow()
        liveSinceStorm.set(0)
        lastOwnerSample = null
        // CT-I04-9.1 (H-03): this run's ownership token — the accept task's guards compare
        // identity, so a same-port adoption (newer generation, same run) never kills it.
        val runToken = Any()
        activeRunToken = runToken
        updateNotification("TG-прокси запускается (127.0.0.1:${config.port})")

        acceptExecutor.execute {
            try {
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

                if (!claimListener(runToken, socket)) {
                    // rc16 (D-rc16-4): stopped between bind and publication - the socket goes away here and
                    // the run never becomes visible.
                    try {
                        socket.close()
                    } catch (_: IOException) {
                    }
                    return@execute
                }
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
                if (!claimActive(runToken)) {
                    // rc16 (D-rc16-4): the owner already stopped this run while it was initialising. Close
                    // what was built and do NOT write the persistent ACTIVE flag: a later app open must not
                    // restore a run that was explicitly stopped.
                    closeSocketsAndResourcesAsync()
                    return@execute
                }
                // L7 (round-2 review): the flag the next app open reads. Written when a listener is actually
                // bound, cleared only by an explicit stop - so a kill leaves it active and is restorable.
                tgRelayIntentFlag().markActive()
                // CZ-28: a restart is a fact the file must carry - it resets every route's state.
                val previousUncleanStartMs = tgJournal.recordRun("start", activeGeneration)
                // rc15: which storage and revision this run actually uses - the evidence INV16.7 needs,
                // without a secret and without asking anybody to believe a comment.
                runCatching {
                    val store = TgConfigHolder.of(this)
                    // D-rc16-2: `persisted:false` is the honest note that this run's config is not what the
                    // storage holds (a failed write), so it exists only in memory. The owner is warned on the
                    // screen; the journal keeps the fact next to the revision that actually landed.
                    val durable = runCatching { store.peek() == config }.getOrDefault(false)
                    tgJournal.recordConfig(
                        rev = store.revision(),
                        store = store.storeKind,
                        port = config.port,
                        persisted = durable,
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
                var listenerDeath: String? = null
                try {
                    while (!stopRequested && startingOrRunning.get() && !socket.isClosed) {
                        val client = socket.accept()
                        activeClientSockets.add(client)
                        runClients.add(client)
                        // Storm instrumentation: the port must be read before the session closes the socket.
                        val remotePort = runCatching { client.port }.getOrDefault(-1)
                        // L5 (round-2 review): the kernel forgets a connection the moment it closes, and the
                        // reject branch below runs after the session closed it - so the owner is sampled here,
                        // on a live socket, at most once per OWNER_EVERY_MS. The reject branch only reports.
                        sampleStormOwner(remotePort)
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
                                        // rc13: the window is the single owner of storm bookkeeping - it
                                        // counts, it names the reasons, and it is thread-safe. rc12 kept
                                        // the reasons in a second mutable map here and recorded into an
                                        // unsynchronized deque, which is the NPE that killed the process
                                        // three times in the owner's 2026-12-27 journal.
                                        rejectWindow.record(summary.rejectReason)
                                        reportStormOwner(remotePort)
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
                                                    showTgShadeLine("TG-прокси активен: 127.0.0.1:${config.port} · отказов за минуту: $lastMinute")
                                                }
                                            }
                                        }
                                    } else if (rejectWindow.takeRestore()) {
                                        liveSinceStorm.set(0)
                                        // The storm is over: a stale count in the shade would lie about now.
                                        mainHandler.post {
                                            showTgShadeLine("TG-прокси активен: 127.0.0.1:${config.port}")
                                        }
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
                    // L1 (round-2 review): the run is over either way, but only a death needs a story. A stop
                    // request or a superseding start owns the shutdown; anything else leaves the app saying
                    // "активен" about a port nobody listens on.
                    if (listenerGoneWithoutStop) {
                        // Called right here, not posted: the cleanup above has already cleared the run token,
                        // so a posted guard would read "superseded" and the death would vanish - the exact
                        // silence this finding is about. Every call below is thread-safe on Android.
                        reportListenerDeath(config.port, listenerDeath ?: "listener closed")
                    }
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
                if (activeRunToken === runToken) {
                    closeSocketsAndResourcesAsync()
                    startingOrRunning.set(false)
                    stopHeartbeat()
                }
                mainHandler.post {
                    // The failure, its notification and the service stop all belong to this run.
                    // A stop or a newer start may have changed ownership while this was queued.
                    if (TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)) {
                        activeRunToken = null
                        sendResult(RESULT_FAILED, config.port, "Не удалось запустить TG-прокси", activeGeneration)
                        releaseShadeForeground()
                        stopSelf()
                    }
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
        true
    }

    private fun closeSocketsAndResourcesAsync() {
        // Loopback ServerSocket.close() performs no network I/O and frees port 1443 immediately
        // so a rapid Stop -> Start never hits BindException (EADDRINUSE).
        val srv = synchronized(runLock) {
            val current = serverSocket
            serverSocket = null
            current
        }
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
        if (generation > 0) latestRequestGeneration = maxOf(latestRequestGeneration, generation)
        val hasActiveRun = activeRunToken != null || startingOrRunning.get()
        when (TgRunLifecycle.stopDecision(
            activeGeneration = activeGeneration,
            incomingGeneration = generation,
            hasActiveRun = hasActiveRun,
            latestRequestGeneration = latestRequestGeneration,
        )) {
            TgRunLifecycle.StopDecision.STALE -> {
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
            TgRunLifecycle.StopDecision.STOP -> Unit
        }
        stopRequested = true
        activeGeneration = generation
        activeRunToken = null
        isActive = false
        startingOrRunning.set(false)
        stopHeartbeat()
        // L7: an explicit stop is the user's decision - nothing to restore on the next open.
        tgRelayIntentFlag().markStopped()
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

    override fun onCreate() {
        super.onCreate()
        serviceAlive = true
        startPending = false
    }

    override fun onDestroy() {
        serviceAlive = false
        startPending = false
        activeRunToken = null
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
     * Storm instrumentation (2026-12-27): name the app that owns a refusing socket, at most once per
     * [TgJournal.OWNER_EVERY_MS]. The 2026-12-27 journal held 57 642 rejects and not one word about who
     * sent them; guessing "a stale Telegram entry" cost the owner a wasted check.
     */
    private fun sampleStormOwner(remotePort: Int) {
        val now = System.currentTimeMillis()
        val last = lastOwnerMs.get()
        // rc13: a refusal is not a sample. If the platform named nobody, try another live socket in
        // two seconds instead of holding the -1 for half a minute.
        val every = if (lastSampleUid >= 0) TgJournal.OWNER_EVERY_MS else OWNER_RETRY_MS
        if (last != 0L && now - last < every) return
        if (!lastOwnerMs.compareAndSet(last, now)) return
        val uid = connectionOwnerUid(remotePort)
        lastSampleUid = uid
        val packages = runCatching { packageManager.getPackagesForUid(uid)?.toList().orEmpty() }
            .getOrDefault(emptyList())
        lastOwnerSample = OwnerSample(uid, packages, remotePort, now)
    }

    /**
     * L5 (round-2 review): reports the sample taken at accept time. A sample older than two beat periods
     * is not evidence about *this* socket any more, and guessing would be worse than saying nothing.
     */
    private fun reportStormOwner(remotePort: Int) {
        // rc13: the *write* is rate-limited too, not only the sample. rc12 wrote one line per
        // rejected socket - 43 654 lines / 3.8 MB in 138 s on the owner's device, which buried the
        // session lines the log exists for. One line per TgRejectWindow.OWNER_EVERY_MS tells the
        // same story: who, how fast, and (via the rollup) why.
        if (!rejectWindow.takeOwnerReport()) return
        val sample = lastOwnerSample ?: return
        if (System.currentTimeMillis() - sample.atMs > TgJournal.OWNER_EVERY_MS * 2) return
        val rate = runCatching { rejectWindow.lastMinute() }.getOrDefault(0)
        val label = TgPeerOwner.label(sample.uid, sample.packages, android.os.Process.myUid())
        journal?.recordRejectOwner(sample.uid, if (sample.uid < 0) listOf(label) else sample.packages, remotePort, rate)
        Log.i(TAG, "TG storm owner: $label sampledPort=${sample.port} port=$remotePort rate=$rate")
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
     * The platform's answer for one loopback 4-tuple; -1 when it refuses or the call is unavailable.
     *
     * rc13: the owner's 2026-12-27 journal held 43 654 owner lines, every one `uid:-1 pkg:"unknown"`,
     * so the instrument named nobody on the very device it was built for. The platform matches a
     * *socket* by its own (local, remote) pair, and a loopback connection has two sockets: ours is
     * `(port, clientPort)`, the client's is `(clientPort, port)`. Asking only the first way round can
     * only ever find our own socket - so both orders are asked now, and the answer that names somebody
     * wins. A refusal is still -1: the logcat line says so instead of pretending.
     */
    private fun connectionOwnerUid(remotePort: Int): Int {
        if (remotePort <= 0) return -1
        val manager = runCatching { getSystemService(ConnectivityManager::class.java) }.getOrNull() ?: return -1
        val port = activeConfig?.port ?: TgRelayConfig.DEFAULT_PORT
        val loopback = java.net.InetAddress.getLoopbackAddress()
        val asServer = java.net.InetSocketAddress(loopback, port)
        val asClient = java.net.InetSocketAddress(loopback, remotePort)
        var refusal = -1
        for ((local, remote) in listOf(asServer to asClient, asClient to asServer)) {
            val uid = runCatching {
                manager.getConnectionOwnerUid(android.system.OsConstants.IPPROTO_TCP, local, remote)
            }.getOrDefault(-1)
            if (uid >= 0) return uid
            refusal = uid
        }
        return refusal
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

        /** rc13: how soon the storm owner is sampled again after a refusal to name anybody. */
        private const val OWNER_RETRY_MS = 2_000L

        const val ACTION_START = "io.github.firstagentdev.byezapret.action.START_TG_RELAY"
        const val ACTION_STOP = "io.github.firstagentdev.byezapret.action.STOP_TG_RELAY"
        const val EXTRA_RECEIVER = "receiver"
        const val EXTRA_CONFIG_JSON = "config_json"
        const val EXTRA_PORT = "port"
        const val EXTRA_GENERATION = "generation"
        const val EXTRA_ACTIVE = "active"
        const val EXTRA_ACTIVE_GENERATION = "active_generation"
        const val EXTRA_ERROR = "error"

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
