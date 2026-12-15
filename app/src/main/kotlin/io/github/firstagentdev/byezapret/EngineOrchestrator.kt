package io.github.firstagentdev.byezapret

import android.util.Log

// ---------- Render DTO (moved verbatim from DpiController.kt, STEP-I05-2.2) ----------

private const val TAG = "ByedpiEngineOrchestrator"

enum class ProxyUiPhase {
    UNKNOWN,
    STOPPED,
    VALIDATING,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

enum class VpnUiPhase {
    UNKNOWN,
    STOPPED,
    CONSENT_PENDING,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

/**
 * SLICE-I05-6 (CT-I05-6.2): the one value every strategy view derives from — line, label
 * and argv are written together by a single commit site; partial writes are a contract
 * violation (tests pin the whole triple). Exception: pre-promote validation refreshes
 * argv only (review F3) — no consumer reads arguments before promote.
 */
data class ActiveStrategy(
    val line: String? = null,
    val label: String = "",
    val arguments: List<String> = emptyList(),
)

data class DpiUiState(
    val proxyPhase: ProxyUiPhase = ProxyUiPhase.UNKNOWN,
    val proxyError: String? = null,
    val vpnPhase: VpnUiPhase = VpnUiPhase.UNKNOWN,
    val vpnError: String? = null,
    /** Atomic active-strategy triple (CT-I05-6.2): never split into independent fields. */
    // First-run defense (E357): before any setPreset a start must validate the
    // neutral argv (pre-slice field default), never an empty list the validator rejects.
    val activeStrategy: ActiveStrategy = ActiveStrategy(arguments = ByedpiEngineClient.neutralDefaultArguments()),
    val activeArgumentsValidated: Boolean = false,
    val validationError: String = "",
    /** State-derived expected-gap window (CT-I05-3.2): true while a switch holds the guard. */
    val expectedGapOpen: Boolean = false,
    /**
     * sessionRunId := the engine runId (CT-I05-3.3) — sticky-state SSOT for the
     * shade/in-app feedback entry points (STEP-I05-3.2); shade intents rendered
     * for another runId are dropped as stale.
     */
    val activeRunId: Long = 0,
) {
}

/**
 * Engine-operation ports (CT-I05-2.1): every Android-touching capability sits behind
 * one of these interfaces so [EngineOrchestrator] stays pure Kotlin and JVM-testable
 * with synchronous fakes. Sequences are callback-driven — no Handler, no polling
 * loops, no Context, no SharedPreferences inside the orchestrator.
 */
interface EngineClientPort {
    fun start(arguments: List<String>)
    fun stop()
    fun queryStatus(queryId: Long)
}

interface ValidationPort {
    /** Async validation; [onResult] must be invoked exactly once. */
    fun validate(arguments: List<String>, onResult: (accepted: Boolean, error: String?) -> Unit)
}

interface ExitWaitPort {
    /** Waits for the one-shot `:engine` process to exit; invokes exactly one callback. */
    fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit)
}

interface RuntimeArgsPort {
    fun persist(arguments: List<String>): Boolean
    fun clear()
}

interface CascadeMarkersPort {
    /** Persists KEY_PROXY_STOP_CASCADE_PENDING + KEY_VPN_START_BLOCKED_BY_STOP (commit-checked). */
    fun persistStopMarkers(): Boolean
    /** Persists KEY_PROXY_STOP_ENGINE_PHASE (commit-checked). */
    fun markEnginePhase(): Boolean
    fun clear()
    fun isPending(): Boolean
    fun isEnginePhase(): Boolean
}

interface VpnCascadePort {
    fun queryStatus()
    fun stop()
}

/** One switch candidate produced by the ladder at step time (CT-I05-3.2). */
data class SwitchTarget(
    val arguments: List<String>,
    val label: String,
    val state: SessionState,
)

/**
 * Next-step producer for «Следующая стратегия» (CT-I05-3.1/3.2). The real
 * Android impl (pool store + white-SNI conflict skip + profile cursor) wires
 * in STEP-I05-3.2; until then the orchestrator runs with a null-returning
 * default and every requestNext is rejected with a visible notice.
 */
interface LadderPort {
    /**
     * Next target excluding [excluded] lines (validation rejects / step-time
     * conflicts already tried this step); null = no usable candidate left.
     */
    fun nextTarget(excluded: List<String>): SwitchTarget?

}

/** Shared SessionStateStore writer seam (promote-on-READY + UI import use one path). */
interface SessionStatePort {
    fun current(): SessionState?

