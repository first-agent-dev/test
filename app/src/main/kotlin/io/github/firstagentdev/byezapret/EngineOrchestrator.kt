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
    val activeStrategy: ActiveStrategy = ActiveStrategy(arguments = EngineDefaults.neutralArguments()),
    val activeArgumentsValidated: Boolean = false,
    /**
     * Q67 projection SSOT (feedback #3): the hostlist of the selected configuration —
     * staged or committed. Renderers must read THIS, never re-read persisted state on
     * their own (that side channel can disagree with the owner mid-transition).
     */
    val selectedHostlistDomains: List<String>? = null,
    val validationError: String = "",
    /** State-derived expected-gap window (CT-I05-3.2): true while a switch holds the guard. */
    val expectedGapOpen: Boolean = false,
    /**
     * sessionRunId := the engine runId (CT-I05-3.3) — sticky-state SSOT for the
     * shade/in-app feedback entry points (STEP-I05-3.2); shade intents rendered
     * for another runId are dropped as stale.
     */
    val activeRunId: Long = 0,
    /**
     * CT-I06-1.4/1.5: stable run attribution (committed READY + matching dispatch
     * receipt only) and its honest status. `activeStrategy` stays the selectedConfig.
     */
    val stableRunId: Long? = null,
    val stableConfigToken: String? = null,
    val attributionStatus: AttributionStatus = AttributionStatus.NONE,
    /** True while a start/switch/rollback transition is in flight (vote guard input). */
    val pendingTransition: Boolean = false,
    /** Last shade Next admission result; sticky until a newer result or owner transition. */
    val nextActionAdmission: NextAdmission? = null,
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

    /**
     * CT-I06-1.4: start with the pre-dispatch ticket. The default delegates to the
     * legacy single-argument start so existing fakes keep compiling; the production
     * client overrides it to carry `dispatchId + argsDigest` to `:engine`.
     */
    fun start(arguments: List<String>, dispatchTicketJson: String?) {
        start(arguments)
    }

    fun stop()

    /**
     * INV7 callback lifecycle: an explicit stop carries the request id the service
     * echoes in every acknowledgement, so the Stop caller always receives a fresh
     * acknowledgement correlated by request identity — even from a fresh/isolated
     * service process that cannot echo run/dispatch identity. Default delegates to
     * [stop] so existing fakes keep compiling.
     */
    fun stop(requestId: Long) {
        stop()
    }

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

enum class NextBusyReason {
    OPERATION_IN_PROGRESS,
    POST_READY_ROLLBACK_WATCH_ACTIVE,
    STOP_CLEANUP_PENDING,
}

enum class NextNotReadyReason {
    NO_VERIFIED_RUN,
    COLD_START_REQUIRES_EXPLICIT_START,
    ENGINE_NOT_READY,
}

/** Shade admission result; Accepted means admitted, never committed or READY. */
sealed interface NextAdmission {
    data class Accepted(val operationId: String) : NextAdmission
    data class Busy(
        val activeOwner: String?,
        val phase: EngineOpState,
        val reason: NextBusyReason,
    ) : NextAdmission
    data class NotReady(val phase: EngineOpState, val reason: NextNotReadyReason) : NextAdmission
    data object StaleAction : NextAdmission
}

/**
 * Task 2026-12-21: one shade Next admission verdict as a diagnostics row. Claims are
 * debug-grade tap feedback — they belong to the journal («пишется в диагностику»),
 * never to the notification or the Activity status line. Each verdict is its own fact
 * (fresh txId), payload carries enum names only.
 *
 * Lives beside [NextAdmission] (moved from the Android-tainted DpiTelemetry.kt,
 * adversarial review 2026-12-21 F1) so pure code and the JVM-class diagnostic closure
 * compile it without dragging Android sources into the set; the fixed journal-subset
 * closure keeps compiling without this file.
 *
 * F5 (same review): txId = `admit-<ms>-<runId>-<sequence>` — unique within the service
 * via the caller's monotonic sequence and process-stable (no `hashCode`, whose value
 * differs between JVM and ART and collides for same-millisecond verdicts).
 */
