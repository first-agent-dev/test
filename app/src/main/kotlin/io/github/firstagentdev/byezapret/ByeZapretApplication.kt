package io.github.firstagentdev.byezapret

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single creation point for the production orchestrator graph (design doc §10 S3,
 * STEP-I05-2.2): installs [AppContainer] only in the main process, seeds `vpnPhase`
 * from [VpnModeService.isActive] and runs the cold-start reconcile (adopt a live
 * engine / resume a persisted stop-cascade). `:engine` and `:validator` processes
 * get the guard-rejected no-op.
 */
class ByeZapretApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val installed = AppContainer.install(
            processName = Application.getProcessName(),
            expectedMainProcess = packageName,
            orchestratorFactory = { buildOrchestrator(this) },
        )
        if (!installed) return
        installTgCrashTrace()
        val orchestrator = AppContainer.orchestrator ?: return
        // D9: vpnPhase init seed from the service-owned isActive hint.
        orchestrator.onVpnPhase(if (VpnModeService.isActive) VpnUiPhase.RUNNING else VpnUiPhase.STOPPED)
        // Cold-start reconcile (CT-I05-2.4): a persisted stop-cascade resumes on its
        // own; otherwise the engine outcome is adopted via the status-query semantics.
        runCatching { orchestrator.coldStart() }
            .onFailure { failure -> Log.w(TAG, "Cold-start reconcile failed", failure) }
    }

    /**
     * F-rc10-1 (owner's test 2026-12-27): the app died three times in eight minutes and left no trace
     * anywhere - no journal line, no file, nothing to distinguish a crash from the system killing the
     * process. This installs the one hook that answers it on the phone, because the owner triages from
     * the phone: a `fatal` line in the same journal file that is already being sent.
     *
     * It never changes behaviour: the platform handler still runs, the process still dies.
     */
    private fun installTgCrashTrace() {
        runCatching {
            TgCrashTrace.install(
                directory = tgJournalDirectory(),
                secrets = { listOfNotNull(tgSecretHex()) },
                sensitiveDomains = { tgCfDomains() },
            )
        }.onFailure { failure -> Log.w(TAG, "TG crash trace not installed", failure) }
    }

    /** The configured proxy secret, for censoring a crash message (INV3). Never logged by itself. */
    private fun tgSecretHex(): String? = runCatching {
        tgConfigJson()?.optString("secretHex")?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** The configured CF front domains, for censoring a crash message (INV3). */
    private fun tgCfDomains(): List<String> = runCatching {
        val array = tgConfigJson()?.optJSONArray("cfDomains") ?: return emptyList()
        List(array.length()) { index -> array.optString(index, "") }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun tgConfigJson(): JSONObject? {
        val raw = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString(TG_CONFIG_JSON_KEY, null) ?: return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    /**
     * F-rc10-1: trim levels climbing before a silent death are the difference between "our thread threw"
     * and "the system decided we were too big". Only pressure levels are written, once per change, so a
     * chatty platform cannot turn this into a log flood.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level !in PRESSURE_TRIM_LEVELS) return
        if (level == lastTrimLevel) return
        lastTrimLevel = level
        runCatching { TgJournal(tgJournalDirectory()).recordTrim(level) }
    }

    @Volatile private var lastTrimLevel: Int = Int.MIN_VALUE

    private fun buildOrchestrator(context: Context): EngineOrchestrator {
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val sessionState = AndroidSessionState(appContext)
        val prefs = appContext.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        // Q61 single combined list: standard pool seed + user additions/edits.
        val combinedUserList = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs))
        // Phase C (CT-I05-6.4): one journal instance — the orchestrator writes, the ladder derives.
        val runJournal = RunJournal(
            SharedPrefsJsonPayloadPersistence(prefs),
            strategyIdOf = { line ->
                combinedUserList.load().firstOrNull { entry -> entry.sourceLine == line }?.id
                    ?: STRATEGY_ID_CUSTOM
            },
        )
        return EngineOrchestrator(
            engineClient = AndroidEngineClient(appContext, mainHandler),
            validation = AndroidValidation(appContext, mainHandler),
            exitWait = AndroidExitWait(appContext, mainHandler),
            runtimeArgs = AndroidRuntimeArgs(appContext),
            markers = AndroidCascadeMarkers(appContext),
            vpn = AndroidVpnCascade(appContext, mainHandler),
            sessionState = sessionState,
            runJournal = runJournal,
            strategyIdProvider = { line ->
                combinedUserList.load().firstOrNull { entry -> entry.sourceLine == line }?.id
                    ?: STRATEGY_ID_CUSTOM
            },
            onSwitchStep = { Log.i("StrategySwitch", it.toString()) },
            dispatchTicketStore = FileDispatchTicketStore(appContext.noBackupFilesDir),
            profileKeyProvider = {
                PoolProfileKey(
                    networkType = currentNetworkType(appContext),
                    activeDomainSetHash = activeScope().activeDomainSetHash,
                    engineRevision = ByedpiEngineClient.REVISION,
                )
            },
            // Production LadderPort (STEP-I05-3.2, CT-I06-6.2): steps over the five
            // strategies [NextShortlist] picks from the combined list, re-read per switch;
            // step-time scope/profile re-checks; requestNext rejects until READY.
            ladder = PoolLadderPort(
                sessionState = sessionState,
                scopeProvider = { activeScope() },
                networkProvider = { currentNetworkType(appContext) },
                journal = runJournal,
                neutralArguments = ByedpiEngineClient.neutralDefaultArguments(),
                engineRevision = ByedpiEngineClient.REVISION,
                entriesProvider = { NextShortlist.pick(combinedUserList.load(), appContext.nextFacts()) },
                proposed = { proposal()?.strategy },
            ),
        )
    }

    private val domainSetStore by lazy {
        DomainSetStore(FileDomainSetPersistence(java.io.File(filesDir, "domain-sets.json")))
    }

    private var lastProposed: String? = null

    /** CT-I07-3.4: what the shade says now and where "Next" goes first. Main thread. */
    internal fun proposal(): Proposal? {
        val proposal = proposalNow()
        val strategy = proposal?.strategy
        val key = strategy?.let { "${proposal.trouble.service} ${it.sourceLine}" }
        if (strategy != null && key != lastProposed) {
            feedbackHistory().proposed(System.currentTimeMillis(), currentNetworkType(this), proposal.trouble.service, strategy)
        }
        lastProposed = key
        return proposal
    }

    private fun proposalNow(): Proposal? {
        val facts = nextFacts()
        if (facts.live.troubles.isEmpty()) return null
        val prefs = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val active = (SharedSessionStateWriter(prefs).read() as? SessionLoadResult.Valid)?.state?.strategyLine ?: return null
        val scope = activeScope()
        val entries = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load()
            .filter { !DpiStrategyLadder.whiteSniConflict(it.sourceLine, scope) }
        return Proposal.of(active, entries, facts)
    }

    /** Active blocked scope: step-time white-SNI re-check + profile hash (CT-I05-3.4). */
    private fun activeScope(): RuntimeScope {
        val selection = domainSelection()
        val compiled = domainSetStore.compile(selection)
        val sessionScope = if (compiled is CompileResult.Compiled) {
            compiled.scope
        } else {
            val fallback = domainSetStore.compile(DomainSetStore.selectionOf(emptyList()))
            check(fallback is CompileResult.Compiled) { "empty domain selection must compile" }
            fallback.scope
        }
        // CT-I05-5.2: while the active strategy owns an inline -H scope, it replaces
        // the session scope for profile keys and the ladder conflict re-check.
        val line = when (
            val read = SharedSessionStateWriter(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)).read()
        ) {
            is SessionLoadResult.Valid -> read.state.strategyLine
            else -> null
        } ?: return sessionScope
        return StrategyScope.effective(sessionScope, line)
    }


    private companion object {
        const val TAG = "ByeZapretApplication"

        /** TRIM_MEMORY_RUNNING_LOW/CRITICAL and TRIM_MEMORY_COMPLETE: the levels an OOM kill follows. */
        val PRESSURE_TRIM_LEVELS = setOf(10, 15, 80)
    }
}

// ---------- Real ports over Android primitives (STEP-I05-2.2 wiring) ----------
// Every port delivers results on the main looper and forwards them to the
// app-scoped orchestrator — the Activity is never in the engine result path.

/** App-scoped engine client: the single ResultReceiver of the `ByedpiEngineClient` path. */
private class AndroidEngineClient(
    private val context: Context,
    handler: Handler,
) : EngineClientPort {
    private val receiver = object : ResultReceiver(handler) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            val queryId = resultData?.takeIf { it.containsKey(ByedpiEngineService.EXTRA_STATUS_QUERY_ID) }
                ?.getLong(ByedpiEngineService.EXTRA_STATUS_QUERY_ID)
            val runId = resultData?.getLong(ByedpiEngineService.EXTRA_RUN_ID, 0L) ?: 0L
            val error = resultData?.getString(ByedpiEngineService.EXTRA_ERROR)
            val dispatchId = resultData?.getString(ByedpiEngineService.EXTRA_DISPATCH_ID)
            val argsDigest = resultData?.getString(ByedpiEngineService.EXTRA_ARGS_DIGEST)
            val stopRequestId = resultData?.takeIf { it.containsKey(ByedpiEngineService.EXTRA_STOP_REQUEST_ID) }
                ?.getLong(ByedpiEngineService.EXTRA_STOP_REQUEST_ID)
            AppContainer.orchestrator?.onEngineResult(resultCode, runId, error, queryId, dispatchId, argsDigest, stopRequestId)
        }
    }

    override fun start(arguments: List<String>) {
        ByedpiEngineClient.start(context, arguments, receiver)
    }

    override fun start(arguments: List<String>, dispatchTicketJson: String?) {
        ByedpiEngineClient.start(context, arguments, receiver, dispatchTicketJson)
    }

    override fun switchTo(arguments: List<String>, dispatchTicketJson: String) {
        ByedpiEngineClient.switchTo(context, arguments, receiver, dispatchTicketJson)
    }

    override fun stop() {
        ByedpiEngineClient.stop(context, receiver)
    }

    override fun stop(requestId: Long) {
        ByedpiEngineClient.stop(context, receiver, requestId)
    }

    override fun queryStatus(queryId: Long) {
        ByedpiEngineClient.queryStatus(context, receiver, queryId)
    }
}