    fun persist(state: SessionState): Boolean
}

internal object NoopLadderPort : LadderPort {
    override fun nextTarget(excluded: List<String>): SwitchTarget? = null
}

internal object NoopSessionStatePort : SessionStatePort {
    override fun current(): SessionState? = null
    override fun persist(state: SessionState): Boolean = true
}

/** Internal engine-operation states — the transition table is the CT-I05-2.1 test oracle. */
enum class EngineOpState {
    IDLE,
    VALIDATING,
    AWAITING_VPN_TERMINAL,
    AWAITING_EXIT,
    PERSISTING,
    STARTING,
    READY,
    STOPPING,
    FAILED,
    RESUMING_CASCADE,
}

/**
 * Single owner of all engine operations (SLICE-I05-2, design doc §4/§10).
 *
 * - Single client of the engine: owns the one result path (callers forward results
 *   via [onEngineResult] / [onVpnCascadeResult] — wiring supplies the receivers).
 * - Single-flight start admission via [LatestOnly]; a second start is rejected (Busy),
 *   never queued. Stop is always admitted (it is the recovery action today).
 * - Sticky [DpiUiState] with replay for observers (MainActivity render, VpnModeService
 *   notification + guard window); the orchestrator state is the render SSOT.
 *
 * Threading: ingress functions are main-thread-only by contract (unchanged from the
 * pre-refactor serialization point — main looper with an executor hop-back for
 * validation). This class is single-threaded by contract; JVM tests assert transitions
 * and guards only, never Looper behavior.
 */
class EngineOrchestrator internal constructor(
    private val engineClient: EngineClientPort,
    private val validation: ValidationPort,
    private val exitWait: ExitWaitPort,
    private val runtimeArgs: RuntimeArgsPort,
    private val markers: CascadeMarkersPort,
    private val vpn: VpnCascadePort,
    private val ladder: LadderPort = NoopLadderPort,
    private val sessionState: SessionStatePort = NoopSessionStatePort,
    private val runJournal: RunJournal? = null,
    private val profileKeyProvider: (() -> PoolProfileKey)? = null,
) {
    private val listeners = LinkedHashSet<(DpiUiState) -> Unit>()
    private val startGate = LatestOnly()

    var opState: EngineOpState = EngineOpState.IDLE
        private set

    var uiState: DpiUiState = DpiUiState(proxyPhase = ProxyUiPhase.STOPPED)
        private set

    // Moved from MainActivity's engine flag cluster (STEP-I05-2.2 move list).
    private var generation: Int = 0
    private var statusQueryId: Long = 0
    private var activeRunId: Long = 0
    // CT-I05-6.4: engine-start stamp for the RunJournal entry of the run.
    private var runStartedAt: Long = 0L
    // Review F2: profile sampled at engine start (the run's profile, not the terminal's).
    private var runProfileKey: PoolProfileKey? = null
    private var terminalObserved: Boolean = false
    private var stopRequested: Boolean = false
    private var pendingStartArgs: List<String> = emptyList()

    // SWITCHING_STRATEGY single-flight operation state (CT-I05-3.2, STEP-I05-3.1(d)).
    private var switchActive = false
    private var switchStopDispatched = false
    private var switchPromoted = false
    private var switchRollingBack = false
    private var switchTarget: SwitchTarget? = null
    private var switchExcluded: List<String> = emptyList()
    private var switchAttempts = 0
    private var switchPreviousArgs: List<String> = emptyList()
    private var switchPreviousState: SessionState? = null
    private var switchPreviousLabel: String = ""

    // ---------- observers (CT-I05-2.3) ----------

    fun attachListener(listener: (DpiUiState) -> Unit) {
        listeners.add(listener)
        listener(uiState)
    }

    fun detachListener(listener: (DpiUiState) -> Unit) {
        listeners.remove(listener)
    }

    /** Replaces onPresetLoaded (dead DpiController path) — atomic triple replace (CT-I05-6.2). */
    fun setPreset(strategy: ActiveStrategy, validated: Boolean, warning: String = "") {
        updateUi {
            it.copy(
                activeStrategy = strategy,
                activeArgumentsValidated = validated,
                validationError = warning,
            )
        }
    }

    /** Published by VpnModeService (init seed from isActive + transitions). */
    fun onVpnPhase(phase: VpnUiPhase) {
        updateUi { it.copy(vpnPhase = phase) }
    }

    // ---------- requests (forwarded by UI / shade) ----------

    /**
     * Admits a start operation. Returns false only when another engine operation is
     * in flight (typed Busy — never queued); a synchronous validation rejection
     * completes as FAILED inside the call and still returns true (it was admitted).
     */
    fun requestStart(arguments: List<String>, preValidated: Boolean = false): Boolean {
        // Today's startProxy gate: a persisted stop-cascade in flight rejects a start
        // (isProxyStopCascadePending) — the Activity keeps only its preset-import gate.
        if (markers.isPending()) {
            Log.w(TAG, "start rejected: stop-cascade marker pending (enginePhase=${markers.isEnginePhase()})")
            return false
        }
        if (opState != EngineOpState.IDLE && opState != EngineOpState.FAILED) {
            Log.w(TAG, "start rejected: busy opState=$opState")
            return false
        }
        if (!startGate.tryBegin("start")) {
            Log.w(TAG, "start rejected: startGate busy opState=$opState")
            return false
        }
        Log.i(TAG, "start admitted preValidated=$preValidated opState=$opState")
        generation++
        statusQueryId++ // invalidate in-flight status queries (today's engineStatusQueryId++ in startProxy)
        pendingStartArgs = arguments
        updateUi { it.copy(proxyError = null, validationError = "") }
        if (preValidated) {
            beginExitWait(generation)
        } else {
            setOpState(EngineOpState.VALIDATING)
            val requestGeneration = generation
            validation.validate(arguments) { accepted, error ->
                onValidationResult(requestGeneration, accepted, error)
            }
        }
        return true
    }

    /**
     * Runs the full persisted proxy stop-cascade: markers → VPN query → (VPN up ?
     * request stop and wait for terminal) → engine stop → clear on engine terminal.
     * Returns false when the cascade cannot be dispatched (commit-checked marker write
     * or VPN query failure — visible error either way); true = admitted.
     */
    fun requestStop(): Boolean {
        if (switchActive) clearSwitchState() // cancel any switch: window closes immediately
        generation++ // cancels an in-flight start/validation (today's startGeneration++)
        startGate.finish()
        stopRequested = true
        if (!markers.isPending() && !markers.persistStopMarkers()) {
            fail("Не удалось сохранить ожидающую остановку VPN")
            return false
        }
        setOpState(EngineOpState.AWAITING_VPN_TERMINAL)
        try {
            vpn.queryStatus()
        } catch (failure: RuntimeException) {
            fail(failure.message ?: "Не удалось проверить состояние VPN; повторите остановку Proxy")
            return false
        }
        return true
    }

    /**
     * SWITCHING_STRATEGY (CT-I05-3.2): validate → engine-only stop → await process
     * exit → persist target args → start → promote SessionState on RESULT_READY for
     * the target runId. Single-flight via [startGate] ("switch"); admission only
     * from READY with no pending cascade. Invalid/conflicting candidates are skipped
     * with a visible notice (bounded); F-01 terminals roll back to last-good.
     */
    fun requestNext(): Boolean {
        if (markers.isPending()) return false
        if (opState != EngineOpState.READY) return false
        if (!startGate.tryBegin("switch")) return false
        generation++
        statusQueryId++
        switchActive = true
        switchStopDispatched = false
        switchPromoted = false
        switchRollingBack = false
        switchTarget = null
        switchExcluded = emptyList()
        switchAttempts = 0
        switchPreviousArgs = pendingStartArgs
        switchPreviousState = sessionState.current()
        switchPreviousLabel = uiState.activeStrategy.label
        updateUi { it.copy(proxyError = null, validationError = "", expectedGapOpen = false) }
        advanceSwitch()
        return true
    }

    /** Replaces the Activity onResume engine query (MainActivity.kt:1071-1077). */
    fun requestStatusQuery(): Long {
        // Today's `!validationPending` onResume gate: no status query mid start-validation.
        if (opState == EngineOpState.VALIDATING) {
            Log.w(TAG, "status query skipped: opState=VALIDATING gen=$generation (absorbing state?)")
            return statusQueryId
        }
        val queryId = ++statusQueryId
        engineClient.queryStatus(queryId)
        return queryId
    }

    /**
     * Cold start (CT-I05-2.4): pending cascade markers → RESUMING_CASCADE + VPN query;
     * otherwise adopt via queryStatus semantics (alive → service phase, dead → store outcome).
     */
    fun coldStart() {
        if (markers.isPending()) {
            setOpState(EngineOpState.RESUMING_CASCADE)
            try {
                vpn.queryStatus()
            } catch (failure: RuntimeException) {
                fail(failure.message ?: "Не удалось проверить состояние VPN; повторите остановку Proxy")
            }
        } else {
            requestStatusQuery()
        }
    }

    // ---------- results (wiring forwards receivers here) ----------

    /** Result of an in-flight validation; stale generations are rejected. */
    fun onValidationResult(requestGeneration: Int, accepted: Boolean, error: String?): Boolean {
        if (requestGeneration != generation) {
            Log.w(TAG, "validation dropped: stale generation req=$requestGeneration current=$generation opState=$opState")
            return false
        }
        if (opState != EngineOpState.VALIDATING) {
            Log.w(TAG, "validation dropped: opState=$opState (expected VALIDATING)")
            return false
        }
        Log.i(TAG, "validation accepted=$accepted gen=$requestGeneration")
        if (!accepted) {
            fail(error ?: "Ошибка валидации стратегии")
            return false
        }
        // CT-I05-6.2 exception (review F3): the validation window refreshes argv only —
        // nothing reads arguments before promote; line/label stay untouched.
        updateUi { it.copy(activeStrategy = it.activeStrategy.copy(arguments = pendingStartArgs), activeArgumentsValidated = true) }
        beginExitWait(requestGeneration)
        return true
    }

    /**
     * VPN status/stop result for the cascade. Consumed only while the cascade awaits
     * a VPN terminal (state-derived guard — late/duplicate signals are rejected).
     */
    fun onVpnCascadeResult(resultCode: Int): Boolean {
        if (opState != EngineOpState.AWAITING_VPN_TERMINAL && opState != EngineOpState.RESUMING_CASCADE) {
            return false
        }
        val signal = when (resultCode) {
            VpnModeService.RESULT_READY -> VpnCascadeSignal.READY
            VpnModeService.RESULT_STARTING -> VpnCascadeSignal.STARTING
            VpnModeService.RESULT_STOPPING -> VpnCascadeSignal.STOPPING
            VpnModeService.RESULT_STOPPED -> VpnCascadeSignal.STOPPED
            VpnModeService.RESULT_FAILED -> VpnCascadeSignal.FAILED
            else -> return false
        }
        return when (proxyCascadeAction(signal)) {
            ProxyCascadeAction.REQUEST_VPN_STOP -> {
                try {
                    vpn.stop()
                } catch (failure: RuntimeException) {
                    fail(failure.message ?: "Не удалось запросить остановку VPN; повторите остановку Proxy")
                    return false
                }
                true
            }
            ProxyCascadeAction.WAIT_FOR_VPN -> true
            ProxyCascadeAction.STOP_PROXY -> { dispatchEngineStop(); true }
        }
    }

    /**
     * Engine service result. Guards: stale queryId dropped; STARTING/RUNNING never
     * overwrites an active stop domain; [shouldApplyEngineCallback] runId discipline
     * reused unchanged (EngineStopTransition.kt:11).
     */
    fun onEngineResult(resultCode: Int, runId: Long, error: String? = null, queryId: Long? = null): Boolean {
        if (queryId != null && queryId != statusQueryId) return false
        val callbackState = when (resultCode) {
            ByedpiEngineService.RESULT_STARTING -> EngineLifecycleState.STARTING
            ByedpiEngineService.RESULT_READY -> EngineLifecycleState.READY
            ByedpiEngineService.RESULT_STOPPING -> EngineLifecycleState.STOPPING
            ByedpiEngineService.RESULT_STOPPED, ByedpiEngineService.RESULT_FAILED -> EngineLifecycleState.TERMINAL
            else -> return false
        }
        if (opState in STOP_DOMAIN && callbackState in setOf(EngineLifecycleState.STARTING, EngineLifecycleState.READY)) {
            return false
        }
        if (!shouldApplyEngineCallback(activeRunId, terminalObserved, stopRequested, runId, callbackState)) {
            return false
        }
        if (runId > activeRunId) {
            activeRunId = runId
            terminalObserved = false
            stopRequested = false
            updateUi { it.copy(activeRunId = runId) }
        }
        when (resultCode) {
            ByedpiEngineService.RESULT_STARTING -> setOpState(EngineOpState.STARTING)
            ByedpiEngineService.RESULT_READY -> {
                when {
                    switchActive && switchRollingBack -> completeRollback()
                    switchActive && !switchPromoted && switchTarget != null -> promoteSwitch()
                }
                startGate.finish()
                setOpState(EngineOpState.READY)
                if (queryId == null) journalTerminal(RunResult.READY, uiState.activeStrategy.line)
            }
            ByedpiEngineService.RESULT_STOPPING -> setOpState(EngineOpState.STOPPING)
            ByedpiEngineService.RESULT_STOPPED -> {
                if (queryId == null) journalTerminal(RunResult.STOPPED, uiState.activeStrategy.line)
                if (switchActive && !switchRollingBack) {
                    when {
                        // F-01 / matrix (6): terminal after READY while the switch is ACTIVE.
                        switchPromoted -> {
                            terminalObserved = true
                            beginRollback("Переключение прервано: движок остановился после готовности")
                            return true
                        }
                        // Switch stop terminal continues into exit-wait → persist → start.
                        switchStopDispatched -> {
                            terminalObserved = true
                            runtimeArgs.clear()
                            clearMarkersIfEnginePhase()
                            beginSwitchExitWait()
                            return true
                        }
                        else -> {
                            terminalObserved = true
                            beginRollback("Переключение прервано: движок остановился во время подготовки")
                            return true
                        }
                    }
                }
                terminalObserved = true
                runtimeArgs.clear()
                clearMarkersIfEnginePhase()
                startGate.finish()
                setOpState(EngineOpState.IDLE)
            }
            ByedpiEngineService.RESULT_FAILED -> {
                if (queryId == null) journalTerminal(RunResult.FAILED, attemptedLine())
                if (switchActive && switchRollingBack) {
                    // The bounded rollback restart also failed: engine down is final.
                    clearSwitchState()
                } else if (switchActive) {
                    terminalObserved = true
                    beginRollback(
                        error?.let { reason -> "Переключение не удалось: $reason" }
                            ?: "Переключение не удалось",
                    )
                    return true
                }
                terminalObserved = true
                runtimeArgs.clear()
                clearMarkersIfEnginePhase()
                startGate.finish()
                opState = EngineOpState.FAILED
                updateUi { current ->
                    if (error != null) current.copy(proxyPhase = ProxyUiPhase.FAILED, validationError = error)
                    else current.copy(proxyPhase = ProxyUiPhase.FAILED)
                }
            }
        }
        return true
    }

    // ---------- internals ----------

    private fun beginExitWait(requestGeneration: Int) {
        setOpState(EngineOpState.AWAITING_EXIT)
        exitWait.awaitExit(
            onExited = {
                if (requestGeneration != generation) return@awaitExit
                persistAndStart()
            },
            onTimeout = {
                if (requestGeneration == generation) {
                    fail("Изолированный процесс ByeDPI не завершился перед повторным запуском")
                }
            },
        )
    }

    private fun persistAndStart() {
        setOpState(EngineOpState.PERSISTING)
        if (!runtimeArgs.persist(pendingStartArgs)) {
            fail("Не удалось сохранить аргументы запуска ByeDPI")
            return
        }
        statusQueryId++ // invalidate in-flight status queries (today's engineStatusQueryId++)
        runStartedAt = System.currentTimeMillis()
        runProfileKey = profileKeyProvider?.invoke()
        try {
            engineClient.start(pendingStartArgs)
        } catch (failure: RuntimeException) {
            runtimeArgs.clear()
            fail(failure.message ?: "Не удалось запросить запуск ByeDPI")
            return
        }
        setOpState(EngineOpState.STARTING)
    }

    private fun dispatchEngineStop() {
        if (!markers.markEnginePhase()) {
            fail("VPN остановлен, но состояние каскада не сохранено; повторите остановку Proxy")
            return
        }
        statusQueryId++
        try {
            engineClient.stop()
        } catch (failure: RuntimeException) {
            fail(failure.message ?: "Не удалось запросить остановку Proxy; повторите действие")
            return
        }
        setOpState(EngineOpState.STOPPING)
    }

    private fun clearMarkersIfEnginePhase() {
        if (markers.isPending() && markers.isEnginePhase()) markers.clear()
    }

    private fun fail(reason: String) {
        if (switchActive) clearSwitchState()
        startGate.finish()
        opState = EngineOpState.FAILED
        updateUi {
            it.copy(proxyPhase = ProxyUiPhase.FAILED, proxyError = reason, validationError = reason)
        }
    }

    // ---------- SWITCHING_STRATEGY (CT-I05-3.2, STEP-I05-3.1(d)) ----------

    private fun advanceSwitch() {
        if (switchAttempts >= MAX_SWITCH_ATTEMPTS) {
            abortSwitch("Не удалось подобрать рабочую стратегию: проверенные кандидаты исчерпаны")
            return
        }
        val target = ladder.nextTarget(switchExcluded)
        if (target == null) {
            abortSwitch("Нет доступной стратегии для переключения")
            return
        }
        switchAttempts++
        switchTarget = target
        setOpState(EngineOpState.VALIDATING)
        val requestGeneration = generation
        validation.validate(target.arguments) { accepted, error ->
            onSwitchValidationResult(requestGeneration, target, accepted, error)
        }
    }

    private fun onSwitchValidationResult(
        requestGeneration: Int,
        target: SwitchTarget,
        accepted: Boolean,
        error: String?,
    ): Boolean {
        if (requestGeneration != generation) return false
        if (!switchActive || switchPromoted || switchRollingBack) return false
        if (opState != EngineOpState.VALIDATING) return false
        if (switchTarget !== target) return false
        if (!accepted) {
            // Step-time skip (CT-I05-3.2): record the reject, notice, try the next candidate.
            switchExcluded = switchExcluded + target.state.strategyLine
            updateUi {
                it.copy(
                    validationError = "Стратегия «${target.label}» отклонена: " +
                        "${error ?: "ошибка валидации"} — пробую следующую",
                )
            }
            advanceSwitch()
            return false
        }
        // The guard window opens BEFORE the engine stop (state-derived edge).
        updateUi { it.copy(expectedGapOpen = true) }
        switchStopDispatched = true
        statusQueryId++
        try {
            engineClient.stop()
        } catch (failure: RuntimeException) {
            abortSwitch(failure.message ?: "Не удалось запросить остановку ByeDPI для переключения")
            return false
        }
        setOpState(EngineOpState.STOPPING)
        return true
    }

    /** Validation-phase abort: the old strategy is still running — back to READY with a notice. */
    private fun abortSwitch(reason: String) {
        clearSwitchState()
        startGate.finish()
        setOpState(EngineOpState.READY)
        updateUi { it.copy(proxyError = reason, validationError = reason) }
    }

    private fun clearSwitchState() {
        switchActive = false
        switchStopDispatched = false
        switchPromoted = false
        switchRollingBack = false
        switchTarget = null
        switchExcluded = emptyList()
        switchAttempts = 0
        updateUi { it.copy(expectedGapOpen = false) }
    }

    private fun beginSwitchExitWait() {
        setOpState(EngineOpState.AWAITING_EXIT)
        val requestGeneration = generation
        exitWait.awaitExit(
            onExited = {
                if (requestGeneration != generation || !switchActive ||
                    switchPromoted || switchRollingBack
                ) {
                    return@awaitExit
                }
                persistAndStartSwitch()
            },
            onTimeout = {
                if (requestGeneration == generation && switchActive &&
                    !switchPromoted && !switchRollingBack
                ) {
                    beginRollback("Изолированный процесс ByeDPI не завершился перед переключением")
                }
            },
        )
    }

    private fun persistAndStartSwitch() {
        val target = switchTarget
        if (target == null) {
            beginRollback("Целевая стратегия потеряна")
            return
        }
        setOpState(EngineOpState.PERSISTING)
        if (!runtimeArgs.persist(target.arguments)) {
            beginRollback("Не удалось сохранить аргументы переключения")
            return
        }
        statusQueryId++
        runStartedAt = System.currentTimeMillis()
        runProfileKey = profileKeyProvider?.invoke()
        try {
            engineClient.start(target.arguments)
        } catch (failure: RuntimeException) {
            beginRollback(failure.message ?: "Не удалось запустить целевую стратегию")
            return
        }
        pendingStartArgs = target.arguments
        setOpState(EngineOpState.STARTING)
    }

    /** Promote-on-RESULT_READY: the new SessionState becomes current (position now derives from the RunJournal, CT-I05-6.4). */
    private fun promoteSwitch() {
        val target = switchTarget ?: return
        val statePersisted = sessionState.persist(target.state)
        switchPromoted = true
        updateUi {
            it.copy(
                activeStrategy = ActiveStrategy(
                    line = target.state.strategyLine,
                    label = target.label,
                    arguments = target.arguments,
                ),
                activeArgumentsValidated = true,
                expectedGapOpen = false,
                proxyError = null,
                validationError = if (statePersisted) {
                    ""
                } else {
                    "Стратегия запущена, но состояние не удалось сохранить"
                },
            )
        }
    }

    /** CT-I05-6.4: single-writer append of an accepted engine terminal to the RunJournal. */
    private fun journalTerminal(result: RunResult, line: String?) {
        val journal = runJournal ?: return
        val profile = runProfileKey ?: return
        if (line == null) return
        val ok = runCatching {
            journal.record(
                runId = activeRunId,
                line = line,
                profileKey = profile,
                startedAt = runStartedAt,
                result = result,
            )
        }.getOrDefault(false)
        if (!ok && result == RunResult.READY) {
            updateUi { it.copy(validationError = "Стратегия запущена, но журнал запуска не удалось сохранить") }
        }
    }

    /** Line of the run being reported: a pre-promote switch failure ran the TARGET. */
    private fun attemptedLine(): String? =
        (if (switchActive && !switchPromoted && !switchRollingBack) {
            switchTarget?.state?.strategyLine
        } else {
            null
        }) ?: uiState.activeStrategy.line

    /**
     * F-01 rollback: persist the outcome (previous SessionState restored), restart
     * the previous materialized argv exactly once; a second failure ends engine-down.
     * The window stays open across the rollback restart and closes with the switch.
     */
    private fun beginRollback(reason: String) {
        if (switchRollingBack) return
        if (switchPreviousArgs.isEmpty()) {
            finalSwitchFailure("$reason; нет прошлой стратегии для отката")
            return
        }
        switchRollingBack = true
        val previousState = switchPreviousState
        if (previousState != null) sessionState.persist(previousState)
        // CT-I05-6.2 (bug C3): publish the previous triple NOW — the async exit-wait
        // window must never keep displaying the target strategy.
        updateUi {
            it.copy(
                activeStrategy = ActiveStrategy(
                    line = previousState?.strategyLine,
                    label = switchPreviousLabel,
                    arguments = switchPreviousArgs,
                ),
                proxyError = reason,
                validationError = reason,
            )
        }
        setOpState(EngineOpState.AWAITING_EXIT)
        val requestGeneration = generation
        val previousArgs = switchPreviousArgs
        exitWait.awaitExit(
            onExited = {
                if (requestGeneration != generation || !switchActive || !switchRollingBack) {
                    return@awaitExit
                }
                rollbackPersistAndStart(previousArgs)
            },
            onTimeout = {
                if (requestGeneration == generation && switchActive && switchRollingBack) {
                    finalSwitchFailure("Изолированный процесс ByeDPI не завершился перед откатом")
                }
            },
        )
    }

    private fun rollbackPersistAndStart(previousArgs: List<String>) {
        setOpState(EngineOpState.PERSISTING)
        if (!runtimeArgs.persist(previousArgs)) {
            finalSwitchFailure("Не удалось восстановить аргументы прошлой стратегии")
            return
        }
        statusQueryId++
        runStartedAt = System.currentTimeMillis()
        runProfileKey = profileKeyProvider?.invoke()
        try {
            engineClient.start(previousArgs)
        } catch (failure: RuntimeException) {
            finalSwitchFailure(failure.message ?: "Не удалось перезапустить прошлую стратегию")
            return
        }
        pendingStartArgs = previousArgs
        setOpState(EngineOpState.STARTING)
    }

    private fun completeRollback() {
        val previousArgs = switchPreviousArgs
        val previousLabel = switchPreviousLabel
        val previousLine = switchPreviousState?.strategyLine
        clearSwitchState()
        updateUi {
            it.copy(
                activeStrategy = ActiveStrategy(
                    line = previousLine,
                    label = previousLabel,
                    arguments = previousArgs,
                ),
                activeArgumentsValidated = true,
                proxyError = it.proxyError ?: "Переключение не удалось; восстановлена прошлая стратегия",
            )
        }
    }

    private fun finalSwitchFailure(reason: String) {
        clearSwitchState()
        fail(reason)
    }

    private fun setOpState(next: EngineOpState) {
        opState = next
        updateUi { it.copy(proxyPhase = renderPhase(next)) }
    }

    private fun renderPhase(state: EngineOpState): ProxyUiPhase = when (state) {
        EngineOpState.IDLE -> ProxyUiPhase.STOPPED
        EngineOpState.VALIDATING -> ProxyUiPhase.VALIDATING
        EngineOpState.AWAITING_VPN_TERMINAL,
        EngineOpState.RESUMING_CASCADE,
        EngineOpState.STOPPING -> ProxyUiPhase.STOPPING
        // Start-flow phases: today's exit-wait/persist rendered «Запуск ByeDPI…»
        // (D56 — STOPPING here flashed «Остановка» on every start).
        EngineOpState.AWAITING_EXIT,
        EngineOpState.PERSISTING,
        EngineOpState.STARTING -> ProxyUiPhase.STARTING
        EngineOpState.READY -> ProxyUiPhase.RUNNING
        EngineOpState.FAILED -> ProxyUiPhase.FAILED
    }

    private fun updateUi(transform: (DpiUiState) -> DpiUiState) {
        val next = transform(uiState)
        if (next == uiState) return
        uiState = next
        for (listener in listeners.toList()) listener(next)
    }

    private companion object {
        val STOP_DOMAIN = setOf(
            EngineOpState.STOPPING,
            EngineOpState.AWAITING_VPN_TERMINAL,
            EngineOpState.RESUMING_CASCADE,
        )

        /** Defensive bound for the skip loop; the ladder itself returns null when exhausted. */
        const val MAX_SWITCH_ATTEMPTS = 64
    }
}