internal fun nextAdmissionEvent(
    admission: NextAdmission,
    runId: Long,
    timestampMs: Long,
    sequence: Long,
): TelemetryEvent = TelemetryEvent(
    type = TelemetryEventType.NEXT_ADMISSION,
    timestampMs = timestampMs,
    runId = runId.takeIf { it > 0L },
    txId = "admit-$timestampMs-$runId-$sequence",
    phase = when (admission) {
        is NextAdmission.Accepted -> "ACCEPTED"
        is NextAdmission.Busy -> "BUSY"
        is NextAdmission.NotReady -> "NOT_READY"
        NextAdmission.StaleAction -> "STALE"
    },
    payload = when (admission) {
        is NextAdmission.Busy -> mapOf("admissionReason" to admission.reason.name)
        is NextAdmission.NotReady -> mapOf("admissionReason" to admission.reason.name)
        else -> emptyMap()
    },
)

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
    private val strategyIdProvider: (String) -> String = { STRATEGY_ID_CUSTOM },
    private val telemetrySink: TelemetrySink? = null,
    private val telemetryRuntime: TelemetryRuntimePort? = null,
    private val dispatchTicketStore: DispatchTicketStore,
) {
    private val listeners = LinkedHashSet<(DpiUiState) -> Unit>()
    private val startGate = LatestOnly()

    /** F5 (adversarial review 2026-12-21): monotonic admission-verdict discriminator for txIds. */
    private val admissionSequence = java.util.concurrent.atomic.AtomicLong()

    var opState: EngineOpState = EngineOpState.IDLE
        private set

    var uiState: DpiUiState = DpiUiState(proxyPhase = ProxyUiPhase.STOPPED)
        private set

    /** Read-only owner seam for lifecycle proofs; mutations remain inside this orchestrator. */
    internal val operationTokenHeld: Boolean
        get() = startGate.busy

    // Moved from MainActivity's engine flag cluster (STEP-I05-2.2 move list).
    private var generation: Int = 0
    private var statusQueryId: Long = 0
    private var coldStartQueryId: Long? = null
    private var activeRunId: Long = 0
    // CT-I05-6.4: engine-start stamp for the RunJournal entry of the run.
    private var runStartedAt: Long = 0L
    // Review F2: profile sampled at engine start (the run's profile, not the terminal's).
    private var runProfileKey: PoolProfileKey? = null
    private var terminalObserved: Boolean = false
    private var stopRequested: Boolean = false
    private var stopCleanupPending: Boolean = false
    private var stopEngineDispatched: Boolean = false
    /**
     * INV7 callback lifecycle: identity of the in-flight engine-stop command. Every
     * dispatched stop carries a request id; the service echoes it in every ack, and the
     * correlated terminal settles the stop edge without run-identity echo (R4-06: a
     * fresh/isolated service process answers Stop without dispatch identity and the
     * run-identity fences used to drop that fresh acknowledgement forever).
     */
    private var pendingStopRequestId: Long? = null
    private var stopRequestIdCounter: Long = 0L
    private var stopExitFallbackGeneration: Long = 0L
    private var pendingRunContext: EngineRunContext? = null
    private var pendingDispatchTicket: DispatchTicket? = null
    private var coldStartAdopted: Boolean = false
    /**
     * C#3 (convergence #3): the admission freeze — ONE immutable snapshot of the admitted
     * start (arguments + display line + profile/strategy identity), captured at admission
     * and consumed by persist/dispatch. Replaces four parallel fields that used to be hand-
     * synchronized at every admission site and could drift apart mid-transition.
     */
    private var pendingStart: StartSnapshot = StartSnapshot()
    private var switchPreviousRunContext: EngineRunContext? = null
    private var switchPreviousDispatchTicket: DispatchTicket? = null
    private var stableAttribution: StableAttribution? = null
    private var attributionStatus: AttributionStatus = AttributionStatus.NONE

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
    private var switchTxId: String? = null
    private var switchStartedAtMs: Long = 0L
    private var switchFromAlias: String? = null
    private var switchToAlias: String? = null
    /** Q67 (CT-I06-2.13): an explicit row selection is validated and rolled with its one
     *  target — never auto-skipped to another pool candidate on reject. */
    private var explicitSwitchTarget = false

    /** Q67 staging (feedback #3): selected-but-uncommitted SessionState. [stagedSessionState]
     *  is chosen by [selectStrategy] while stopped; [pendingStartSessionState] is frozen at
     *  start admission and becomes last-good only with matching READY + commit proof. */
    private var stagedSessionState: SessionState? = null
    private var pendingStartSessionState: SessionState? = null

    /** C#3: the immutable admission freeze (see [pendingStart]). */
    private data class StartSnapshot(
        val arguments: List<String> = emptyList(),
        val line: String? = null,
        val profileKey: PoolProfileKey? = null,
        val strategyId: String = STRATEGY_ID_CUSTOM,
    )

    /** C#3: the ONE write path for a full admission freeze (arguments + identity). */
    private fun freezeStartSnapshot(arguments: List<String>, line: String?): StartSnapshot =
        StartSnapshot(
            arguments = arguments.toList(),
            line = line,
            profileKey = profileKeyProvider?.invoke(),
            strategyId = strategyIdProvider(line.orEmpty()),
        ).also { pendingStart = it }

    /** Q67 invariant (staged-not-last-good): staged selection clears as a pair. */
    private fun clearStagedSelection() {
        stagedSessionState = null
        pendingStartSessionState = null
    }

    // ---------- observers (CT-I05-2.3) ----------

    fun attachListener(listener: (DpiUiState) -> Unit) {
        listeners.add(listener)
        listener(uiState)
    }

    fun detachListener(listener: (DpiUiState) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Replaces onPresetLoaded (dead DpiController path) — atomic triple replace (CT-I05-6.2).
     * Q67: configuration restoration may seed a stopped/new process, but it must never
     * overwrite a verified running projection or an admitted transition — live user
     * selection goes through [selectStrategy] and its transaction owner. Returns whether
     * the projection was applied (feedback #5: rejections are observable, never silent).
     */
    fun setPreset(
        strategy: ActiveStrategy,
        validated: Boolean,
        warning: String = "",
        hostlistDomains: List<String>? = null,
    ): Boolean {
        val live = stableAttribution?.engine
        val liveIdentity = live?.config as? ConfigIdentity.LegacyV1
        val matchesVerifiedRun = liveIdentity?.strategyHash == strategyHashOf(strategy.line.orEmpty()) &&
            live?.argsDigest == argsDigestOf(strategy.arguments)
        if (startGate.busy || switchActive || (stableAttribution != null && !matchesVerifiedRun)) {
            // Review finding: a rejected restoration keeps the projection immutable but
            // must still refresh observers — renderers read their own persisted inputs
            // (VPN-shade data) and would otherwise stay stale.
            notifyListeners()
            return false
        }
        // Review finding: a blank restoration warning must never erase a terminal failure
        // detail — the F-D materialized outcome survives preset restoration.
        val preserveFailureDetail = uiState.proxyPhase == ProxyUiPhase.FAILED &&
            warning.isBlank() && uiState.validationError.isNotBlank()
        clearStagedSelection()
        updateUi {
            it.copy(
                activeStrategy = strategy.copy(arguments = strategy.arguments.toList()),
                activeArgumentsValidated = validated,
                selectedHostlistDomains = hostlistDomains?.toList(),
                validationError = if (preserveFailureDetail) it.validationError else warning,
            )
        }
        return true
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
        if (stopCleanupPending) return false
        // Today's startProxy gate: a persisted stop-cascade in flight rejects a start
        // (isProxyStopCascadePending) — the Activity keeps only its preset-import gate.
        if (markers.isPending()) {
            return false
        }
        if (opState != EngineOpState.IDLE && opState != EngineOpState.FAILED) {
            return false
        }
        if (!startGate.tryBegin("start")) {
            return false
        }
        generation++
        statusQueryId++ // invalidate in-flight status queries (today's engineStatusQueryId++ in startProxy)
        coldStartQueryId = null
        coldStartAdopted = false
        pendingStartSessionState = stagedSessionState?.takeIf { staged ->
            staged.strategyLine == uiState.activeStrategy.line &&
                argsDigestOf(arguments) == argsDigestOf(uiState.activeStrategy.arguments)
        }
        freezeStartSnapshot(arguments, uiState.activeStrategy.line)
        switchPreviousRunContext = null
        switchPreviousDispatchTicket = null
        attributionStatus = AttributionStatus.PENDING
        stableAttribution = null
        // F3 (adversarial review 2026-12-21): the transition phase lands BEFORE the
        // pendingTransition render — a start must never flash «Остановлен» from the
        // stale STOPPED phase while its transition is already in flight.
        setOpState(if (preValidated) EngineOpState.AWAITING_EXIT else EngineOpState.VALIDATING)
        updateUi {
            it.copy(
                proxyError = null,
                validationError = "",
                pendingTransition = true,
                attributionStatus = AttributionStatus.PENDING,
                stableRunId = null,
                stableConfigToken = null,
                nextActionAdmission = null,
            )
        }
        if (preValidated) {
            awaitExitForStart(generation)
        } else {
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
        // Review finding: a Stop while a plain Start is still pre-dispatch (VALIDATING /
        // exit-wait / persisting — the engine has not been commanded yet) cancels that
        // Start locally. No engine Stop is dispatched (there is no run to stop) and no
        // cascade runs; the late validation/exit callbacks are dead by generation.
        if (!switchActive && opState in PRE_DISPATCH_START_PHASES) {
            generation++
            pendingStart = pendingStart.copy(arguments = emptyList())
            pendingStartSessionState = null
            pendingRunContext = null
            pendingDispatchTicket = null
            coldStartAdopted = false
            runtimeArgs.clear()
            clearStableAttribution(AttributionStatus.NONE)
            startGate.finish()
            setOpState(EngineOpState.IDLE)
            updateUi {
                it.copy(
                    pendingTransition = false,
                    nextActionAdmission = null,
                    proxyError = null,
                    validationError = "",
                    attributionStatus = AttributionStatus.NONE,
                    stableRunId = null,
                    stableConfigToken = null,
                )
            }
            return true
        }
        // Reuse the active Start/Next owner, or create a Stop owner when this is a
        // standalone Stop from READY/IDLE. A retry after a failed cascade keeps that
        // same token and is the only path that can resume cleanup.
        if (!startGate.busy) startGate.tryBegin("stop")
        if (switchActive) recordSwitchTransition("CANCELLED", expectedGapOpen = false)
        clearStableAttribution(AttributionStatus.NONE)
        if (switchActive) clearSwitchState() // cancel any switch: window closes immediately
        generation++ // cancels an in-flight start/validation (today's startGeneration++)
        stopRequested = true
        stopCleanupPending = true
        stopEngineDispatched = false
        if (!markers.isPending() && !markers.persistStopMarkers()) {
            fail("Не удалось сохранить ожидающую остановку VPN")
            return false
        }
        // F3 (adversarial review 2026-12-21): the stopping phase lands BEFORE the
        // pendingTransition render — a stop must never flash «Переключение стратегии»
        // from the stale RUNNING phase (the projection's Stopped branch then wins from
        // the very first emission, matching the D56 start-flash lesson in reverse).
        setOpState(EngineOpState.AWAITING_VPN_TERMINAL)
        updateUi { it.copy(pendingTransition = true, nextActionAdmission = null) }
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
    fun requestNext(): Boolean = requestNextInternal(java.util.UUID.randomUUID().toString())

    /**
     * Q67 owner API (CT-I06-2.13): row selection shares the switch owner with shade Next.
     * While READY the row is applied transactionally (same [requestNextInternal] owner,
     * explicit target); while truly stopped it only stages the next-start configuration.
     * Rejections never persist or publish a false running strategy.
     */
    internal fun selectStrategy(
        target: SwitchTarget,
        warning: String = "",
        preValidatedWhileStopped: Boolean = false,
    ): Boolean {
        val frozen = target.copy(
            arguments = target.arguments.toList(),
            state = target.state.copy(hostlistDomains = target.state.hostlistDomains.toList()),
        )
        if (stopCleanupPending || markers.isPending() || (startGate.busy && !(switchActive && switchPromoted))) {
            updateUi { it.copy(validationError = "Другая операция ещё выполняется; выбор не применён") }
            return false
        }
        if (opState == EngineOpState.READY && attributionStatus == AttributionStatus.VERIFIED && stableAttribution != null) {
            val admitted = requestNextInternal(java.util.UUID.randomUUID().toString(), frozen)
            if (admitted && warning.isNotBlank() && switchActive) {
                updateUi { it.copy(validationError = warning) }
            }
            return admitted
        }
        if ((opState == EngineOpState.IDLE || opState == EngineOpState.FAILED) && !startGate.busy && stableAttribution == null) {
            stagedSessionState = frozen.state
            updateUi {
                it.copy(
                    activeStrategy = ActiveStrategy(frozen.state.strategyLine, frozen.label, frozen.arguments),
                    activeArgumentsValidated = preValidatedWhileStopped,
                    selectedHostlistDomains = frozen.state.hostlistDomains.toList(),
                    validationError = warning,
                    nextActionAdmission = null,
                )
            }
            return true
        }
        updateUi { it.copy(validationError = "ByeDPI должен быть готов или остановлен для выбора стратегии") }
        return false
    }

    /**
     * Shade-specific admission binds the request to the run the notification rendered.
     * The typed result is admission only; promotion still requires matching READY and
     * durable SessionState + dispatch-ticket commits in [promoteSwitch].
     */
    internal fun requestNextFromShade(renderedRunId: Long): NextAdmission {
        if (renderedRunId <= 0L || renderedRunId != uiState.activeRunId) {
            return NextAdmission.StaleAction
        }
        if (stopCleanupPending || markers.isPending()) {
            return NextAdmission.Busy(
                activeOwner = startGate.owner ?: "stop-cleanup",
                phase = opState,
                reason = NextBusyReason.STOP_CLEANUP_PENDING,
            )
        }
        // Q67: a promoted watch is handoff-eligible (an explicit command transfers the
        // rollback watch); anything else in flight is typed Busy, never queued.
        if (startGate.busy && !(switchActive && switchPromoted)) {
            return NextAdmission.Busy(
                activeOwner = switchTxId ?: startGate.owner,
                phase = opState,
                reason = NextBusyReason.OPERATION_IN_PROGRESS,
            )
        }
        if (coldStartAdopted) {
            return NextAdmission.NotReady(opState, NextNotReadyReason.COLD_START_REQUIRES_EXPLICIT_START)
        }
        if (attributionStatus != AttributionStatus.VERIFIED || stableAttribution == null) {
            return NextAdmission.NotReady(opState, NextNotReadyReason.NO_VERIFIED_RUN)
        }
        if (opState != EngineOpState.READY) {
            return NextAdmission.NotReady(opState, NextNotReadyReason.ENGINE_NOT_READY)
        }

        val operationId = java.util.UUID.randomUUID().toString()
        if (requestNextInternal(operationId)) return NextAdmission.Accepted(operationId)
        return when {
            stopCleanupPending || markers.isPending() -> NextAdmission.Busy(
                activeOwner = startGate.owner ?: "stop-cleanup",
                phase = opState,
                reason = NextBusyReason.STOP_CLEANUP_PENDING,
            )
            startGate.busy -> NextAdmission.Busy(
                activeOwner = switchTxId ?: startGate.owner,
                phase = opState,
                reason = NextBusyReason.OPERATION_IN_PROGRESS,
            )
            else -> NextAdmission.NotReady(opState, NextNotReadyReason.ENGINE_NOT_READY)
        }
    }

    /**
     * F-D: a status snapshot is read-only for lifecycle state but must materialize the
     * settled outcome into the sticky render state — the failure detail has to survive
     * Activity recreation and engine service-process teardown. Live phases stay purely
     * observational (they can race real lifecycle callbacks); only terminals render,
     * and only while no admitted owner/transition renders its own phase (review finding:
     * a stale snapshot must never paint over an in-flight operation).
     *
     * R4-05: with NO owner in flight, an authoritative settled answer about the run we
     * believe is active settles the lifecycle state itself (INV7: on process death no
     * unverified run is treated as READY; explicit verified recovery is required) —
     * the projection stops claiming «Активна» for a dead engine and the next command
     * is admitted instead of reading stale READY forever. Stale answers about an older
     * run stay render-only.
     */
    private fun applyStatusSnapshot(resultCode: Int, runId: Long, error: String?) {
        if (startGate.busy || switchActive || stopCleanupPending) return
        val aboutCurrentRun = runId == activeRunId
        when (resultCode) {
            EngineResults.ENGINE_FAILED -> {
                if (aboutCurrentRun && !stopRequested) {
                    applyEngineTerminal(EngineResults.ENGINE_FAILED, runId, error)
                } else {
                    updateUi {
                        it.copy(
                            proxyPhase = ProxyUiPhase.FAILED,
                            validationError = error ?: it.validationError,
                        )
                    }
                }
            }
            EngineResults.ENGINE_STOPPED -> {
                if (aboutCurrentRun && !stopRequested) {
                    applyEngineTerminal(EngineResults.ENGINE_STOPPED, runId, null)
                } else {
                    updateUi { it.copy(proxyPhase = ProxyUiPhase.STOPPED) }
                }
            }
            else -> Unit
        }
    }

    /**
     * The service writes this result into the shared sticky DTO for Activity + shade.
     * Task 2026-12-21: the verdict itself is debug-grade — it goes to the diagnostics
     * journal ([nextAdmissionEvent]); status surfaces render only the engine projection.
     */
    internal fun reportShadeNextAdmission(admission: NextAdmission) {
        val visible = when (admission) {
            is NextAdmission.Accepted -> admission.takeIf { switchActive && switchTxId == it.operationId }
            else -> admission
        }
        telemetrySink?.offer(
            nextAdmissionEvent(
                admission,
                activeRunId,
                System.currentTimeMillis(),
                admissionSequence.incrementAndGet(),
            ),
        )
        updateUi { it.copy(nextActionAdmission = visible) }
    }

    private fun requestNextInternal(operationId: String, selectedTarget: SwitchTarget? = null): Boolean {
        // Cold-start adoption is Stop/Start-only. An explicit new command may transfer
        // the promoted watch to a new transaction (Q67 handoff), but never supersedes
        // in-flight work or an unresolved rollback owner.
        if (coldStartAdopted || attributionStatus != AttributionStatus.VERIFIED || stableAttribution == null) return false
        if (markers.isPending()) return false
        if (opState != EngineOpState.READY) return false
        val handoff = switchActive && switchPromoted && !switchRollingBack
        if (switchActive && !handoff) return false
        if (!handoff && !startGate.tryBegin("switch")) return false
        if (handoff) {
            recordSwitchTransition("CANCELLED", expectedGapOpen = false, extras = mapOf("reason" to "EXPLICIT_SUPERSESSION"))
            resetSwitchTransaction()
        }
        generation++
        statusQueryId++
        switchActive = true
        switchStopDispatched = false
        switchPromoted = false
        switchRollingBack = false
        switchTarget = selectedTarget?.copy(
            arguments = selectedTarget.arguments.toList(),
            state = selectedTarget.state.copy(hostlistDomains = selectedTarget.state.hostlistDomains.toList()),
        )
        explicitSwitchTarget = selectedTarget != null
        switchExcluded = emptyList()
        switchAttempts = 0
        switchTxId = operationId
        switchStartedAtMs = System.currentTimeMillis()
        switchFromAlias = (stableAttribution?.engine?.config as? ConfigIdentity.LegacyV1)?.strategyHash?.take(12)
        switchToAlias = null
        recordSwitchTransition("STARTED", expectedGapOpen = false)
        switchPreviousArgs = pendingStart.arguments.toList()
        switchPreviousRunContext = pendingRunContext
        switchPreviousDispatchTicket = pendingDispatchTicket
        switchPreviousState = sessionState.current()
        switchPreviousLabel = uiState.activeStrategy.label
        updateUi {
            it.copy(
                proxyError = null,
                validationError = "",
                expectedGapOpen = false,
                pendingTransition = true,
                nextActionAdmission = null,
            )
        }
        advanceSwitch()
        return true
    }

    /** Replaces the Activity onResume engine query (MainActivity.kt:1071-1077). */
    fun requestStatusQuery(): Long {
        // The first Activity resume must not supersede the one cold-start reconciliation
        // that is allowed to publish persisted execution proof.
        coldStartQueryId?.let { return it }
        if (opState == EngineOpState.VALIDATING) return statusQueryId
        val queryId = ++statusQueryId
        engineClient.queryStatus(queryId)
        return queryId
    }

    /**
     * Main-process cold start: only a committed ticket can become a reconciliation
     * candidate. Status snapshots requested later are observational and side-effect free.
     */
    fun coldStart() {
        coldStartQueryId = null
        coldStartAdopted = true
        if (markers.isPending()) {
            if (!startGate.busy) startGate.tryBegin("stop")
            stopCleanupPending = true
            stopEngineDispatched = false
            clearStableAttribution(AttributionStatus.UNVERIFIED)
            setOpState(EngineOpState.RESUMING_CASCADE)
            try {
                vpn.queryStatus()
            } catch (failure: RuntimeException) {
                fail(failure.message ?: "Не удалось проверить состояние VPN; повторите остановку Proxy")
            }
            return
        }

        val ticket = dispatchTicketStore.read()
        pendingDispatchTicket = ticket
        pendingRunContext = ticket?.let { EngineRunContext.fromTicket(it, runId = 0L) }
        clearStableAttribution(
            if (ticket?.commitState == DispatchCommitState.COMMITTED && ticket.committedRunId != null) {
                AttributionStatus.PENDING
            } else {
                AttributionStatus.UNVERIFIED
            },
        )
        updateUi {
            it.copy(
                activeRunId = 0L,
                stableRunId = null,
                stableConfigToken = null,
                attributionStatus = attributionStatus,
                pendingTransition = attributionStatus == AttributionStatus.PENDING,
            )
        }
        val queryId = ++statusQueryId
        coldStartQueryId = queryId
        engineClient.queryStatus(queryId)
    }

    // ---------- results (wiring forwards receivers here) ----------

    /** Result of an in-flight validation; stale generations are rejected. */
    fun onValidationResult(requestGeneration: Int, accepted: Boolean, error: String?): Boolean {
        if (requestGeneration != generation) {
            return false
        }
        if (opState != EngineOpState.VALIDATING) {
            return false
        }
        if (!accepted) {
            fail(error ?: "Ошибка валидации стратегии")
            return false
        }
        // CT-I05-6.2 exception (review F3): the validation window refreshes argv only —
        // nothing reads arguments before promote; line/label stay untouched.
        updateUi { it.copy(activeStrategy = it.activeStrategy.copy(arguments = pendingStart.arguments), activeArgumentsValidated = true) }
        beginExitWait(requestGeneration)
        return true
    }

    /**
     * VPN status/stop result for the cascade. Consumed only while the cascade awaits
     * a VPN terminal (state-derived guard — late/duplicate signals are rejected).
     */
    fun onVpnCascadeResult(resultCode: Int): Boolean {
        if (opState != EngineOpState.AWAITING_VPN_TERMINAL && opState != EngineOpState.RESUMING_CASCADE) {
            // A lifecycle STOPPING callback may update opState before the independently
            // queried VPN terminal arrives. Keep accepting only that still-owned cascade.
            if (!(stopCleanupPending && !stopEngineDispatched && opState == EngineOpState.STOPPING)) return false
        }
        if (!stopCleanupPending || stopEngineDispatched) return false
        val signal = when (resultCode) {
            EngineResults.VPN_READY -> VpnCascadeSignal.READY
            EngineResults.VPN_STARTING -> VpnCascadeSignal.STARTING
            EngineResults.VPN_STOPPING -> VpnCascadeSignal.STOPPING
            EngineResults.VPN_STOPPED -> VpnCascadeSignal.STOPPED
            EngineResults.VPN_FAILED -> VpnCascadeSignal.FAILED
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
    fun onEngineResult(
        resultCode: Int,
        runId: Long,
        error: String? = null,
        queryId: Long? = null,
        dispatchId: String? = null,
        argsDigest: String? = null,
        stopRequestId: Long? = null,
    ): Boolean {
        if (queryId != null) {
            if (queryId != statusQueryId) return false
            if (queryId != coldStartQueryId) {
                // Observational snapshot: never replay lifecycle effects (no owner
                // release, no run-id movement, no journal writes) — but the settled
                // outcome must stay renderable across Activity recreation (review
                // finding F-D): materialize terminal phase + stored failure detail.
                applyStatusSnapshot(resultCode, runId, error)
                return true
            }
            coldStartQueryId = null
            return reconcileColdStartResult(resultCode, runId, error, dispatchId, argsDigest)
        }
        // INV7 «every explicit Stop caller receives a fresh acknowledgement»: the reply
        // that answers OUR dispatched stop carries the echoed request id. Command
        // acknowledgements correlate by request identity; run-identity fencing below
        // keeps guarding run lifecycle callbacks and stale watches. A fresh/isolated
        // service process cannot echo run/dispatch identity, and its correlated ack must
        // still settle the stop edge (R4-06 — the switch/stop cascade used to deadlock
        // here and hold the admission gate until process restart).
        if (stopRequestId != null && stopRequestId == pendingStopRequestId) {
            when (resultCode) {
                EngineResults.ENGINE_STOPPED, EngineResults.ENGINE_FAILED -> {
                    pendingStopRequestId = null
                    stopExitFallbackGeneration++ // cancel the exit-proof fallback; the ack is authoritative
                    return applyEngineTerminal(resultCode, runId, error)
                }
                EngineResults.ENGINE_STOPPING -> {
                    // Immediate phase acknowledgement of our stop command only. From here
                    // the only acceptable completions are the correlated terminal or
                    // authoritative engine-process exit (R4-06: the stop deadline kill
                    // sends no terminal at all).
                    if (opState !in PRE_DISPATCH_START_PHASES && opState != EngineOpState.IDLE &&
                        opState != EngineOpState.FAILED
                    ) {
                        setOpState(EngineOpState.STOPPING)
                    }
                    armStopExitFallback(stopRequestId)
                    return true
                }
                else -> Unit
            }
        }
        val callbackState = when (resultCode) {
            EngineResults.ENGINE_STARTING -> EngineLifecycleState.STARTING
            EngineResults.ENGINE_READY -> EngineLifecycleState.READY
            EngineResults.ENGINE_STOPPING -> EngineLifecycleState.STOPPING
            EngineResults.ENGINE_STOPPED, EngineResults.ENGINE_FAILED -> EngineLifecycleState.TERMINAL
            else -> return false
        }
        if (opState in STOP_DOMAIN && callbackState in setOf(EngineLifecycleState.STARTING, EngineLifecycleState.READY)) {
            return false
        }
        // A target callback cannot masquerade as rollback progress after rollback has
        // started. Until its own ticket is installed, keep the same owner unresolved.
        if (switchActive && switchRollingBack && pendingDispatchTicket?.role != RunRole.ROLLBACK) {
            return false
        }
        if (switchActive && switchRollingBack && callbackState == EngineLifecycleState.STOPPING) {
            // STOPPING is nonterminal but can pin STOP_DOMAIN; reject a late target
            // receipt here so it cannot block the matching rollback READY afterward.
            val rollbackTicket = pendingDispatchTicket ?: return false
            val rollbackContext = pendingRunContext ?: return false
            if (rollbackTicket.role != RunRole.ROLLBACK ||
                !readyIdentityMatches(rollbackTicket, rollbackContext, runId, dispatchId, argsDigest)
            ) {
                return false
            }
        }
        // Before the VPN terminal, an already-running engine may independently report
        // terminal. Do not let that pre-cleanup callback release the Stop owner or skip
        // the VPN-before-engine cascade; the explicit engine Stop will return its own
        // terminal acknowledgement after the VPN edge is complete.
        if (callbackState == EngineLifecycleState.TERMINAL && stopCleanupPending && !stopEngineDispatched) {
            return false
        }
        if (callbackState == EngineLifecycleState.STARTING || callbackState == EngineLifecycleState.READY) {
            val expectedTicket = pendingDispatchTicket
            val expectedContext = pendingRunContext
            if (expectedTicket != null && expectedContext != null &&
                (!readyIdentityMatches(expectedTicket, expectedContext, runId, dispatchId, argsDigest) ||
                    (expectedContext.runId > 0L && expectedContext.runId != runId))
            ) {
                return false // stale/foreign receipt must not advance runId or poison the pending owner
            }
        }
        if (callbackState == EngineLifecycleState.TERMINAL && switchActive &&
            !terminalIdentityMatches(runId, dispatchId, argsDigest)
        ) {
            return false // only this switch owner's truthful terminal may start/close its rollback watch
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
        if (ticketEchoMatches(dispatchId, argsDigest) && runId > 0L) {
            pendingRunContext = pendingRunContext?.copy(runId = runId)
        }
        if ((resultCode == EngineResults.ENGINE_STOPPED || resultCode == EngineResults.ENGINE_FAILED) &&
            ticketEchoMatches(dispatchId, argsDigest) && ticketCommittedForRun(runId)
        ) {
            val terminalPhase = if (resultCode == EngineResults.ENGINE_STOPPED) "STOPPED" else "FAILED"
            telemetryRuntime?.onEngineTerminal(runId, terminalPhase)
            telemetrySink?.offer(
                TelemetryEvent(
                    type = TelemetryEventType.ENGINE_RUN_TERMINAL,
                    timestampMs = System.currentTimeMillis(),
                    dispatchId = dispatchId,
                    runId = runId,
                    phase = terminalPhase,
                    payload = mapOf("result" to terminalPhase),
                ),
            )
        }
        when (resultCode) {
            EngineResults.ENGINE_STARTING -> {
                if (ticketEchoMatches(dispatchId, argsDigest)) {
                    pendingRunContext = pendingRunContext?.copy(runId = runId)
                    pendingRunContext?.let { context -> telemetryRuntime?.onEngineStarting(context.toAttribution()) }
                    telemetrySink?.offer(
                        TelemetryEvent(
                            type = TelemetryEventType.ENGINE_RUN_STARTING,
                            timestampMs = System.currentTimeMillis(),
                            dispatchId = dispatchId,
                            runId = runId,
                            phase = "STARTING",
                        ),
                    )
                } else {
                    attributionStatus = AttributionStatus.UNVERIFIED
                    updateUi { it.copy(attributionStatus = AttributionStatus.UNVERIFIED, stableRunId = null, stableConfigToken = null, pendingTransition = false) }
                }
                setOpState(EngineOpState.STARTING)
            }
            EngineResults.ENGINE_READY -> {
                val ticket = pendingDispatchTicket
                val context = pendingRunContext
                val matchingIdentity = ticket != null && context != null &&
                    readyIdentityMatches(ticket, context, runId, dispatchId, argsDigest)
                if (!matchingIdentity) {
                    pendingRunContext = null
                    clearStableAttribution(AttributionStatus.UNVERIFIED)
                    updateUi { it.copy(stableRunId = null, stableConfigToken = null, pendingTransition = false) }
                    setOpState(EngineOpState.READY)
                    // A switch owner remains held until a matching transition, explicit Stop,
                    // or truthful terminal failure; a foreign READY cannot release it.
                    if (!switchActive) startGate.finish()
                    return true
                }

                val readyTicket = requireNotNull(ticket)
                val readyContext = requireNotNull(context).copy(runId = runId)
                when {
                    switchActive && switchRollingBack -> {
                        completeRollback(readyTicket, readyContext, runId)
                    }
                    switchActive && !switchPromoted && switchTarget != null -> {
                        // A late incumbent READY can arrive after a new transaction has
                        // begun but before its target dispatch. It is not proof for this
                        // target: only the matching staged-target receipt promotes (Q67).
                        if (!switchTargetReceiptMatches(readyTicket, readyContext)) return false
                        if (!promoteSwitch(readyTicket, readyContext, runId)) return true
                    }
                    else -> {
                        // Q67 staging (feedback #3): a staged selection becomes last-good
                        // only here — with matching READY plus commit proof — never before.
                        val staged = pendingStartSessionState
                        val previousSession = staged?.let { sessionState.current() }
                        if (staged != null && !runCatching { sessionState.persist(staged) }.getOrDefault(false)) {
                            clearStableAttribution(AttributionStatus.UNVERIFIED)
                            updateUi {
                                it.copy(
                                    stableRunId = null,
                                    stableConfigToken = null,
                                    proxyError = "Запуск готов, но выбранную стратегию не удалось сохранить",
                                    validationError = "Запуск готов, но выбранную стратегию не удалось сохранить",
                                )
                            }
                            requestStop()
                            return true
                        }
                        val committed = commitReadyTicket(readyTicket, runId)
                        if (committed != null) {
                            clearStagedSelection()
                            updateUi {
                                it.copy(selectedHostlistDomains = staged?.hostlistDomains?.toList() ?: it.selectedHostlistDomains)
                            }
                            publishStableAttribution(committed, readyContext, runId, emitReadyEvent = true)
                        } else {
                            // Q67 invariant (staged-not-last-good): a failed commit drops the
                            // queued selection — the incumbent restore below is exact and a
                            // later run must re-select explicitly, never inherit the queue.
                            clearStagedSelection()
                            val restored = staged == null || previousSession == null ||
                                runCatching { sessionState.persist(previousSession) }.getOrDefault(false)
                            pendingRunContext = null
                            clearStableAttribution(AttributionStatus.UNVERIFIED)
                            updateUi {
                                it.copy(
                                    stableRunId = null,
                                    stableConfigToken = null,
                                    pendingTransition = false,
                                    validationError = if (restored) it.validationError else
                                        "Не удалось восстановить последнюю подтверждённую стратегию",
                                )
                            }
                        }
                    }
                }
                // Q64: the switch operation remains the same single-flight owner while
                // its post-READY rollback watch is armed. completeRollback clears the
                // switch before arriving here, so only settled READY releases the gate.
                if (!switchActive) startGate.finish()
                setOpState(EngineOpState.READY)
                if (stableAttribution?.engine?.runId == runId) journalTerminal(RunResult.READY)
            }
            EngineResults.ENGINE_STOPPING -> {
                updateUi { it.copy(pendingTransition = true) }
                setOpState(EngineOpState.STOPPING)
            }
            EngineResults.ENGINE_STOPPED, EngineResults.ENGINE_FAILED -> {
                return applyEngineTerminal(resultCode, runId, error, dispatchId, argsDigest)
            }
        }
        return true
    }

    /**
     * The one terminal reducer (run-callback path and correlated stop-ack path share it).
     * R4-06: a fresh acknowledgement that answers our dispatched stop — or authoritative
     * engine-process exit — must settle the owner even when the responder cannot echo
     * run/dispatch identity; run-identity fencing stays at the callers that guard stale
     * watches.
     */
    private fun applyEngineTerminal(
        resultCode: Int,
        runId: Long,
        error: String?,
        dispatchId: String? = null,
        argsDigest: String? = null,
    ): Boolean {
        // One-shot stop edge: any authoritative terminal settles it and cancels the
        // exit-proof fallback, so the second edge can never double-enter the reducers.
        pendingStopRequestId = null
        stopExitFallbackGeneration++
        when (resultCode) {
            EngineResults.ENGINE_STOPPED -> {
                if (ticketEchoMatches(dispatchId, argsDigest)) journalTerminal(RunResult.STOPPED)
                if (stableAttribution == null || stableAttribution?.engine?.runId == runId || runId <= 0L) {
                    stableAttribution = null
                    attributionStatus = AttributionStatus.NONE
                    updateUi { it.copy(stableRunId = null, stableConfigToken = null, attributionStatus = AttributionStatus.NONE, pendingTransition = false) }
                }
                if (switchActive && switchRollingBack) {
                    recordSwitchTransition("FAILED", expectedGapOpen = false, extras = mapOf("engineDown" to "true"))
                    clearSwitchState() // truthful terminal rollback failure/engine-down closes the Q64 watch
                }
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
                            // The target ticket is installed fresh at its own dispatch.
                            spendDispatchContext()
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
                stopRequested = false
                stopCleanupPending = false
                stopEngineDispatched = false
                spendDispatchContext()
                startGate.finish()
                setOpState(EngineOpState.IDLE)
            }
            EngineResults.ENGINE_FAILED -> {
                if (ticketEchoMatches(dispatchId, argsDigest)) journalTerminal(RunResult.FAILED)
                if (stableAttribution == null || stableAttribution?.engine?.runId == runId || runId <= 0L) {
                    stableAttribution = null
                    attributionStatus = AttributionStatus.NONE
                    updateUi { it.copy(stableRunId = null, stableConfigToken = null, attributionStatus = AttributionStatus.NONE, pendingTransition = true) }
                }
                if (switchActive && switchRollingBack) {
                    // The bounded rollback restart also failed: engine down is final.
                    recordSwitchTransition("FAILED", expectedGapOpen = false, extras = mapOf("engineDown" to "true"))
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
                stopRequested = false
                stopCleanupPending = false
                stopEngineDispatched = false
                spendDispatchContext()
                startGate.finish()
                opState = EngineOpState.FAILED
                updateUi { current ->
                    if (error != null) current.copy(proxyPhase = ProxyUiPhase.FAILED, validationError = error)
                    else current.copy(proxyPhase = ProxyUiPhase.FAILED)
                }
            }
            else -> return false
        }
        return true
    }

    // ---------- internals ----------

    /** Separate idempotent startup reconciliation; ordinary status snapshots never enter this reducer. */
    private fun reconcileColdStartResult(
        resultCode: Int,
        runId: Long,
        error: String?,
        dispatchId: String?,
        argsDigest: String?,
    ): Boolean {
        val callbackState = when (resultCode) {
            EngineResults.ENGINE_STARTING -> EngineLifecycleState.STARTING
            EngineResults.ENGINE_READY -> EngineLifecycleState.READY
            EngineResults.ENGINE_STOPPING -> EngineLifecycleState.STOPPING
            EngineResults.ENGINE_STOPPED, EngineResults.ENGINE_FAILED -> EngineLifecycleState.TERMINAL
            else -> return false
        }
        if (!shouldApplyEngineCallback(activeRunId, terminalObserved, stopRequested, runId, callbackState)) return false
        if (runId > activeRunId) {
            activeRunId = runId
            updateUi { it.copy(activeRunId = runId) }
        }
        when (resultCode) {
            EngineResults.ENGINE_STARTING -> {
                pendingRunContext = null
                clearStableAttribution(AttributionStatus.UNVERIFIED)
                setOpState(EngineOpState.STARTING)
                updateUi { it.copy(pendingTransition = false) }
            }
            EngineResults.ENGINE_READY -> {
                val ticket = pendingDispatchTicket
                val committedProofMatches = ticket != null &&
                    ticket.commitState == DispatchCommitState.COMMITTED &&
                    ticket.committedRunId == runId && runId > 0L &&
                    ticket.dispatchId == dispatchId && ticket.argsDigest == argsDigest
                if (committedProofMatches) {
                    val adoptedTicket = requireNotNull(ticket)
                    val adoptedContext = EngineRunContext.fromTicket(adoptedTicket, runId)
                    pendingRunContext = adoptedContext
                    setOpState(EngineOpState.READY)
                    publishStableAttribution(adoptedTicket, adoptedContext, runId, emitReadyEvent = false)
                    // A fresh process reattaches telemetry only after proof matches; it does
                    // not synthesize another ENGINE_RUN_READY report row.
                    stableAttribution?.let { telemetryRuntime?.onEngineReady(it) }
                } else {
                    pendingRunContext = null
                    clearStableAttribution(AttributionStatus.UNVERIFIED)
                    setOpState(EngineOpState.READY)
                    updateUi { it.copy(pendingTransition = false) }
                }
            }
            EngineResults.ENGINE_STOPPING -> {
                pendingRunContext = null
                clearStableAttribution(AttributionStatus.UNVERIFIED)
                stopRequested = true
                setOpState(EngineOpState.STOPPING)
                updateUi { it.copy(pendingTransition = false) }
            }
            EngineResults.ENGINE_STOPPED -> {
                pendingDispatchTicket = null
                pendingRunContext = null
                clearStableAttribution(AttributionStatus.NONE)
                terminalObserved = true
                stopRequested = false
                runCatching { runtimeArgs.clear() }
                clearMarkersIfEnginePhase()
                startGate.finish()
                setOpState(EngineOpState.IDLE)
                updateUi { it.copy(proxyError = null, validationError = "", pendingTransition = false) }
            }
            EngineResults.ENGINE_FAILED -> {
                pendingRunContext = null
                clearStableAttribution(AttributionStatus.UNVERIFIED)
                terminalObserved = true
                stopRequested = false
                runCatching { runtimeArgs.clear() }
                clearMarkersIfEnginePhase()
                startGate.finish()
                opState = EngineOpState.FAILED
                updateUi {
                    it.copy(
                        proxyPhase = ProxyUiPhase.FAILED,
                        proxyError = error,
                        validationError = error.orEmpty(),
                        pendingTransition = false,
                    )
                }
            }
        }
        return true
    }

    private fun clearStableAttribution(status: AttributionStatus) {
        stableAttribution = null
        attributionStatus = status
        updateUi { it.copy(stableRunId = null, stableConfigToken = null, attributionStatus = status) }
    }

    private fun readyIdentityMatches(
        ticket: DispatchTicket,
        context: EngineRunContext,
        runId: Long,
        dispatchId: String?,
        argsDigest: String?,
    ): Boolean = runId > 0L && dispatchId == ticket.dispatchId &&
        argsDigest == ticket.argsDigest && argsDigest == context.argsDigest &&
        context.role == ticket.role && context.config == ticket.config &&
        (context.runId == 0L || context.runId == runId)

    private fun terminalIdentityMatches(runId: Long, dispatchId: String?, argsDigest: String?): Boolean {
        val ticket = pendingDispatchTicket ?: return false
        val context = pendingRunContext ?: return false
        // Once rollback starts, a duplicate terminal from the promoted target is not a
        // rollback outcome. Only the separately dispatched rollback ticket may settle it.
        if (switchActive && switchRollingBack && ticket.role != RunRole.ROLLBACK) return false
        if (!readyIdentityMatches(ticket, context, runId, dispatchId, argsDigest)) return false
        return ticket.commitState != DispatchCommitState.COMMITTED || ticket.committedRunId == runId
    }

    private fun persistPreparedTicket(ticket: DispatchTicket): Boolean {
        if (ticket.commitState != DispatchCommitState.PREPARED || ticket.committedRunId != null) return false
        val wrote = runCatching { dispatchTicketStore.write(ticket) }.getOrDefault(false)
        return wrote && runCatching { dispatchTicketStore.read() == ticket }.getOrDefault(false)
    }

    private fun commitReadyTicket(ticket: DispatchTicket, runId: Long): DispatchTicket? {
        if (runId <= 0L) return null
        val expected = ticket.copy(
            commitState = DispatchCommitState.COMMITTED,
            committedRunId = runId,
        )
        if (ticket.commitState == DispatchCommitState.PREPARED &&
            !runCatching { dispatchTicketStore.commit(ticket.dispatchId, runId) }.getOrDefault(false)
        ) return null
        val persisted = runCatching { dispatchTicketStore.read() }.getOrNull() ?: return null
        return expected.takeIf { persisted == it }
    }

    private fun publishStableAttribution(
        committedTicket: DispatchTicket,
        context: EngineRunContext,
        runId: Long,
        emitReadyEvent: Boolean,
    ) {
        val adoptedContext = context.copy(runId = runId)
        val stable = StableAttribution(adoptedContext.toAttribution(), committedTicket.dispatchId)
        pendingDispatchTicket = committedTicket
        pendingRunContext = adoptedContext
        stableAttribution = stable
        attributionStatus = AttributionStatus.VERIFIED
        if (emitReadyEvent) {
            telemetryRuntime?.onEngineReady(stable)
            telemetrySink?.offer(
                TelemetryEvent(
                    type = TelemetryEventType.ENGINE_RUN_READY,
                    timestampMs = System.currentTimeMillis(),
                    dispatchId = committedTicket.dispatchId,
                    runId = runId,
                    phase = "READY",
                    payload = mapOf("role" to committedTicket.role.name),
                ),
            )
        }
        updateUi {
            it.copy(
                activeRunId = runId,
                stableRunId = runId,
                stableConfigToken = configIdentityToken(adoptedContext.config),
                attributionStatus = AttributionStatus.VERIFIED,
                pendingTransition = false,
            )
        }
    }

    private fun ticketEchoMatches(dispatchId: String?, argsDigest: String?): Boolean {
        val ticket = pendingDispatchTicket ?: return false
        val context = pendingRunContext ?: return false
        return dispatchId != null && argsDigest != null &&
            dispatchId == ticket.dispatchId && argsDigest == ticket.argsDigest &&
            argsDigest == context.argsDigest
    }

    private fun ticketCommittedForRun(runId: Long): Boolean =
        pendingDispatchTicket?.let { ticket ->
            ticket.commitState == DispatchCommitState.COMMITTED && ticket.committedRunId == runId
        } == true

    private fun offerDispatched(ticket: DispatchTicket) {
        telemetrySink?.offer(
            TelemetryEvent(
                type = TelemetryEventType.ENGINE_RUN_DISPATCHED,
                timestampMs = ticket.createdAtMs,
                dispatchId = ticket.dispatchId,
                phase = "DISPATCHED",
                payload = mapOf("role" to ticket.role.name),
            ),
        )
    }

    /** Create an immutable, pre-dispatch identity; dispatchId is echoed by :engine. */
    private fun makeDispatchTicket(
        arguments: List<String>,
        line: String?,
        role: RunRole,
        profileKey: PoolProfileKey?,
        strategyId: String,
        configIdentity: ConfigIdentity? = null,
    ): DispatchTicket {
        val normalizedLine = line.orEmpty()
        val config = configIdentity ?: ConfigIdentity.LegacyV1(
            strategyId = strategyId,
            strategyHash = strategyHashOf(normalizedLine),
            profileKey = profileKey,
        )
        val id = java.util.UUID.randomUUID().toString()
        return DispatchTicket(
            dispatchId = id,
            operationId = "$id-${generation}",
            role = role,
            config = config,
            argsDigest = argsDigestOf(arguments),
            createdAtMs = System.currentTimeMillis(),
        )
    }

    private fun beginExitWait(requestGeneration: Int) {
        setOpState(EngineOpState.AWAITING_EXIT)
        awaitExitForStart(requestGeneration)
    }

    /** F3: exit-wait half of [beginExitWait] — the caller owns the phase transition order. */
    private fun awaitExitForStart(requestGeneration: Int) {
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
        if (!runtimeArgs.persist(pendingStart.arguments)) {
            fail("Не удалось сохранить аргументы запуска ByeDPI")
            return
        }
        statusQueryId++ // invalidate in-flight status queries (today's engineStatusQueryId++)
        runStartedAt = System.currentTimeMillis()
        runProfileKey = pendingStart.profileKey
        val dispatchLine = pendingStart.line
        val ticket = makeDispatchTicket(
            pendingStart.arguments,
            dispatchLine,
            RunRole.NORMAL,
            profileKey = runProfileKey,
            strategyId = pendingStart.strategyId,
        )
        if (!persistPreparedTicket(ticket)) {
            runtimeArgs.clear()
            fail("Не удалось сохранить билет запуска ByeDPI")
            return
        }
        pendingDispatchTicket = ticket
        offerDispatched(ticket)
        pendingRunContext = EngineRunContext.create(
            runId = 0L,
            role = ticket.role,
            line = dispatchLine.orEmpty(),
            strategyId = ticket.config.let { (it as ConfigIdentity.LegacyV1).strategyId },
            profileKey = runProfileKey,
            arguments = pendingStart.arguments,
            startedAtMs = runStartedAt,
        )
        try {
            engineClient.start(pendingStart.arguments, encodeDispatchTicket(ticket))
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
        stopEngineDispatched = true
        try {
            dispatchStopCommand()
        } catch (failure: RuntimeException) {
            stopEngineDispatched = false
            fail(failure.message ?: "Не удалось запросить остановку Proxy; повторите действие")
            return
        }
        setOpState(EngineOpState.STOPPING)
    }

    private fun clearMarkersIfEnginePhase() {
        if (markers.isPending() && markers.isEnginePhase()) markers.clear()
    }

    /** Review finding F-C: the run's dispatch context is spent at terminal — a later
     *  callback for a newer run must be admitted by run-id discipline, never by a stale
     *  ticket echo. */
    private fun spendDispatchContext() {
        runtimeArgs.clear()
        clearMarkersIfEnginePhase()
        pendingDispatchTicket = null
        pendingRunContext = null
    }

    /** Q64/Q67 rollback-restore failure render: the gap reopens (expectedGapOpen) and the
     *  failure detail is kept on both error surfaces so it survives process recreation. */
    private fun renderRollbackRestoreFailure(message: String) {
        updateUi {
            it.copy(
                expectedGapOpen = true,
                pendingTransition = false,
                proxyError = message,
                validationError = message,
            )
        }
    }

    private fun fail(reason: String) {
        // A dead operation drops its queued selection snapshot (Q67 invariant).
        clearStagedSelection()
        if (switchActive) {
            recordSwitchTransition("FAILED", expectedGapOpen = false)
            clearSwitchState()
        }
        if (stableAttribution == null) attributionStatus = AttributionStatus.NONE
        // A Stop error is recoverable by retrying Stop; do not release its token before
        // the VPN/engine cascade has produced an authoritative terminal cleanup result.
        if (!stopCleanupPending) startGate.finish()
        opState = EngineOpState.FAILED
        updateUi {
            it.copy(
                proxyPhase = ProxyUiPhase.FAILED,
                proxyError = reason,
                validationError = reason,
                attributionStatus = attributionStatus,
                stableRunId = stableAttribution?.engine?.runId,
                stableConfigToken = stableAttribution?.engine?.config?.let(::configIdentityToken),
                pendingTransition = false,
            )
        }
    }

    // ---------- SWITCHING_STRATEGY (CT-I05-3.2, STEP-I05-3.1(d)) ----------

    private fun advanceSwitch() {
        if (explicitSwitchTarget) {
            val target = switchTarget ?: run {
                abortSwitch("Выбранная стратегия потеряна")
                return
            }
            switchAttempts++
            freezeStartSnapshot(target.arguments, target.state.strategyLine)
            setOpState(EngineOpState.VALIDATING)
            val requestGeneration = generation
            validation.validate(target.arguments) { accepted, error ->
                onSwitchValidationResult(requestGeneration, target, accepted, error)
            }
            return
        }
        if (switchAttempts >= MAX_SWITCH_ATTEMPTS) {
            abortSwitch("Не удалось подобрать рабочую стратегию: проверенные кандидаты исчерпаны")
            return
        }
        val target = ladder.nextTarget(switchExcluded)
        if (target == null) {
            abortSwitch("Нет доступной стратегии для переключения")
            return
        }
        val frozenTarget = target.copy(
            arguments = target.arguments.toList(),
            state = target.state.copy(hostlistDomains = target.state.hostlistDomains.toList()),
        )
        switchAttempts++
        switchTarget = frozenTarget
        freezeStartSnapshot(frozenTarget.arguments, frozenTarget.state.strategyLine)
        setOpState(EngineOpState.VALIDATING)
        val requestGeneration = generation
        validation.validate(frozenTarget.arguments) { accepted, error ->
            onSwitchValidationResult(requestGeneration, frozenTarget, accepted, error)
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
            if (explicitSwitchTarget) {
                // Q67 (CT-I06-2.13): an invalid explicit row selection never silently
                // advances to another pool candidate — abort back to the incumbent.
                abortSwitch("Выбранная стратегия «${target.label}» отклонена: ${error ?: "ошибка валидации"}")
                return false
            }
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
        switchToAlias = strategyHashOf(target.state.strategyLine.orEmpty()).take(12)
        recordSwitchTransition("TARGET_SELECTED", expectedGapOpen = false)
        updateUi { it.copy(expectedGapOpen = true) }
        recordSwitchTransition("GAP_OPEN", expectedGapOpen = true)
        switchStopDispatched = true
        statusQueryId++
        try {
            dispatchStopCommand()
        } catch (failure: RuntimeException) {
            abortSwitch(failure.message ?: "Не удалось запросить остановку ByeDPI для переключения")
            return false
        }
        setOpState(EngineOpState.STOPPING)
        return true
    }

    /**
     * INV7 «every explicit Stop caller receives a fresh acknowledgement» + «a timeout is
     * not a terminal outcome until owner cleanup/termination is authoritative»: dispatch
     * the engine stop carrying a request id the service echoes in every acknowledgement.
     * Once the correlated phase ack is in, the stop edge settles exactly once — by the
     * correlated terminal, or by authoritative engine-process exit ([armStopExitFallback]).
     */
    private fun dispatchStopCommand() {
        pendingStopRequestId = ++stopRequestIdCounter
        engineClient.stop(requireNotNull(pendingStopRequestId))
    }

    /**
     * Second settling edge for the commanded stop: the service's stop-deadline kill
     * exits the isolated process with no terminal callback at all. The process exit is
     * authoritative termination (never an inferred timeout), so it settles the stop edge
     * when the correlated terminal never arrives.
     */
    private fun armStopExitFallback(stopRequestId: Long) {
        val waitGeneration = ++stopExitFallbackGeneration
        exitWait.awaitExit(
            onExited = {
                if (waitGeneration != stopExitFallbackGeneration) return@awaitExit
                if (pendingStopRequestId != stopRequestId) return@awaitExit
                pendingStopRequestId = null
                stopExitFallbackGeneration++
                applyEngineTerminal(EngineResults.ENGINE_STOPPED, activeRunId, null)
            },
            onTimeout = {
                // Not a terminal (INV7): the correlated ack may still arrive.
            },
        )
    }

    /** Validation-phase abort: the old strategy is still running — back to READY with a notice. */
    private fun abortSwitch(reason: String) {
        recordSwitchTransition("ABORTED", expectedGapOpen = false)
        clearSwitchState()
        startGate.finish()
        setOpState(EngineOpState.READY)
        updateUi { it.copy(proxyError = reason, validationError = reason) }
    }

    /** Clears transaction identity without publishing an intermediate UI projection (Q67 handoff). */
    private fun resetSwitchTransaction() {
        switchActive = false
        switchStopDispatched = false
        switchPromoted = false
        switchRollingBack = false
        switchTarget = null
        explicitSwitchTarget = false
        switchExcluded = emptyList()
        switchAttempts = 0
        switchTxId = null
        switchStartedAtMs = 0L
        switchFromAlias = null
        switchToAlias = null
    }

    private fun clearSwitchState() {
        resetSwitchTransaction()
        updateUi {
            it.copy(
                expectedGapOpen = false,
                pendingTransition = false,
                nextActionAdmission = null,
            )
        }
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
        runProfileKey = pendingStart.profileKey
        val ticket = makeDispatchTicket(
            target.arguments,
            pendingStart.line,
            RunRole.NORMAL,
            profileKey = runProfileKey,
            strategyId = pendingStart.strategyId,
        )
        if (!persistPreparedTicket(ticket)) {
            beginRollback("Не удалось сохранить билет целевой стратегии")
            return
        }
        pendingDispatchTicket = ticket
        offerDispatched(ticket)
        pendingRunContext = EngineRunContext.create(
            runId = 0L,
            role = ticket.role,
            line = target.state.strategyLine,
            strategyId = ticket.config.let { (it as ConfigIdentity.LegacyV1).strategyId },
            profileKey = runProfileKey,
            arguments = target.arguments,
            startedAtMs = runStartedAt,
        )
        try {
            engineClient.start(target.arguments, encodeDispatchTicket(ticket))
        } catch (failure: RuntimeException) {
            beginRollback(failure.message ?: "Не удалось запустить целевую стратегию")
            return
        }
        pendingStart = pendingStart.copy(arguments = target.arguments)
        setOpState(EngineOpState.STARTING)
    }

    /**
     * Q67 receipt discipline (CT-I06-2.13): a duplicate incumbent READY is accepted only
     * as an idempotent receipt — it must never advance or promote the queued target. Only
     * the staged target's own dispatch receipt (role NORMAL, target argv + line) promotes.
     */
    private fun switchTargetReceiptMatches(ticket: DispatchTicket, context: EngineRunContext): Boolean {
        val target = switchTarget ?: return false
        return switchStopDispatched && ticket.role == RunRole.NORMAL && context.role == RunRole.NORMAL &&
            ticket.dispatchId != switchPreviousDispatchTicket?.dispatchId &&
            ticket.argsDigest == argsDigestOf(target.arguments) &&
            context.argsDigest == ticket.argsDigest && context.strategyLine == target.state.strategyLine
    }

    /** Target READY promotes only after SessionState and the matching run receipt both commit. */
    private fun promoteSwitch(ticket: DispatchTicket, context: EngineRunContext, runId: Long): Boolean {
        val target = switchTarget ?: return false
        if (!switchTargetReceiptMatches(ticket, context)) return false
        if (!runCatching { sessionState.persist(target.state) }.getOrDefault(false)) {
            beginRollback("Не удалось сохранить состояние целевой стратегии")
            return false
        }
        val committedTicket = commitReadyTicket(ticket, runId)
        if (committedTicket == null) {
            beginRollback("Не удалось подтвердить запуск целевой стратегии")
            return false
        }
        switchPromoted = true
        publishStableAttribution(committedTicket, context, runId, emitReadyEvent = true)
        updateUi {
            it.copy(
                activeStrategy = ActiveStrategy(
                    line = target.state.strategyLine,
                    label = target.label,
                    arguments = target.arguments,
                ),
                activeArgumentsValidated = true,
                selectedHostlistDomains = target.state.hostlistDomains.toList(),
                // Q67: the health-gap closes at promote — the target is healthy now. The
                // rollback watch stays armed independently until an explicit command,
                // Stop, rollback completion, or engine-down hands ownership over.
                expectedGapOpen = false,
                proxyError = null,
                validationError = "",
                // Resolve this switch's Accepted notice, but keep any later rejected
                // request visible; only a fresh command may hand the rollback watch to
                // a new transaction after this matching READY.
                nextActionAdmission = it.nextActionAdmission.takeUnless { admission ->
                    admission is NextAdmission.Accepted && admission.operationId == switchTxId
                },
            )
        }
        recordSwitchTransition("COMMITTED", expectedGapOpen = false, extras = mapOf("statePersisted" to "true"))
        return true
    }

    /** CT-I06-1.4: RunJournal writes only the immutable dispatched context, never current UI/prefs. */
    private fun journalTerminal(result: RunResult) {
        val journal = runJournal ?: return
        val context = pendingRunContext ?: return // ticket-only cold adoption has no trusted raw line
        if (attributionStatus != AttributionStatus.VERIFIED || stableAttribution?.engine?.runId != context.runId) return
        if (context.runId != activeRunId) return
        val line = context.strategyLine ?: return
        val profile = context.profileKey ?: return
        val strategyId = (context.config as? ConfigIdentity.LegacyV1)?.strategyId ?: return
        val ok = runCatching {
            journal.record(
                runId = context.runId,
                line = line,
                profileKey = profile,
                startedAt = context.startedAtMs,
                result = result,
                strategyId = strategyId,
            )
        }.getOrDefault(false)
        if (!ok && result == RunResult.READY) {
            updateUi { it.copy(validationError = "Стратегия запущена, но журнал запуска не удалось сохранить") }
        }
    }

    /**
     * F-01 rollback: persist the outcome (previous SessionState restored), restart
     * the previous materialized argv exactly once; a second failure ends engine-down.
     * The window stays open across the rollback restart and closes with the switch.
     */
    private fun beginRollback(reason: String) {
        if (switchRollingBack) return
        // Q67 invariant: the rollback restores exactly the incumbent — any queued
        // (staged) selection is dropped here and must be re-selected explicitly.
        clearStagedSelection()
        clearStableAttribution(AttributionStatus.UNVERIFIED)
        updateUi {
            it.copy(
                stableRunId = null,
                stableConfigToken = null,
                attributionStatus = AttributionStatus.UNVERIFIED,
                expectedGapOpen = true,
                pendingTransition = true,
                nextActionAdmission = null,
            )
        }
        switchRollingBack = true
        if (switchPreviousArgs.isEmpty()) {
            finalSwitchFailure(
                "$reason; нет прошлой стратегии для отката",
                engineDownKnown = terminalObserved,
            )
            return
        }
        switchToAlias = switchFromAlias
        // A post-READY failure must reopen the same guard window before rollback dispatch.
        recordSwitchTransition("ROLLBACK_STARTED", expectedGapOpen = uiState.expectedGapOpen)
        val previousState = switchPreviousState
        val incumbentRestored = previousState != null &&
            runCatching { sessionState.persist(previousState) }.getOrDefault(false)
        if (!incumbentRestored) {
            clearStableAttribution(AttributionStatus.UNVERIFIED)
            renderRollbackRestoreFailure("$reason; не удалось восстановить сохранённую стратегию")
            finalSwitchFailure(
                "$reason; не удалось восстановить сохранённую стратегию",
                engineDownKnown = terminalObserved,
            )
            return
        }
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
            finalSwitchFailure("Не удалось восстановить аргументы прошлой стратегии", engineDownKnown = true)
            return
        }
        statusQueryId++
        runStartedAt = System.currentTimeMillis()
        val previousContext = switchPreviousRunContext
        val previousTicket = switchPreviousDispatchTicket
        val previousConfig = previousContext?.config ?: previousTicket?.config
        val previousLine = previousContext?.strategyLine ?: switchPreviousState?.strategyLine?.takeIf { candidate ->
            val identity = previousConfig as? ConfigIdentity.LegacyV1
            identity != null && strategyHashOf(candidate) == identity.strategyHash
        }
        runProfileKey = previousContext?.profileKey ?: (previousConfig as? ConfigIdentity.LegacyV1)?.profileKey
        val strategyId = (previousConfig as? ConfigIdentity.LegacyV1)?.strategyId
            ?: switchPreviousState?.strategyLine?.let(strategyIdProvider)
            ?: STRATEGY_ID_CUSTOM
        val ticket = makeDispatchTicket(
            previousArgs,
            previousLine,
            RunRole.ROLLBACK,
            profileKey = runProfileKey,
            strategyId = strategyId,
            configIdentity = previousConfig,
        )
        if (!persistPreparedTicket(ticket)) {
            finalSwitchFailure("Не удалось сохранить билет отката", engineDownKnown = true)
            return
        }
        pendingDispatchTicket = ticket
        offerDispatched(ticket)
        pendingRunContext = EngineRunContext(
            runId = 0L,
            role = RunRole.ROLLBACK,
            config = ticket.config,
            argsDigest = ticket.argsDigest,
            startedAtMs = runStartedAt,
            profileKey = runProfileKey,
            strategyLine = previousLine,
        )
        try {
            engineClient.start(previousArgs, encodeDispatchTicket(ticket))
        } catch (failure: RuntimeException) {
            finalSwitchFailure(failure.message ?: "Не удалось перезапустить прошлую стратегию")
            return
        }
        pendingStart = pendingStart.copy(arguments = previousArgs)
        setOpState(EngineOpState.STARTING)
    }

    private fun completeRollback(ticket: DispatchTicket, context: EngineRunContext, runId: Long) {
        val previousArgs = switchPreviousArgs
        val previousLabel = switchPreviousLabel
        val previousState = switchPreviousState
        val previousLine = previousState?.strategyLine
        val restored = previousState != null && runCatching { sessionState.persist(previousState) }.getOrDefault(false)
        if (!restored) {
            clearStableAttribution(AttributionStatus.UNVERIFIED)
            renderRollbackRestoreFailure("Не удалось подтвердить сохранение прошлой стратегии")
            recordSwitchTransition(
                "ROLLBACK_PENDING",
                expectedGapOpen = true,
                extras = mapOf("statePersisted" to "false"),
            )
            setOpState(EngineOpState.READY)
            return // keep the Q64 owner watch armed; only explicit Stop or terminal failure closes it
        }

        // Caller admission guarantees this is the matching ROLLBACK ticket; target
        // receipts are rejected before this reducer is entered.
        val committedTicket = commitReadyTicket(ticket, runId)
        if (committedTicket == null) {
            // Engine READY plus restored SessionState is not enough: without a durable
            // matching rollback receipt attribution is unverified and Q64 stays owned.
            clearStableAttribution(AttributionStatus.UNVERIFIED)
            renderRollbackRestoreFailure("Прошлая стратегия запущена, но подтверждение не сохранено")
            recordSwitchTransition(
                "ROLLBACK_PENDING",
                expectedGapOpen = true,
                extras = mapOf("commitProof" to "false", "statePersisted" to "true"),
            )
            return
        }
        publishStableAttribution(committedTicket, context, runId, emitReadyEvent = true)
        recordSwitchTransition(
            "ROLLED_BACK",
            expectedGapOpen = false,
            extras = mapOf("commitProof" to "true", "statePersisted" to "true"),
        )
        clearSwitchState()
        updateUi {
            it.copy(
                activeStrategy = ActiveStrategy(
                    line = previousLine,
                    label = previousLabel,
                    arguments = previousArgs,
                ),
                activeArgumentsValidated = true,
                selectedHostlistDomains = previousState?.hostlistDomains?.toList() ?: it.selectedHostlistDomains,
                proxyError = it.proxyError ?: "Переключение не удалось; восстановлена прошлая стратегия",
                validationError = "",
            )
        }
    }

    private fun finalSwitchFailure(reason: String, engineDownKnown: Boolean = false) {
        if (!engineDownKnown) {
            // Timeout or ambiguous dispatch failure is not a terminal rollback result.
            // Keep the watch and token; only explicit Stop or a later matching rollback
            // READY/terminal may settle this owner.
            clearStableAttribution(AttributionStatus.UNVERIFIED)
            recordSwitchTransition("ROLLBACK_PENDING", expectedGapOpen = true)
            setOpState(EngineOpState.FAILED)
            updateUi {
                it.copy(
                    stableRunId = null,
                    stableConfigToken = null,
                    attributionStatus = AttributionStatus.UNVERIFIED,
                    expectedGapOpen = true,
                    pendingTransition = false,
                    proxyError = reason,
                    validationError = reason,
                )
            }
            return
        }
        recordSwitchTransition("FAILED", expectedGapOpen = false, extras = mapOf("engineDown" to "true"))
        clearSwitchState()
        fail(reason)
    }

    /** Emits only typed, privacy-safe switch outcomes; never includes validator/error text. */
    private fun recordSwitchTransition(
        phase: String,
        expectedGapOpen: Boolean,
        extras: Map<String, String> = emptyMap(),
    ) {
        val txId = switchTxId ?: return
        val now = System.currentTimeMillis()
        telemetrySink?.offer(
            TelemetryEvent(
                type = TelemetryEventType.SWITCH_TRANSITION,
                timestampMs = now,
                txId = txId,
                runId = stableAttribution?.engine?.runId ?: activeRunId.takeIf { it > 0L },
                phase = phase,
                payload = buildMap {
                    put("outcome", phase)
                    put("expectedGapOpen", expectedGapOpen.toString())
                    put("latencyMs", (now - switchStartedAtMs).coerceAtLeast(0L).toString())
                    switchFromAlias?.let { put("fromAlias", it) }
                    switchToAlias?.let { put("toAlias", it) }
                    putAll(extras)
                },
            ),
        )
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

    /** Re-publishes the unchanged projection — used where a rejection must still refresh observers. */
    private fun notifyListeners() {
        for (listener in listeners.toList()) listener(uiState)
    }

    private companion object {
        val STOP_DOMAIN = setOf(
            EngineOpState.STOPPING,
            EngineOpState.AWAITING_VPN_TERMINAL,
            EngineOpState.RESUMING_CASCADE,
        )

        /** Plain-start phases before the engine start command is dispatched. */
        val PRE_DISPATCH_START_PHASES = setOf(
            EngineOpState.VALIDATING,
            EngineOpState.AWAITING_EXIT,
            EngineOpState.PERSISTING,
        )

        /** Defensive bound for the skip loop; the ladder itself returns null when exhausted. */
        const val MAX_SWITCH_ATTEMPTS = 64
    }
}
