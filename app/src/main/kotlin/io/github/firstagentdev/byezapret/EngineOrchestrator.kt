package io.github.firstagentdev.byezapret

// ---------- Render DTO (moved verbatim from DpiController.kt, STEP-I05-2.2) ----------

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

data class DpiUiState(
    val proxyPhase: ProxyUiPhase = ProxyUiPhase.UNKNOWN,
    val proxyError: String? = null,
    val vpnPhase: VpnUiPhase = VpnUiPhase.UNKNOWN,
    val vpnError: String? = null,
    val activeStrategyLabel: String = "",
    val activeArguments: List<String> = emptyList(),
    val activeArgumentsValidated: Boolean = false,
    val validationError: String = "",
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
class EngineOrchestrator(
    private val engineClient: EngineClientPort,
    private val validation: ValidationPort,
    private val exitWait: ExitWaitPort,
    private val runtimeArgs: RuntimeArgsPort,
    private val markers: CascadeMarkersPort,
    private val vpn: VpnCascadePort,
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
    private var terminalObserved: Boolean = false
    private var stopRequested: Boolean = false
    private var pendingStartArgs: List<String> = emptyList()

    // ---------- observers (CT-I05-2.3) ----------

    fun attachListener(listener: (DpiUiState) -> Unit) {
        listeners.add(listener)
        listener(uiState)
    }

    fun detachListener(listener: (DpiUiState) -> Unit) {
        listeners.remove(listener)
    }

    /** Replaces onPresetLoaded (dead DpiController path) — preset/label render state. */
    fun setPreset(label: String, arguments: List<String>, validated: Boolean, warning: String = "") {
        updateUi {
            it.copy(
                activeStrategyLabel = label,
                activeArguments = arguments,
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
        if (markers.isPending()) return false
        if (opState != EngineOpState.IDLE && opState != EngineOpState.FAILED) return false
        if (!startGate.tryBegin("start")) return false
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

    /** SLICE-I05-3 producer (ladder); rejected/ignored until then (D11). */
    fun requestNext(): Boolean = false

    /** Replaces the Activity onResume engine query (MainActivity.kt:1071-1077). */
    fun requestStatusQuery(): Long {
        // Today's `!validationPending` onResume gate: no status query mid start-validation.
        if (opState == EngineOpState.VALIDATING) return statusQueryId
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
        if (requestGeneration != generation) return false
        if (opState != EngineOpState.VALIDATING) return false
        if (!accepted) {
            fail(error ?: "Ошибка валидации стратегии")
            return false
        }
        updateUi { it.copy(activeArguments = pendingStartArgs, activeArgumentsValidated = true) }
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
        }
        when (resultCode) {
            ByedpiEngineService.RESULT_STARTING -> setOpState(EngineOpState.STARTING)
            ByedpiEngineService.RESULT_READY -> {
                startGate.finish()
                setOpState(EngineOpState.READY)
            }
            ByedpiEngineService.RESULT_STOPPING -> setOpState(EngineOpState.STOPPING)
            ByedpiEngineService.RESULT_STOPPED -> {
                terminalObserved = true
                runtimeArgs.clear()
                clearMarkersIfEnginePhase()
                startGate.finish()
                setOpState(EngineOpState.IDLE)
            }
            ByedpiEngineService.RESULT_FAILED -> {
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
        startGate.finish()
        opState = EngineOpState.FAILED
        updateUi {
            it.copy(proxyPhase = ProxyUiPhase.FAILED, proxyError = reason, validationError = reason)
        }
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
    }
}