/** Native validation off the main thread (ByedpiValidatorClient.checks for that), result posted back to main. */
private class AndroidValidation(
    private val context: Context,
    private val handler: Handler,
) : ValidationPort {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-orchestrator-validation").apply { isDaemon = true }
    }

    override fun validate(arguments: List<String>, onResult: (accepted: Boolean, error: String?) -> Unit) {
        executor.execute {
            val result = ByedpiValidatorClient.validateArguments(context, arguments, timeoutMs = 8_000)
            handler.post {
                when (result) {
                    is ByedpiValidatorClient.ValidationResult.Accepted -> onResult(true, null)
                    is ByedpiValidatorClient.ValidationResult.Rejected -> onResult(false, result.reason)
                    is ByedpiValidatorClient.ValidationResult.Failed -> onResult(false, result.reason)
                }
            }
        }
    }
}

/** One-shot `:engine` process-exit wait (moved from MainActivity.waitForEngineProcessExit). */
private class AndroidExitWait(
    private val context: Context,
    private val handler: Handler,
) : ExitWaitPort {
    private var generation = 0

    override fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit) {
        val requestGeneration = ++generation
        var attempts = 0
        lateinit var poll: Runnable
        poll = Runnable {
            if (requestGeneration != generation) return@Runnable
            if (!ByedpiEngineClient.isEngineProcessRunning(context)) {
                generation++
                onExited()
            } else if (attempts >= ENGINE_EXIT_WAIT_ATTEMPTS) {
                generation++
                onTimeout()
            } else {
                attempts++
                handler.postDelayed(poll, ENGINE_EXIT_POLL_INTERVAL_MS)
            }
        }
        poll.run()
    }
}

