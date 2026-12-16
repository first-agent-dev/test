package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunJournal
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RunResult
import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.CascadeMarkersPort
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.EngineClientPort
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.ExitWaitPort
import io.github.firstagentdev.byezapret.LadderPort
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.RuntimeArgsPort
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.SwitchTarget
import io.github.firstagentdev.byezapret.ValidationPort
import io.github.firstagentdev.byezapret.VpnCascadePort
import io.github.firstagentdev.byezapret.VpnModeService
import io.github.firstagentdev.byezapret.VpnUiPhase
import io.github.firstagentdev.byezapret.decodeDispatchTicket
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import io.github.firstagentdev.byezapret.TelemetrySink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RED-first oracle for CT-I05-2.1..2.3 (SLICE-I05-2): the transition table, guards,
 * the single-client start/stop sequences (incl. the persisted proxy stop-cascade),
 * sticky-state replay and the ported DpiControllerTest oracles.
 */
class EngineOrchestratorTest {

    // ---------- fakes (synchronous, no Android types, shared call-order log) ----------

    private class FakeEngineClient(private val order: MutableList<String>) : EngineClientPort {
        val calls = mutableListOf<String>()
        var lastArgs: List<String> = emptyList()
        var lastQueryId: Long = -1L
        var lastDispatchTicketJson: String? = null
        override fun start(arguments: List<String>) {
            calls += "start"; order += "start"; lastArgs = arguments
        }
        override fun start(arguments: List<String>, dispatchTicketJson: String?) {
            start(arguments)
            lastDispatchTicketJson = dispatchTicketJson
        }
        override fun stop() { calls += "stop"; order += "stop" }
        override fun queryStatus(queryId: Long) {
            calls += "queryStatus"; order += "queryStatus"; lastQueryId = queryId
        }
    }

    private class FakeValidation(
        private val order: MutableList<String>,
        private val autoRespond: Boolean = true,
        private val accepted: Boolean = true,
        private val error: String? = null,
    ) : ValidationPort {
        val calls = mutableListOf<List<String>>()
        var pending: ((Boolean, String?) -> Unit)? = null
        override fun validate(arguments: List<String>, onResult: (Boolean, String?) -> Unit) {
            calls += arguments; order += "validate"
            if (autoRespond) onResult(accepted, error) else pending = onResult
        }
    }