/** Commit-checked runtime-argument persistence (moved from MainActivity.persistRuntimeArguments). */
private class AndroidRuntimeArgs(private val context: Context) : RuntimeArgsPort {
    override fun persist(arguments: List<String>): Boolean {
        val editor = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE).edit()
        if (arguments.isEmpty()) {
            editor.remove(KEY_RUNTIME_ARGUMENTS_JSON)
        } else {
            editor.putString(KEY_RUNTIME_ARGUMENTS_JSON, JSONArray(arguments).toString())
        }
        return editor.commit()
    }

    override fun clear() {
        persist(emptyList())
    }
}

/**
 * Commit-checked persisted stop-cascade markers (moved from MainActivity.stopProxy and
 * friends): PENDING + ENGINE_PHASE + VPN_START_BLOCKED — the exact writes of
 * `MainActivity.kt:884-947`, same error semantics (caller surfaces a false commit).
 */
private class AndroidCascadeMarkers(private val context: Context) : CascadeMarkersPort {
    private fun prefs() = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)

    override fun persistStopMarkers(): Boolean = prefs().edit()
        .putBoolean(KEY_PROXY_STOP_CASCADE_PENDING, true)
        .putBoolean(KEY_PROXY_STOP_ENGINE_PHASE, false)
        .putBoolean(KEY_VPN_START_BLOCKED_BY_STOP, true)
        .commit()

    override fun markEnginePhase(): Boolean = prefs().edit()
        .putBoolean(KEY_PROXY_STOP_ENGINE_PHASE, true)
        .commit()

    override fun clear() {
        prefs().edit()
            .remove(KEY_PROXY_STOP_CASCADE_PENDING)
            .remove(KEY_PROXY_STOP_ENGINE_PHASE)
            .commit()
    }

    override fun isPending(): Boolean = prefs().getBoolean(KEY_PROXY_STOP_CASCADE_PENDING, false)

    override fun isEnginePhase(): Boolean = prefs().getBoolean(KEY_PROXY_STOP_ENGINE_PHASE, false)
}