    private class SyncExitWait(private val order: MutableList<String>, alive: Boolean) : ExitWaitPort {
        private val alive = alive
        override fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit) {
            order += "awaitExit"
            if (alive) onTimeout() else onExited()
        }
    }

    private class FakeRuntimeArgs(private val order: MutableList<String>) : RuntimeArgsPort {
        val calls = mutableListOf<String>()
        var persistResult = true
        override fun persist(arguments: List<String>): Boolean {
            calls += "persist"; order += "persist"
            return persistResult
        }
        override fun clear() { calls += "clearArgs"; order += "clearArgs" }
    }

    private class FakeMarkers : CascadeMarkersPort {
        val log = mutableListOf<String>()
        var pending = false
        var enginePhase = false
        var persistResult = true
        var markResult = true
        override fun persistStopMarkers(): Boolean {
            log += "persistMarkers"
            if (persistResult) { pending = true; enginePhase = false }
            return persistResult
        }
        override fun markEnginePhase(): Boolean {
            log += "markEnginePhase"
            if (markResult) enginePhase = true
            return markResult
        }
        override fun clear() {
            log += "clearMarkers"; pending = false; enginePhase = false
        }
        override fun isPending(): Boolean = pending
        override fun isEnginePhase(): Boolean = enginePhase
    }

    private class FakeVpn : VpnCascadePort {
        var queries = 0
        var stops = 0
        override fun queryStatus() { queries++ }
        override fun stop() { stops++ }
    }

    /** Per-call scripted validation: consumed results first, then held as pending. */
    private class QueueValidation(private val order: MutableList<String>) : ValidationPort {
        val results = ArrayDeque<Pair<Boolean, String?>>()
        val calls = mutableListOf<List<String>>()
        var pending: ((Boolean, String?) -> Unit)? = null
        override fun validate(arguments: List<String>, onResult: (Boolean, String?) -> Unit) {
            calls += arguments
            order += "validate"
            val next = results.removeFirstOrNull()
            if (next == null) pending = onResult else onResult(next.first, next.second)
        }
    }

    private class FakeLadder : LadderPort {
        val targets = ArrayDeque<SwitchTarget>()
        var exhausted = false
        val excludedSeen = mutableListOf<List<String>>()
        override fun nextTarget(excluded: List<String>): SwitchTarget? {
            excludedSeen += excluded
            if (exhausted) return null
            return targets.removeFirstOrNull()
        }
    }

    private class FakeJournalPersistence : JsonPayloadPersistence {
        var raw: String? = null
        var failWrites = false
        override fun read(): String? = raw
        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            raw = rawJson
            return true
        }
    }

    private class FakeSessionState : SessionStatePort {
        var current: SessionState? = null
        val persisted = mutableListOf<SessionState>()
        override fun current(): SessionState? = current
        override fun persist(state: SessionState): Boolean {
            persisted += state
            current = state
            return true
        }
    }

    private class Fixture(
        validation: ValidationPort? = null,
        exitWait: ExitWaitPort? = null,
        ladder: FakeLadder = FakeLadder(),
        sessionState: FakeSessionState = FakeSessionState(),
        scriptedValidation: List<Pair<Boolean, String?>>? = null,
        holdValidation: Boolean = false,
    ) {
        val order = mutableListOf<String>()
        val engine = FakeEngineClient(order)
        val markers = FakeMarkers()
        val vpn = FakeVpn()
        val args = FakeRuntimeArgs(order)
        val ladderFake = ladder
        val sessionFake = sessionState
        val journalPersistence = FakeJournalPersistence()
        val journal = RunJournal(journalPersistence)
        val telemetryEvents = mutableListOf<TelemetryEvent>()
        private val telemetrySink = object : TelemetrySink {
            override fun offer(event: TelemetryEvent): TelemetryOfferResult {
                telemetryEvents += event
                return TelemetryOfferResult.ACCEPTED
            }
        }
        var validationFake: FakeValidation? = null
        val orchestrator: EngineOrchestrator

        init {
            val effectiveValidation: ValidationPort = when {
                validation != null -> validation
                scriptedValidation != null -> QueueValidation(order).also { queue ->
                    queue.results.addAll(scriptedValidation)
                    validationFake = null
                }
                holdValidation -> FakeValidation(order, autoRespond = false).also { validationFake = it }
                else -> FakeValidation(order, autoRespond = true, accepted = true)
                        .also { validationFake = it }
            }
            if (validation != null) validationFake = validation as? FakeValidation
            orchestrator = EngineOrchestrator(
                engineClient = engine,
                validation = effectiveValidation,
                exitWait = exitWait ?: SyncExitWait(order, alive = false),
                runtimeArgs = args,
                markers = markers,
                vpn = vpn,
                ladder = ladder,
                sessionState = sessionState,
                runJournal = journal,
                telemetrySink = telemetrySink,
                profileKeyProvider = { PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test") },
            )
        }

        /** Drives the fixture to READY via the pre-validated start path. */
        fun ready(runId: Long, queryId: Long? = null): Boolean = result(ByedpiEngineService.RESULT_READY, runId, queryId = queryId)

        fun result(resultCode: Int, runId: Long, error: String? = null, queryId: Long? = null): Boolean {
            val ticket = decodeDispatchTicket(engine.lastDispatchTicketJson)
            return orchestrator.onEngineResult(
                resultCode,
                runId = runId,
                error = error,
                queryId = queryId,
                dispatchId = ticket?.dispatchId,
                argsDigest = ticket?.argsDigest,
            )
        }

        fun reachReady(runId: Long = 1L, arguments: List<String> = listOf("--port", "1080")) {
            require(orchestrator.requestStart(arguments, preValidated = true))
            ready(runId)
            check(orchestrator.opState == EngineOpState.READY) { "fixture not READY: ${orchestrator.opState}" }
        }
    }

    // ---------- CT-I05-2.2: start sequence ----------

    @Test
    fun startSequenceValidatesPersistsAndStartsInOrder() {
        val f = Fixture()
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))
        assertEquals(listOf("validate", "awaitExit", "persist", "start"), f.order)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STARTING, f.orchestrator.uiState.proxyPhase)
        assertEquals(listOf("--port", "1080"), f.engine.lastArgs)
        assertEquals(AttributionStatus.PENDING, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.pendingTransition)
        val ticket = decodeDispatchTicket(f.engine.lastDispatchTicketJson)
        assertTrue("Each dispatched run must carry its frozen ticket", ticket != null)
        assertTrue(f.orchestrator.onEngineResult(
            ByedpiEngineService.RESULT_READY,
            runId = 1L,
            dispatchId = ticket!!.dispatchId,
            argsDigest = ticket.argsDigest,
        ))
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(1L, f.orchestrator.uiState.stableRunId)
        assertFalse(f.orchestrator.uiState.pendingTransition)
    }

    @Test
    fun startWithPreValidatedArgumentsSkipsValidation() {
        val validation = FakeValidation(mutableListOf(), autoRespond = true, accepted = true)
        val f = Fixture(validation = validation)
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        assertTrue("pre-validated start must not invoke the validator", validation.calls.isEmpty())
        assertEquals(listOf("awaitExit", "persist", "start"), f.order)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
    }

    @Test
    fun validationFailureAbortsBeforeStopWithTypedReason() {
        val validation = FakeValidation(mutableListOf(), autoRespond = true, accepted = false, error = "недопустимый флаг")
        val f = Fixture(validation = validation)
        // requestStart returns admission (false = Busy only); a synchronous rejection
        // completes as FAILED inside the call.
        assertTrue(f.orchestrator.requestStart(listOf("--bogus")))
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.FAILED, f.orchestrator.uiState.proxyPhase)
        assertEquals("недопустимый флаг", f.orchestrator.uiState.validationError)
        assertTrue("engine must not start after a rejected validation", f.engine.calls.none { it == "start" })
        assertTrue("no persist after a rejected validation", f.args.calls.isEmpty())
    }

    @Test
    fun staleValidationAfterNewerStopIsRejected() {
        val validation = FakeValidation(mutableListOf(), autoRespond = false)
        val f = Fixture(validation = validation)
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))
        assertEquals(EngineOpState.VALIDATING, f.orchestrator.opState)

        // A newer operation (Stop) invalidates the in-flight generation.
        assertTrue(f.orchestrator.requestStop())
        val callback = validation.pending!!
        callback(true, null)

        assertTrue("stale validation must not start the engine", f.engine.calls.none { it == "start" })
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
    }

    // ---------- guards: stale runId/queryId, STOPPING protection ----------

    @Test
    fun staleRunIdAndStatusQueryCallbacksAreRejected() {
        val f = Fixture()
        val id1 = f.orchestrator.requestStatusQuery()
        val id2 = f.orchestrator.requestStatusQuery()
        assertEquals(id1 + 1, id2)

        // Stale queryId is dropped.
        assertFalse(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 1, queryId = id1))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)

        // Current queryId applies.
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 1, queryId = id2))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // A callback from an older run is dropped (shouldApplyEngineCallback discipline).
        assertFalse(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPED, runId = 0))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // The current run's terminal applies.
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPED, runId = 1))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
    }

    @Test
    fun startingNeverOverwritesActiveStopCascade() {
        val f = Fixture()
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 1))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        assertTrue(f.orchestrator.requestStop())
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)

        // Ported DpiControllerTest oracle: STARTING/RUNNING never overwrites an active stop.
        assertFalse(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STARTING, runId = 1))
        assertFalse(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 1))
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPING, f.orchestrator.uiState.proxyPhase)

        // The engine's own STOPPING callback still applies.
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, runId = 1))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
    }

    // ---------- CT-I05-2.2: stop-cascade (VPN before engine) ----------

    @Test
    fun stopCascadeStopsVpnBeforeEngineAndClearsMarkers() {
        val f = Fixture()
        assertTrue(f.orchestrator.requestStop())
        assertTrue("markers persisted before dispatch", f.markers.log.contains("persistMarkers"))
        assertEquals(1, f.vpn.queries)
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPING, f.orchestrator.uiState.proxyPhase)

        // VPN is up → REQUEST_VPN_STOP (proxyCascadeAction: READY → REQUEST_VPN_STOP).
        assertTrue(f.orchestrator.onVpnCascadeResult(VpnModeService.RESULT_READY))
        assertEquals(1, f.vpn.stops)
        assertTrue("engine stop must wait for the VPN terminal", f.engine.calls.none { it == "stop" })

        // Repeated explicit Stop is the recovery action and must not duplicate markers.
        assertTrue(f.orchestrator.requestStop())
        assertEquals("repeated stop must not rewrite persisted markers", 1, f.markers.log.count { it == "persistMarkers" })

        // VPN terminal → STOP_PROXY → engine stop.
        assertTrue(f.orchestrator.onVpnCascadeResult(VpnModeService.RESULT_STOPPED))
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertTrue(f.markers.enginePhase)
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        // Mutation oracle: markers must survive until the engine terminal arrives.
        assertTrue("markers must stay persisted while the engine stop is in flight", f.markers.pending)

        // Engine terminal clears markers + runtime args and lands in IDLE.
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPED, runId = 0))
        assertTrue(f.markers.log.contains("clearMarkers"))
        assertFalse(f.markers.pending)
        assertTrue(f.args.calls.contains("clearArgs"))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
    }

    @Test
    fun stopCascadeSkipsVpnStopWhenVpnAlreadyDown() {
        val f = Fixture()
        assertTrue(f.orchestrator.requestStop())
        // VPN already terminal → STOP_PROXY immediately, no VPN stop request.
        assertTrue(f.orchestrator.onVpnCascadeResult(VpnModeService.RESULT_STOPPED))
        assertEquals(0, f.vpn.stops)
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
    }

    // ---------- verbatim failure strings (behavior-preserving) ----------

    @Test
    fun failurePathsSurfaceVerbatimErrors() {
        run {
            val f = Fixture(exitWait = SyncExitWait(mutableListOf(), alive = true))
            assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))
            assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
            assertEquals("Изолированный процесс ByeDPI не завершился перед повторным запуском", f.orchestrator.uiState.validationError)
        }
        run {
            val f = Fixture()
            f.args.persistResult = false
            assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))
            assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
            assertEquals("Не удалось сохранить аргументы запуска ByeDPI", f.orchestrator.uiState.validationError)
            assertTrue(f.engine.calls.none { it == "start" })
        }
        run {
            val f = Fixture()
            f.markers.persistResult = false
            assertFalse(f.orchestrator.requestStop())
            assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
            assertEquals("Не удалось сохранить ожидающую остановку VPN", f.orchestrator.uiState.validationError)
            assertEquals(0, f.vpn.queries)
        }
        run {
            val f = Fixture()
            f.markers.markResult = false
            assertTrue(f.orchestrator.requestStop())
            assertTrue(f.orchestrator.onVpnCascadeResult(VpnModeService.RESULT_STOPPED))
            assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
            assertEquals("VPN остановлен, но состояние каскада не сохранено; повторите остановку Proxy", f.orchestrator.uiState.validationError)
            assertTrue(f.engine.calls.none { it == "stop" })
        }
    }

    // ---------- single-flight ----------

    @Test
    fun busyStartIsRejectedNotQueued() {
        val validation = FakeValidation(mutableListOf(), autoRespond = false)
        val f = Fixture(validation = validation)
        assertTrue(f.orchestrator.requestStart(listOf("--a")))
        assertFalse("second start during VALIDATING must be rejected, never queued", f.orchestrator.requestStart(listOf("--b")))
        assertEquals(1, validation.calls.size)
    }

    // ---------- CT-I05-2.3: sticky state & observers ----------

    @Test
    fun stickyStateReplaysToNewSubscriber() {
        val f = Fixture()
        val firstStates = mutableListOf<DpiUiState>()
        val firstListener: (DpiUiState) -> Unit = { firstStates += it }
        f.orchestrator.attachListener(firstListener)
        f.orchestrator.setPreset(ActiveStrategy(label = "Сохранённая пресет-строка", arguments = listOf("-s 2")), validated = true)
        f.orchestrator.detachListener(firstListener)

        // State moves while the view is detached (Activity recreation).
        f.orchestrator.onVpnPhase(VpnUiPhase.RUNNING)
        f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 3)

        val recreated = mutableListOf<DpiUiState>()
        f.orchestrator.attachListener { recreated += it }

        assertEquals(1, recreated.size)
        val last = recreated.last()
        assertEquals(ProxyUiPhase.RUNNING, last.proxyPhase)
        assertEquals(VpnUiPhase.RUNNING, last.vpnPhase)
        assertEquals("Сохранённая пресет-строка", last.activeStrategy.label)
    }

    @Test
    fun setPresetAndVpnPhaseUpdateRenderState() {
        val f = Fixture()
        val states = mutableListOf<DpiUiState>()
        f.orchestrator.attachListener { states += it }
        f.orchestrator.onVpnPhase(VpnUiPhase.RUNNING)
        f.orchestrator.setPreset(ActiveStrategy(line = "pool-03", label = "pool-03", arguments = listOf("--fake-sni", "google.com")), validated = true, warning = "w")
        val last = states.last()
        assertEquals(VpnUiPhase.RUNNING, last.vpnPhase)
        assertEquals("pool-03", last.activeStrategy.line)
        assertEquals("pool-03", last.activeStrategy.label)
        assertEquals(listOf("--fake-sni", "google.com"), last.activeStrategy.arguments)
        assertTrue(last.activeArgumentsValidated)
        assertEquals("w", last.validationError)
    }

    // ---------- CT-I05-2.4: cold start / adopt / resume ----------

    @Test
    fun coldStartAdoptsRunningEngineFromQueryStatus() {
        val f = Fixture()
        f.orchestrator.coldStart()
        assertEquals(listOf("queryStatus"), f.engine.calls)
        val id = f.engine.lastQueryId
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 9, queryId = id))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.RUNNING, f.orchestrator.uiState.proxyPhase)
    }

    @Test
    fun coldStartReportsDeadProcessAsNotRunning() {
        val f = Fixture()
        f.orchestrator.coldStart()
        val id = f.engine.lastQueryId
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPED, runId = 0, queryId = id))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
        assertTrue(f.args.calls.contains("clearArgs"))
    }

    @Test
    fun coldStartWithPendingCascadeMarkersResumesCascade() {
        val f = Fixture()
        f.markers.pending = true
        f.orchestrator.coldStart()
        assertEquals("resume must query VPN, not the engine", 0, f.engine.calls.count { it == "queryStatus" })
        assertEquals(1, f.vpn.queries)
        assertEquals(EngineOpState.RESUMING_CASCADE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPING, f.orchestrator.uiState.proxyPhase)

        // The resumed cascade completes exactly like an in-flight one.
        assertTrue(f.orchestrator.onVpnCascadeResult(VpnModeService.RESULT_STOPPED))
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPED, runId = 0))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertFalse(f.markers.pending)
    }

    // ---------- D11: NextRequested has no producer until SLICE-I05-3 ----------

    @Test
    fun nextRequestedWithoutLadderIsIgnored() {
        val f = Fixture()
        val before = f.engine.calls.toList()
        assertFalse(f.orchestrator.requestNext())
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(before, f.engine.calls)
        assertEquals(0, f.vpn.queries)
        assertTrue(f.args.calls.isEmpty())
    }

    // ---------- CT-I05-3.2: SWITCHING_STRATEGY (STEP-I05-3.1(d)) ----------

    @Test
    fun stickyStateCarriesActiveRunIdForSessionBinding() {
        // sessionRunId := the engine runId (CT-I05-3.3) — the shade/in-app feedback
        // entry points bind votes to whatever run the sticky state renders for.
        val f = Fixture()
        assertEquals(0L, f.orchestrator.uiState.activeRunId)
        f.reachReady()
        assertEquals(1L, f.orchestrator.uiState.activeRunId)
        assertTrue(f.ready(2L))
        assertEquals(2L, f.orchestrator.uiState.activeRunId)
    }


    /**
     * CT-I05-6.2 / TEST-I05-6.2 (RED): beginRollback must publish the previous strategy
     * triple IMMEDIATELY — the async exit-wait window must never keep displaying the
     * target (bug C3: old code only fixed label/args at completeRollback).
     */
    @Test
    fun beginRollbackPublishesPreviousStrategyImmediatelyNotAtCompletion() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.orchestrator.setPreset(ActiveStrategy(label = "prev-label", arguments = previousArgs), validated = true)
        f.reachReady(arguments = previousArgs)
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        // Promote made the target live — the UI shows it right now.
        assertEquals("Fake(-1)", f.orchestrator.uiState.activeStrategy.label)
        assertEquals("new-line", f.orchestrator.uiState.activeStrategy.line)
        // FAILED after READY -> beginRollback: the previous triple must be visible at once.
        assertTrue(f.result(ByedpiEngineService.RESULT_FAILED, 2L, "boom"))
        assertEquals("prev-label", f.orchestrator.uiState.activeStrategy.label)
        assertEquals("old-line", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(previousArgs, f.orchestrator.uiState.activeStrategy.arguments)
        assertEquals(previous, f.sessionFake.persisted.last())
    }

    private fun switchTarget(
        line: String = "new-line",
        arguments: List<String> = listOf("--fake", "-1"),
        label: String = "Fake(-1)",
    ) = SwitchTarget(arguments, label, SessionState(line, listOf("new.com")))

    /** CT-I06-1.5 / TEST-I06-1.5: switch edges have typed tx outcomes and honest gap consistency. */
    @Test
    fun switchRunsValidateStopExitPersistStartAndPromotesOnReady() {
        val f = Fixture()
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.reachReady()
        val target = switchTarget()
        f.ladderFake.targets += target
        assertTrue(f.orchestrator.requestNext())
        assertEquals(listOf("validate", "stop"), f.order.takeLast(2))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        // Guard window opens before engine stop (state-derived, matrix precondition).
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertEquals(target.arguments, f.engine.lastArgs)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(target.state, f.sessionFake.persisted.last())
        assertEquals("Fake(-1)", f.orchestrator.uiState.activeStrategy.label)
        assertEquals(target.arguments, f.orchestrator.uiState.activeStrategy.arguments)
        assertEquals(target.state.strategyLine, f.orchestrator.uiState.activeStrategy.line)
        assertEquals(target.arguments, f.validationFake!!.calls.last())
        val transitions = f.telemetryEvents.filter { it.type == TelemetryEventType.SWITCH_TRANSITION }
        assertEquals(listOf("STARTED", "TARGET_SELECTED", "GAP_OPEN", "COMMITTED"), transitions.map { it.phase })
        assertEquals(1, transitions.map { it.txId }.distinct().size)
        assertEquals("false", transitions.last().payload["expectedGapOpen"])
        assertEquals("COMMITTED", transitions.last().payload["outcome"])
        assertTrue(transitions.last().payload["fromAlias"].orEmpty().matches(Regex("[0-9a-f]{12}")))
        assertTrue(transitions.last().payload["toAlias"].orEmpty().matches(Regex("[0-9a-f]{12}")))
    }

    @Test
    fun switchValidationRejectSkipsToNextCandidateWithNotice() {
        val f = Fixture(scriptedValidation = listOf(false to "нет такого", true to null))
        f.reachReady()
        val first = switchTarget(line = "bad-line")
        val second = switchTarget(line = "good-line", arguments = listOf("--split", "2"))
        f.ladderFake.targets += first
        f.ladderFake.targets += second
        assertTrue(f.orchestrator.requestNext())
        assertEquals(listOf(first.state.strategyLine), f.ladderFake.excludedSeen.last())
        assertTrue(
            "skip notice expected: ${f.orchestrator.uiState.validationError}",
            f.orchestrator.uiState.validationError.contains("нет такого"),
        )
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(second.arguments, f.engine.lastArgs)
        assertTrue(f.ready(2L))
        assertEquals(second.state, f.sessionFake.persisted.last())
    }

    @Test
    fun switchAdmissionRejectsWhenNotReadyBusyOrCascadePending() {
        val idle = Fixture()
        assertFalse(idle.orchestrator.requestNext())
        assertEquals(EngineOpState.IDLE, idle.orchestrator.opState)

        val busy = Fixture(holdValidation = true)
        busy.reachReady()
        busy.ladderFake.targets += switchTarget()
        assertTrue(busy.orchestrator.requestNext())
        assertFalse("single-flight gate must reject a second tap", busy.orchestrator.requestNext())

        val cascade = Fixture()
        cascade.reachReady()
        cascade.markers.pending = true
        assertFalse(cascade.orchestrator.requestNext())
    }

    @Test
    fun failedAfterReadyDuringActiveSwitchRollsBackToLastGoodImmediately() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.reachReady(arguments = previousArgs)
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // F-01 / matrix (6): FAILED after READY while the switch operation is ACTIVE.
        assertTrue(f.result(ByedpiEngineService.RESULT_FAILED, 2L, "boom"))
        assertTrue("rollback restart must remain inside the expected-gap guard", f.orchestrator.uiState.expectedGapOpen)
        // Rollback: previous SessionState restored and previous argv restarted (bounded once).
        assertEquals(previous, f.sessionFake.persisted.last())
        assertEquals(previousArgs, f.engine.lastArgs)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(3L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(previousArgs, f.orchestrator.uiState.activeStrategy.arguments)
        val rollbackPhases = f.telemetryEvents.filter { it.type == TelemetryEventType.SWITCH_TRANSITION }.map { it.phase }
        assertTrue(rollbackPhases.contains("ROLLBACK_STARTED"))
        assertTrue(rollbackPhases.contains("ROLLED_BACK"))
        // Switch state fully cleared: the gate admits the next step again.
        f.ladderFake.targets += switchTarget(line = "third-line")
        assertTrue(f.orchestrator.requestNext())
    }

    @Test
    fun stoppedAfterReadyDuringActiveSwitchAlsoRollsBack() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        // F-01 covers both terminal codes.
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 2L))
        assertEquals(previousArgs, f.engine.lastArgs)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(3L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
    }

    @Test
    fun switchStopTerminalProceedsThroughExitWaitToTargetStart() {
        val f = Fixture()
        f.reachReady()
        val target = switchTarget()
        f.ladderFake.targets += target
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        // Stop terminal clears the old runtime args, continues into exit-wait →
        // persist target → start (NOT the IDLE path).
        assertEquals(
            listOf("stop", "clearArgs", "awaitExit", "persist", "start"),
            f.order.takeLast(5),
        )
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(target.arguments, f.engine.lastArgs)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
    }

    @Test
    fun guardWindowEdgesFollowSwitchLifecycleAndCancel() {
        val f = Fixture(holdValidation = true)
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.orchestrator.requestNext())
        // Validation in flight — the window opens only before engine stop.
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        f.validationFake!!.pending!!.invoke(true, null)
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        // Cancel (requestStop) clears the switch and closes the window immediately.
        assertTrue(f.orchestrator.requestStop())
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
    }

    @Test
    fun switchWithNoUsableCandidateAbortsBackToReadyWithNotice() {
        val f = Fixture()
        f.reachReady()
        f.ladderFake.exhausted = true
        assertTrue(f.orchestrator.requestNext())
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(
            "abort notice expected: ${f.orchestrator.uiState.proxyError}",
            !f.orchestrator.uiState.proxyError.isNullOrEmpty(),
        )
        // The gate was released by the synchronous abort: the next tap is admitted again.
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
    }

    @Test
    fun staleSwitchValidationAfterCancelIsRejectedWithoutEngineStop() {
        val f = Fixture(holdValidation = true)
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.requestStop())
        val stopsBefore = f.engine.calls.count { it == "stop" }
        // Stale validation result (old generation) must not dispatch an engine stop.
        f.validationFake!!.pending!!.invoke(true, null)
        assertEquals(stopsBefore, f.engine.calls.count { it == "stop" })
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
    }

    @Test
    fun rollbackFailureEndsEngineDownWithVisibleErrorAndClearsSwitch() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        assertTrue(f.result(ByedpiEngineService.RESULT_FAILED, 2L, "boom"))
        // The single bounded rollback restart also fails → engine down + visible error.
        assertTrue(f.result(ByedpiEngineService.RESULT_FAILED, 3L, "rollback failed"))
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.orchestrator.uiState.validationError.contains("rollback failed"))
        // Switch cleared: the normal FAILED-state recovery (requestStart) is admitted.
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
    }

    // ---------- CT-I05-6.4 (STEP-I05-6.3 Phase C): RunJournal writes ----------

    /** CT-I05-6.4: RESULT_READY appends the POST-promote line of the run. */
    @Test
    fun readyAppendsJournalEntryWithPromotedLine() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        val entry = f.journal.entries().last()
        assertEquals(RunResult.READY, entry.result)
        assertEquals("new-line", entry.line)
        assertEquals(2L, entry.runId)
        assertTrue("startedAt must be stamped at engine start", entry.startedAt > 0L)
        assertTrue("endedAt >= startedAt", entry.endedAt >= entry.startedAt)
    }

    /** CT-I05-6.4: RESULT_FAILED journals the ATTEMPTED line captured before rollback. */
    @Test
    fun failedAppendsEntryWithAttemptedLineBeforeRollback() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        assertTrue(f.result(ByedpiEngineService.RESULT_FAILED, 2L, "boom"))
        val entry = f.journal.entries().last()
        assertEquals(RunResult.FAILED, entry.result)
        assertEquals("new-line", entry.line)
        assertEquals(2L, entry.runId)
        // Rollback already republished the previous triple — entry stays pre-rollback.
        assertEquals("old-line", f.orchestrator.uiState.activeStrategy.line)
    }

    /** CT-I05-6.4: a rejected journal write on the READY path surfaces a notice. */
    @Test
    fun journalWriteFailureSurfacesNotice() {
        val f = Fixture()
        f.journalPersistence.failWrites = true
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_STOPPING, 1L))
        assertTrue(f.result(ByedpiEngineService.RESULT_STOPPED, 1L))
        assertTrue(f.ready(2L))
        assertEquals(
            "Стратегия запущена, но журнал запуска не удалось сохранить",
            f.orchestrator.uiState.validationError,
        )
    }

    // ---------- adversarial review F1 (CT-I05-6.4): status observations are not terminals ----------

    /** F1: a fresh status-query READY with a live line must NOT append a journal entry. */
    @Test
    fun statusObservationDoesNotAppendJournalEntry() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        val journalCountBeforeObservation = f.journal.entries().size
        f.orchestrator.setPreset(
            ActiveStrategy(line = "new-line", label = "L", arguments = emptyList()),
            validated = true,
        )
        val id = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(ByedpiEngineService.RESULT_READY, runId = 1L, queryId = id))
        assertEquals(
            "status-query observations must not append journal entries",
            journalCountBeforeObservation,
            f.journal.entries().size,
        )
    }
}