/**
 * Cascade VPN commands over the per-request `VpnModeService` statics (design §10 S4.1):
 * this port owns its own query id, so a stale query answer is dropped here and user-flow
 * VPN callbacks (Activity receiver) never drive the cascade.
 */
private class AndroidVpnCascade(
    private val context: Context,
    handler: Handler,
) : VpnCascadePort {
    private var lastQueryId = 0L
    private val receiver = object : ResultReceiver(handler) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            val queryId = resultData?.takeIf { it.containsKey(VpnModeService.EXTRA_STATUS_QUERY_ID) }
                ?.getLong(VpnModeService.EXTRA_STATUS_QUERY_ID)
            if (queryId != null && queryId != lastQueryId) return
            AppContainer.orchestrator?.onVpnCascadeResult(resultCode)
        }
    }

    override fun queryStatus() {
        lastQueryId++
        VpnModeService.queryStatus(context, receiver, lastQueryId)
    }

    override fun stop() {
        VpnModeService.stop(context, receiver)
    }
}

private const val ENGINE_EXIT_POLL_INTERVAL_MS = 50L
private const val ENGINE_EXIT_WAIT_ATTEMPTS = 60

/**
 * Underlying (non-VPN) transports → profile network type (STEP-I05-3.2): the VPN
 * transport itself never classifies — the profile key tracks what carries the traffic.
 */
internal fun currentNetworkType(context: Context): NetworkType {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
        ?: return NetworkType.OTHER
    val transports = mutableListOf<String>()
    // allNetworks is deprecated (API 31, racy snapshot advisory); synchronous profile
    // classification cannot use the callback API without changing semantics.
    @Suppress("DEPRECATION")
    val allNetworks = connectivity.allNetworks
    for (network in allNetworks) {
        val capabilities = connectivity.getNetworkCapabilities(network) ?: continue
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transports += "wifi"
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transports += "cellular"
    }
    return NetworkType.classify(transports)
}

/** Shared SessionStateStore reader/writer over CONFIG_PREFS (promote-on-READY path). */
private class AndroidSessionState(private val context: Context) : SessionStatePort {
    private fun writer() = SharedSessionStateWriter(
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE),
    )

    override fun current(): SessionState? = when (val result = writer().read()) {
        is SessionLoadResult.Valid -> result.state
        else -> null
    }

    override fun persist(state: SessionState): Boolean = writer().write(state)
}
