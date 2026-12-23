package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.EngineResults
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunJournal
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RunResult
import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.CascadeMarkersPort
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.DispatchCommitState
import io.github.firstagentdev.byezapret.DispatchTicket
import io.github.firstagentdev.byezapret.DispatchTicketStore
import io.github.firstagentdev.byezapret.ConfigIdentity
import io.github.firstagentdev.byezapret.RunRole
import io.github.firstagentdev.byezapret.EngineClientPort
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.NextAdmission
import io.github.firstagentdev.byezapret.NextBusyReason
import io.github.firstagentdev.byezapret.NextNotReadyReason
import io.github.firstagentdev.byezapret.ExitWaitPort
import io.github.firstagentdev.byezapret.LadderPort
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.RuntimeArgsPort
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.SwitchTarget
import io.github.firstagentdev.byezapret.ValidationPort
import io.github.firstagentdev.byezapret.VpnCascadePort
import io.github.firstagentdev.byezapret.VpnUiPhase
import io.github.firstagentdev.byezapret.decodeDispatchTicket
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.SwitchStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RED-first oracle for CT-I05-2.1..2.3 (SLICE-I05-2): the transition table, guards,
 * the single-client start/stop sequences (incl. the persisted proxy stop-cascade),
 * sticky-state replay and the ported DpiControllerTest oracles.
 */
class EngineOrchestratorTest {

    // ---------- fakes (synchronous, no Android types, shared call-order log) ----------

    private class FakeEngineClient(
        private val order: MutableList<String>,
        private val process: EngineProcess,
    ) : EngineClientPort {
        val calls = mutableListOf<String>()
        var lastArgs: List<String> = emptyList()
        var lastQueryId: Long = -1L
        var lastDispatchTicketJson: String? = null
        override fun start(arguments: List<String>) {
            calls += "start"; order += "start"; lastArgs = arguments
            process.alive = true
        }
        override fun start(arguments: List<String>, dispatchTicketJson: String?) {
            start(arguments)
            lastDispatchTicketJson = dispatchTicketJson
        }
        override fun switchTo(arguments: List<String>, dispatchTicketJson: String) {
            calls += "switchTo"; order += "switchTo"; lastArgs = arguments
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

    /** The `:engine` process: lives from a start until its run ends, then reports its exit to whoever waits. */
    private class EngineProcess(private val order: MutableList<String>) : ExitWaitPort {
        var alive = false
        /** The run ends, the process does not. */
        var lingers = false
        private var onExited: () -> Unit = {}
        private var onTimeout: () -> Unit = {}

        override fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit) {
            order += "awaitExit"
            this.onExited = onExited
            this.onTimeout = onTimeout
            if (!alive) onExited()
        }

        fun exit() { alive = false; onExited() }
        fun staysSilent() = onTimeout()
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

    private class FakeDispatchTicketStore : DispatchTicketStore {
        var current: DispatchTicket? = null
        var writeResult = true
        var commitResult = true
        var transactionTrace: MutableList<String>? = null

        override fun read(): DispatchTicket? = current

        override fun write(ticket: DispatchTicket): Boolean {
            transactionTrace?.add("ticketWrite")
            if (!writeResult || ticket.commitState != DispatchCommitState.PREPARED || ticket.committedRunId != null) return false
            if (current?.dispatchId == ticket.dispatchId) return current == ticket
            current = ticket
            return true
        }

        override fun commit(dispatchId: String, runId: Long): Boolean {
            transactionTrace?.add("ticketCommit")
            if (!commitResult || runId <= 0L) return false
            val ticket = current ?: return false
            if (ticket.dispatchId != dispatchId) return false
            if (ticket.commitState == DispatchCommitState.COMMITTED) return ticket.committedRunId == runId
            current = ticket.copy(commitState = DispatchCommitState.COMMITTED, committedRunId = runId)
            return true
        }
    }

    private class FakeSessionState : SessionStatePort {
        var current: SessionState? = null
        var persistResult = true
        val persistResults = java.util.ArrayDeque<Boolean>()
        val persisted = mutableListOf<SessionState>()
        var transactionTrace: MutableList<String>? = null
        override fun current(): SessionState? = current
        override fun persist(state: SessionState): Boolean {
            transactionTrace?.add("sessionPersist")
            persisted += state
            val result = if (persistResults.isEmpty()) persistResult else persistResults.removeFirst()
            if (result) current = state
            return result
        }
    }

    private class Fixture(
        validation: ValidationPort? = null,
        ladder: FakeLadder = FakeLadder(),
        sessionState: FakeSessionState = FakeSessionState(),
        ticketStore: FakeDispatchTicketStore = FakeDispatchTicketStore(),
        scriptedValidation: List<Pair<Boolean, String?>>? = null,
        holdValidation: Boolean = false,
    ) {
        val order = mutableListOf<String>()
        val transactionTrace = mutableListOf<String>()
        val process = EngineProcess(order)
        val engine = FakeEngineClient(order, process)
        val markers = FakeMarkers()
        val vpn = FakeVpn()
        val args = FakeRuntimeArgs(order)
        val ladderFake = ladder
        val sessionFake = sessionState
        val tickets = ticketStore
        val journalPersistence = FakeJournalPersistence()
        val journal = RunJournal(journalPersistence)
        val switchSteps = mutableListOf<SwitchStep>()
        var validationFake: FakeValidation? = null
        val orchestrator: EngineOrchestrator

        init {
            tickets.transactionTrace = transactionTrace
            sessionFake.transactionTrace = transactionTrace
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
                exitWait = process,
                runtimeArgs = args,
                markers = markers,
                vpn = vpn,
                ladder = ladder,
                sessionState = sessionState,
                runJournal = journal,
                onSwitchStep = { switchSteps += it },
                dispatchTicketStore = tickets,
                profileKeyProvider = { PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test") },
            )
        }

        /** Drives the fixture to READY via the pre-validated start path. */
        fun ready(runId: Long, queryId: Long? = null): Boolean = result(EngineResults.ENGINE_READY, runId, queryId = queryId)

        fun result(resultCode: Int, runId: Long, error: String? = null, queryId: Long? = null): Boolean {
            val ended = resultCode == EngineResults.ENGINE_STOPPED || resultCode == EngineResults.ENGINE_FAILED
            if (ended && queryId == null && !process.lingers) process.alive = false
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

        /** The proof of the run that was there before the switch. */
        var incumbentTicket: DispatchTicket? = null
            private set

        fun reachReady(runId: Long = 1L, arguments: List<String> = listOf("--port", "1080")) {
            require(orchestrator.requestStart(arguments, preValidated = true))
            ready(runId)
            check(orchestrator.opState == EngineOpState.READY) { "fixture not READY: ${orchestrator.opState}" }
            incumbentTicket = tickets.current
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
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)
        assertTrue(f.orchestrator.onEngineResult(
            EngineResults.ENGINE_READY,
            runId = 1L,
            dispatchId = ticket!!.dispatchId,
            argsDigest = ticket.argsDigest,
        ))
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(1L, f.orchestrator.uiState.stableRunId)
        assertEquals(DispatchCommitState.COMMITTED, f.tickets.current?.commitState)
        assertEquals(1L, f.tickets.current?.committedRunId)
        assertFalse(f.orchestrator.uiState.pendingTransition)
    }

    @Test
    fun matchingReadyWithoutCheckedCommitStaysUnverifiedAndCannotNext() {
        val tickets = FakeDispatchTicketStore().apply { commitResult = false }
        val f = Fixture(ticketStore = tickets)
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        val ticket = decodeDispatchTicket(f.engine.lastDispatchTicketJson)
        assertNotNull(ticket)

        assertTrue(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 1L,
                dispatchId = ticket!!.dispatchId,
                argsDigest = ticket.argsDigest,
            ),
        )
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
        assertEquals(DispatchCommitState.PREPARED, tickets.current?.commitState)
        assertFalse(f.orchestrator.requestNext())
    }

    @Test
    fun readyCannotRebindTheRunIdObservedAtMatchingStartingReceipt() {
        val f = Fixture()
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        val ticket = requireNotNull(decodeDispatchTicket(f.engine.lastDispatchTicketJson))
        assertTrue(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_STARTING,
                runId = 1L,
                dispatchId = ticket.dispatchId,
                argsDigest = ticket.argsDigest,
            ),
        )

        assertFalse(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 2L,
                dispatchId = ticket.dispatchId,
                argsDigest = ticket.argsDigest,
            ),
        )
        assertEquals(1L, f.orchestrator.uiState.activeRunId)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(1L))
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
    }

    @Test
    fun preparedTicketWriteFailurePreventsEngineDispatch() {
        val tickets = FakeDispatchTicketStore().apply { writeResult = false }
        val f = Fixture(ticketStore = tickets)

        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        assertFalse("no engine dispatch without a checked PREPARED ticket", f.engine.calls.contains("start"))
        assertTrue(f.args.calls.contains("clearArgs"))
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertEquals(AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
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

        // Review finding (amended pin): a Stop during pre-dispatch validation cancels the
        // Start locally — the engine was never commanded, so no engine Stop and no cascade.
        assertTrue(f.orchestrator.requestStop())
        assertTrue("no engine commands for a Start that never reached the engine", f.engine.calls.isEmpty())
        assertTrue("local cancel only clears prepared args", f.order.all { it == "clearArgs" })
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
        assertFalse("local cleanup releases the token", f.orchestrator.operationTokenHeld)

        // The stale validation callback is dead by generation — nothing may resurface.
        val callback = validation.pending!!
        callback(true, null)
        assertTrue("stale validation must not start the engine", f.engine.calls.isEmpty())
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
    }

    /** Review finding: a blank restoration warning must never erase a terminal failure detail. */
    @Test
    fun setPresetBlankWarningPreservesTerminalFailureDetail() {
        val f = Fixture()
        f.reachReady(runId = 1L)
        val detail = "ByeDPI завершился до подтверждения готовности (код 4)"
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 1L, detail))
        assertEquals(ProxyUiPhase.FAILED, f.orchestrator.uiState.proxyPhase)
        assertEquals(detail, f.orchestrator.uiState.validationError)

        assertTrue(
            f.orchestrator.setPreset(
                ActiveStrategy(line = "restored", label = "R", arguments = listOf("--port", "1080")),
                validated = true,
            ),
        )
        assertEquals("restored", f.orchestrator.uiState.activeStrategy.line)
        assertEquals("the failure detail survives preset restoration", detail, f.orchestrator.uiState.validationError)
    }

    /** Review finding: a rejected restoration keeps the projection immutable but refreshes observers. */
    @Test
    fun rejectedPresetRestorationNotifiesObserversWithoutChangingProjection() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.orchestrator.setPreset(ActiveStrategy("old-line", "Old", listOf("--port", "1080")), validated = true)
        f.reachReady(runId = 5L)
        var notifications = 0
        f.orchestrator.attachListener { notifications++ }
        val notificationsBefore = notifications

        val applied = f.orchestrator.setPreset(ActiveStrategy("other-line", "Other", listOf("--split", "1")), validated = true)
        assertFalse("a restoration cannot rewrite a verified running projection", applied)
        assertEquals("old-line", f.orchestrator.uiState.activeStrategy.line)
        assertTrue("the rejected restoration must still refresh observers", notifications > notificationsBefore)
    }

    /** Review finding: a stale status snapshot must never paint over an admitted owner's phase. */
    @Test
    fun statusSnapshotDoesNotPaintOverAdmittedOwner() {
        val f = Fixture(holdValidation = true)
        f.reachReady(runId = 1L)
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertEquals(EngineOpState.VALIDATING, f.orchestrator.opState)
        val id = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = id))
        assertEquals(
            "an admitted switch owns the render; a stale snapshot must not paint over it",
            EngineOpState.VALIDATING,
            f.orchestrator.opState,
        )
        assertEquals(ProxyUiPhase.VALIDATING, f.orchestrator.uiState.proxyPhase)
    }

    /**
     * Q67 invariant (staged-not-last-good): a failed commit proof drops the queued
     * selection — the incumbent restore is exact and a later run must re-select
     * explicitly, never inherit the queue.
     */
    @Test
    fun startCommitFailureDropsQueuedSelectionWithoutInheritance() {
        val f = Fixture()
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        // Stopped: stage a row selection (queued until matching READY + commit proof).
        val target = switchTarget(line = "queued-row", arguments = listOf("--split", "5"))
        assertTrue(f.orchestrator.selectStrategy(target))
        assertTrue("a staged selection is not last-good", f.sessionFake.persisted.isEmpty())

        // Start of the staged argv; READY arrives but the commit proof fails.
        f.tickets.commitResult = false
        assertTrue(f.orchestrator.requestStart(target.arguments, preValidated = true))
        assertTrue(f.ready(1L))
        assertEquals("the incumbent restore is exact", previous, f.sessionFake.current)
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        val writesAfterFailure = f.sessionFake.persisted.size

        // The run dies; a later identical start must not inherit the dropped queue.
        assertTrue(f.result(EngineResults.ENGINE_STOPPED, 1L))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        f.tickets.commitResult = true
        assertTrue(f.orchestrator.requestStart(target.arguments, preValidated = true))
        assertTrue(f.ready(2L))
        assertEquals(2L, f.orchestrator.uiState.stableRunId)
        assertEquals(
            "no queued selection may be inherited by a later run",
            writesAfterFailure,
            f.sessionFake.persisted.size,
        )
    }

    // ---------- guards: stale runId/queryId, STOPPING protection ----------

    @Test
    fun staleRunIdAndStatusQueryCallbacksAreRejected() {
        val f = Fixture()
        val id1 = f.orchestrator.requestStatusQuery()
        val id2 = f.orchestrator.requestStatusQuery()
        assertEquals(id1 + 1, id2)

        // Stale queryId is dropped; a current query is accepted only as an observation.
        assertFalse(f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 1, queryId = id1))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 1, queryId = id2))
        assertEquals("status snapshots do not replay lifecycle edges", EngineOpState.IDLE, f.orchestrator.opState)

        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        assertTrue(f.ready(1L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // A callback from an older run is dropped (shouldApplyEngineCallback discipline).
        assertFalse(f.result(EngineResults.ENGINE_STOPPED, 0L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // The current run's terminal applies.
        assertTrue(f.result(EngineResults.ENGINE_STOPPED, 1L))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
    }

    @Test
    fun startingNeverOverwritesActiveStopCascade() {
        val f = Fixture()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 1))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        assertTrue(f.orchestrator.requestStop())
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)

        // Ported DpiControllerTest oracle: STARTING/RUNNING never overwrites an active stop.
        assertFalse(f.orchestrator.onEngineResult(EngineResults.ENGINE_STARTING, runId = 1))
        assertFalse(f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 1))
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPING, f.orchestrator.uiState.proxyPhase)

        // The engine's own STOPPING callback still applies.
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPING, runId = 1))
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
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_READY))
        assertEquals(1, f.vpn.stops)
        assertTrue("engine stop must wait for the VPN terminal", f.engine.calls.none { it == "stop" })

        // Repeated explicit Stop is the recovery action and must not duplicate markers.
        assertTrue(f.orchestrator.requestStop())
        assertEquals("repeated stop must not rewrite persisted markers", 1, f.markers.log.count { it == "persistMarkers" })

        // VPN terminal → STOP_PROXY → engine stop.
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertTrue(f.markers.enginePhase)
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        // Mutation oracle: markers must survive until the engine terminal arrives.
        assertTrue("markers must stay persisted while the engine stop is in flight", f.markers.pending)

        // Engine terminal clears markers + runtime args and lands in IDLE.
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 0))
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
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
        assertEquals(0, f.vpn.stops)
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
    }

    // ---------- verbatim failure strings (behavior-preserving) ----------

    @Test
    fun failurePathsSurfaceVerbatimErrors() {
        run {
            val f = Fixture()
            f.process.alive = true
            assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))
            f.process.staysSilent()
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
            assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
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
        f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 3)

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

    // ---------- F3 (adversarial review 2026-12-21): boundary emission order ----------

    @Test
    fun stopRequestNeverRendersPendingTransitionWhilePhaseStillRunning() {
        val f = Fixture()
        f.reachReady()
        val states = mutableListOf<DpiUiState>()
        f.orchestrator.attachListener { states += it }
        states.clear()

        assertTrue(f.orchestrator.requestStop())

        val pending = states.filter { it.pendingTransition }
        assertTrue("the stop cascade must render pendingTransition states", pending.isNotEmpty())
        assertTrue(
            "a stop must never flash the stale RUNNING phase while its transition is pending: $pending",
            pending.none { it.proxyPhase == ProxyUiPhase.RUNNING },
        )
        assertEquals(
            "the first pendingTransition render of a stop is already the stopping phase",
            ProxyUiPhase.STOPPING,
            pending.first().proxyPhase,
        )
    }

    @Test
    fun startRequestNeverRendersPendingTransitionWhilePhaseStillStopped() {
        val f = Fixture()
        val states = mutableListOf<DpiUiState>()
        f.orchestrator.attachListener { states += it }
        states.clear()

        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080")))

        val pending = states.filter { it.pendingTransition }
        assertTrue("a start must render pendingTransition states", pending.isNotEmpty())
        assertTrue(
            "a start must never flash the stale STOPPED phase while its transition is pending: $pending",
            pending.none { it.proxyPhase == ProxyUiPhase.STOPPED },
        )
        assertTrue(
            "the first pendingTransition render of a start is already a transition phase",
            pending.first().proxyPhase == ProxyUiPhase.VALIDATING ||
                pending.first().proxyPhase == ProxyUiPhase.STARTING,
        )
    }

    // ---------- CT-I05-2.4: cold start / adopt / resume ----------

    @Test
    fun coldStartRejectsLiveEngineWithoutCommittedDispatchReceipt() {
        val f = Fixture()
        f.orchestrator.coldStart()
        assertEquals(listOf("queryStatus"), f.engine.calls)
        val id = f.engine.lastQueryId
        assertTrue(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 9L,
                queryId = id,
                dispatchId = "live-dispatch",
                argsDigest = "a".repeat(64),
            ),
        )
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.RUNNING, f.orchestrator.uiState.proxyPhase)
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
    }

    @Test
    fun coldStartAdoptsOnlyMatchingCommittedDispatchReceipt() {
        val committedTicket = DispatchTicket(
            dispatchId = "dispatch-committed",
            operationId = "operation-committed",
            role = RunRole.NORMAL,
            config = ConfigIdentity.LegacyV1(
                strategyId = "strategy-test",
                strategyHash = "b".repeat(64),
                profileKey = PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test"),
            ),
            argsDigest = "a".repeat(64),
            createdAtMs = 123L,
            commitState = DispatchCommitState.COMMITTED,
            committedRunId = 9L,
        )
        val tickets = FakeDispatchTicketStore().apply { current = committedTicket }
        val f = Fixture(ticketStore = tickets)
        f.orchestrator.coldStart()
        val queryId = f.engine.lastQueryId

        assertTrue(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 9L,
                queryId = queryId,
                dispatchId = committedTicket.dispatchId,
                argsDigest = committedTicket.argsDigest,
            ),
        )
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.RUNNING, f.orchestrator.uiState.proxyPhase)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(9L, f.orchestrator.uiState.stableRunId)
    }

    @Test
    fun coldStartReportsDeadProcessAsNotRunning() {
        val f = Fixture()
        f.orchestrator.coldStart()
        val id = f.engine.lastQueryId
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 0, queryId = id))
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
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
        assertEquals(listOf("stop"), f.engine.calls.filter { it == "stop" })
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 0))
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
        assertTrue(f.result(EngineResults.ENGINE_STOPPED, 1L))
        assertTrue(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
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
        f.promoteSwitch(target = switchTarget())
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        // Promote made the target live — the UI shows it right now.
        assertEquals("Fake(-1)", f.orchestrator.uiState.activeStrategy.label)
        assertEquals("new-line", f.orchestrator.uiState.activeStrategy.line)
        // FAILED after READY -> beginRollback: the previous triple must be visible at once.
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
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

    /** A switch the engine accepted. For tests of what happens after it. */
    private fun Fixture.promoteSwitch(target: SwitchTarget = switchTarget(), newRunId: Long = 2L) {
        ladderFake.targets += target
        assertTrue(orchestrator.requestNext())
        assertTrue(ready(newRunId))
    }

    @Test
    fun foreignReadyCannotAdvanceRunIdOrPoisonPendingSwitchReceipt() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertTrue(f.orchestrator.requestNext())
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)

        assertFalse(
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 99L,
                dispatchId = "foreign-dispatch",
                argsDigest = "f".repeat(64),
            ),
        )
        assertEquals("foreign receipt cannot advance the live run owner", 1L, f.orchestrator.uiState.activeRunId)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)

        assertTrue(f.ready(2L))
        assertEquals(2L, f.orchestrator.uiState.activeRunId)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
    }

    /**
     * CT-I07-2.5 / TEST-I07-2.5: a switch neither stops nor starts the engine. A strategy the engine refuses
     * leaves the present run as it was, with its proof on disk, and "Next" goes on to the next candidate.
     */
    @Test
    fun switchKeepsTheEngineRunningAndARefusalKeepsTheIncumbent() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.orchestrator.setPreset(ActiveStrategy("old-line", "Old", listOf("--port", "1080")), validated = true)
        f.reachReady()
        val incumbent = f.tickets.current
        val refused = switchTarget(line = "refused-line", arguments = listOf("--split", "1"))
        val accepted = switchTarget()
        f.ladderFake.targets += refused
        f.order.clear()
        assertTrue(f.orchestrator.requestNext())
        assertEquals(listOf("validate", "switchTo", "awaitExit"), f.order)
        assertEquals(refused.arguments, f.engine.lastArgs)
        assertFalse("the port stays open: no gap to guard", f.orchestrator.uiState.expectedGapOpen)

        // Nothing else to try: the refusal ends the switch, and nothing has changed.
        assertFalse("a refusal of another command is not ours", f.orchestrator.onEngineResult(
            EngineResults.ENGINE_SWITCH_REFUSED, runId = 1L, dispatchId = "other", argsDigest = "f".repeat(64)))
        assertTrue(f.result(EngineResults.ENGINE_SWITCH_REFUSED, 1L, "нет порта"))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals("old-line", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(1L, f.orchestrator.uiState.stableRunId)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertFalse(f.orchestrator.uiState.pendingTransition)
        assertEquals("the proof of the present run is back on disk", incumbent, f.tickets.current)
        assertFalse(f.orchestrator.operationTokenHeld)

        f.ladderFake.targets += refused
        f.ladderFake.targets += accepted
        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.result(EngineResults.ENGINE_SWITCH_REFUSED, 1L, "нет порта"))
        assertEquals("Next goes on to the next candidate", accepted.arguments, f.engine.lastArgs)
        assertTrue(f.orchestrator.uiState.validationError.contains("нет порта"))
        assertEquals(listOf(refused.state.strategyLine), f.ladderFake.excludedSeen.last())
        assertTrue(f.ready(2L))
        assertEquals("new-line", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(2L, f.orchestrator.uiState.stableRunId)
        assertEquals(1, f.engine.calls.count { it == "start" })
        assertTrue(f.engine.calls.none { it == "stop" })

        // The refused line must not pass for the strategy to go back to.
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
        assertEquals(listOf("--port", "1080"), f.engine.lastArgs)
    }

    /** CT-I07-2.5: a row the user picked is refused with the reason, no other line is tried instead. */
    @Test
    fun refusedPoolRowSaysWhyAndKeepsTheVerifiedRun() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.orchestrator.setPreset(ActiveStrategy("old-line", "Old", listOf("--port", "1080")), validated = true)
        f.reachReady()
        assertTrue(f.orchestrator.selectStrategy(switchTarget(line = "chosen", label = "Chosen")))
        assertTrue(f.result(EngineResults.ENGINE_SWITCH_REFUSED, 1L, "нет порта"))
        assertEquals("Выбранная стратегия «Chosen» отклонена: нет порта", f.orchestrator.uiState.validationError)
        assertEquals(1, f.engine.calls.count { it == "switchTo" })
        assertEquals("old-line", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(1L, f.orchestrator.uiState.stableRunId)

        // The proof cannot be put back: the strategy works on, but its run is no longer a verified one.
        assertTrue(f.orchestrator.selectStrategy(switchTarget(line = "chosen", label = "Chosen")))
        f.tickets.writeResult = false
        assertTrue(f.result(EngineResults.ENGINE_SWITCH_REFUSED, 1L, "нет порта"))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertNull(f.orchestrator.uiState.stableRunId)
    }

    /** CT-I07-2.5: a line the validator refused must not pass for the strategy to go back to. */
    @Test
    fun rollbackSkipsALineTheValidatorRefusedBefore() {
        val previousArgs = listOf("--port", "1080")
        val f = Fixture(holdValidation = true)
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        assertTrue(f.orchestrator.selectStrategy(switchTarget(line = "refused", arguments = listOf("--split", "1"))))
        f.validationFake!!.pending!!.invoke(false, "нельзя")
        assertTrue(f.orchestrator.selectStrategy(switchTarget()))
        f.validationFake!!.pending!!.invoke(true, null)
        assertTrue(f.ready(2L))
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
        assertEquals("start", f.engine.calls.last())
        assertEquals(previousArgs, f.engine.lastArgs)
    }

    /** CT-I07-2.5: an engine that died, says it is not running, or keeps silent is restarted with the strategy it had. */
    @Test
    fun deadOrSilentEngineIsRestartedWithTheStrategyItHad() {
        val previousArgs = listOf("--port", "1080")
        fun switching() = Fixture().also { f ->
            f.sessionFake.current = SessionState("old-line", listOf("old.com"))
            f.reachReady(arguments = previousArgs)
            f.ladderFake.targets += switchTarget()
            assertTrue(f.orchestrator.requestNext())
        }
        fun Fixture.checkRestarted() {
            assertEquals(EngineOpState.STARTING, orchestrator.opState)
            assertEquals("start", engine.calls.last())
            assertEquals(previousArgs, engine.lastArgs)
            assertEquals(RunRole.ROLLBACK, tickets.current?.role)
            assertTrue(orchestrator.uiState.expectedGapOpen)
            assertTrue(ready(3L))
            assertEquals("old-line", orchestrator.uiState.activeStrategy.line)
            assertEquals(AttributionStatus.VERIFIED, orchestrator.uiState.attributionStatus)
            assertFalse(orchestrator.operationTokenHeld)
        }

        val died = switching()
        died.process.exit()
        assertTrue("there is nobody to stop", died.engine.calls.none { it == "stop" })
        died.checkRestarted()

        val notRunning = switching()
        assertTrue("a fresh process has no run id yet", notRunning.result(EngineResults.ENGINE_FAILED, 0L, "ByeDPI не работает"))
        notRunning.checkRestarted()

        val diedWithTheOldStrategy = switching()
        diedWithTheOldStrategy.process.alive = false
        assertFalse("another run is not ours", diedWithTheOldStrategy.orchestrator.onEngineResult(
            EngineResults.ENGINE_FAILED, runId = 9L, error = "boom",
            dispatchId = diedWithTheOldStrategy.incumbentTicket?.dispatchId,
            argsDigest = diedWithTheOldStrategy.incumbentTicket?.argsDigest,
        ))
        assertTrue(diedWithTheOldStrategy.orchestrator.onEngineResult(
            EngineResults.ENGINE_FAILED, runId = 1L, error = "boom",
            dispatchId = diedWithTheOldStrategy.incumbentTicket?.dispatchId,
            argsDigest = diedWithTheOldStrategy.incumbentTicket?.argsDigest,
        ))
        diedWithTheOldStrategy.checkRestarted()

        val silent = switching()
        silent.process.staysSilent()
        assertEquals("a live engine is stopped before the restart", "stop", silent.engine.calls.last())
        assertEquals(EngineOpState.AWAITING_EXIT, silent.orchestrator.opState)
        assertTrue(silent.orchestrator.uiState.validationError.contains("не ответил"))
        assertFalse("too late", silent.ready(2L))
        assertFalse("too late", silent.result(EngineResults.ENGINE_SWITCH_REFUSED, 1L, "поздно"))
        assertFalse("the restart waits for the process, not for this", silent.result(EngineResults.ENGINE_STOPPED, 2L))
        silent.process.exit()
        silent.checkRestarted()
    }

    /** CT-I06-1.5 / TEST-I06-1.5: switch edges have typed tx outcomes and honest gap consistency. */
    @Test
    fun acceptedSwitchCommitsTheTargetAndHandsOverToTheNextOne() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.transactionTrace.clear()
        val target = switchTarget()
        val nextTarget = switchTarget(line = "third-line", arguments = listOf("--split", "4"))
        f.ladderFake.targets += target
        f.ladderFake.targets += nextTarget
        assertTrue(f.orchestrator.requestNext())
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(listOf("ticketWrite", "sessionPersist", "ticketCommit"), f.transactionTrace)
        assertEquals(DispatchCommitState.COMMITTED, f.tickets.current?.commitState)
        assertEquals(2L, f.tickets.current?.committedRunId)
        assertEquals(target.state, f.sessionFake.persisted.last())
        assertEquals("Fake(-1)", f.orchestrator.uiState.activeStrategy.label)
        assertEquals(target.arguments, f.orchestrator.uiState.activeStrategy.arguments)
        assertEquals(target.state.strategyLine, f.orchestrator.uiState.activeStrategy.line)
        assertEquals(target.arguments, f.validationFake!!.calls.last())
        assertTrue("The promoted run remains available as rollback incumbent until an explicit handoff", f.orchestrator.operationTokenHeld)
        assertEquals(listOf("STARTED", "TARGET_SELECTED", "COMMITTED"), f.switchSteps.map { it.phase })
        assertEquals(1, f.switchSteps.map { it.operationId }.distinct().size)
        // Q67: a deliberate later Next hands the rollback watch to a new transaction.
        assertTrue(f.orchestrator.requestNext())
        assertEquals(nextTarget.arguments, f.engine.lastArgs)
        val transitions = f.switchSteps.drop(3)
        assertEquals("The old watch settles before the new transaction starts", "CANCELLED", transitions.first().phase)
        assertEquals("EXPLICIT_SUPERSESSION", transitions.first().details["reason"])
        assertEquals(2, f.switchSteps.map { it.operationId }.distinct().size)
        assertTrue("a switch never announces a gap", f.switchSteps.none { it.expectedGapOpen })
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
    fun shadeNextAdmissionBindsRenderedRunAndReportsSingleFlightOwner() {
        val f = Fixture(holdValidation = true)
        f.reachReady(runId = 7L)
        f.ladderFake.targets += switchTarget()

        val accepted = f.orchestrator.requestNextFromShade(renderedRunId = 7L)
        assertTrue(accepted is NextAdmission.Accepted)
        f.orchestrator.reportShadeNextAdmission(accepted)
        assertEquals(accepted, f.orchestrator.uiState.nextActionAdmission)
        assertEquals(EngineOpState.VALIDATING, f.orchestrator.opState)
        val selectedCount = f.ladderFake.excludedSeen.size

        val busy = f.orchestrator.requestNextFromShade(renderedRunId = 7L)
        assertTrue(busy is NextAdmission.Busy)
        assertEquals(NextBusyReason.OPERATION_IN_PROGRESS, (busy as NextAdmission.Busy).reason)
        assertEquals(EngineOpState.VALIDATING, busy.phase)
        assertEquals((accepted as NextAdmission.Accepted).operationId, busy.activeOwner)
        assertEquals("Busy Next must not select or queue another strategy", selectedCount, f.ladderFake.excludedSeen.size)

        f.orchestrator.reportShadeNextAdmission(busy)
        assertEquals("The Busy result is sticky for the renderer and Activity", busy, f.orchestrator.uiState.nextActionAdmission)
        assertEquals(NextAdmission.StaleAction, f.orchestrator.requestNextFromShade(renderedRunId = 6L))
    }

    /**
     * CT-I06-2.13 / TEST-I06-2.13: Busy stays observable during an in-flight switch;
     * after matching READY, a fresh shade command atomically hands off rollback ownership.
     */
    @Test
    fun shadeNextAdmissionCanSupersedeSettledRollbackWatch() {
        val f = Fixture()
        f.reachReady(runId = 7L)
        f.ladderFake.targets += switchTarget()
        f.ladderFake.targets += switchTarget(line = "next-shade-line", arguments = listOf("--split", "5"))

        val accepted = f.orchestrator.requestNextFromShade(renderedRunId = 7L)
        assertTrue(accepted is NextAdmission.Accepted)
        f.orchestrator.reportShadeNextAdmission(accepted)
        val rejected = f.orchestrator.requestNextFromShade(renderedRunId = 7L) as NextAdmission.Busy
        assertEquals(NextBusyReason.OPERATION_IN_PROGRESS, rejected.reason)
        assertEquals((accepted as NextAdmission.Accepted).operationId, rejected.activeOwner)
        f.orchestrator.reportShadeNextAdmission(rejected)

        assertTrue(f.ready(8L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertTrue("The target READY must remain owned by Q64 rollback watch", f.orchestrator.operationTokenHeld)
        assertEquals(
            "A later owner READY must not erase feedback for the rejected, unqueued request",
            rejected,
            f.orchestrator.uiState.nextActionAdmission,
        )

        val next = f.orchestrator.requestNextFromShade(renderedRunId = 8L)
        assertTrue("A new explicit request after READY transfers the fallback to that run", next is NextAdmission.Accepted)
        assertEquals("The accepted handoff is visible in the same sticky owner projection", next, run {
            f.orchestrator.reportShadeNextAdmission(next)
            f.orchestrator.uiState.nextActionAdmission
        })
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.orchestrator.operationTokenHeld)
        assertEquals("The new transaction has its own operation identity", 2,
            f.switchSteps.map { it.operationId }.distinct().size)
    }

    /**
     * CT-I06-2.13 / TEST-I06-2.13-A — the exact shade press timeline, codified by the
     * device baseline `20261220T134701Z-9f2c33c` arbitration: the product answer
     * `next_admission_busy` (OPERATION_IN_PROGRESS) at the `DpiVpnAcceptanceTest:475`
     * press was CONTRACT-CORRECT (mid-flight competitor, no-queue/no-write), while the
     * device assert demanded the post-READY promoted-watch outcome that its own latch
     * (`awaitNextActionPendingIntent` — action re-render, never verified READY) never
     * established. This pin names both windows so transient-text witnesses can never
     * again serve as the admission-matrix oracle.
     */
    @Test
    fun admissionMatrixAdmitsSupersessionAfterVerifiedReadyAndKeepsBusyForInFlightCompetitors() {
        val f = Fixture()
        f.reachReady(runId = 7L)
        f.ladderFake.targets += switchTarget()
        f.ladderFake.targets += switchTarget(line = "next-shade-line", arguments = listOf("--split", "5"))

        // T0: an action rendered for a superseded run is typed StaleAction.
        assertEquals(NextAdmission.StaleAction, f.orchestrator.requestNextFromShade(renderedRunId = 6L))

        // T1: the explicit press against the rendered run is admitted and rebinds.
        val accepted = f.orchestrator.requestNextFromShade(renderedRunId = 7L)
        assertTrue(accepted is NextAdmission.Accepted)
        f.orchestrator.reportShadeNextAdmission(accepted)
        assertEquals(accepted, f.orchestrator.uiState.nextActionAdmission)

        // T2: the second explicit press mid-flight is busy/no-queue/no-write (the device
        // baseline case: one-shot next_admission_busy, never next_admission_accepted).
        val midFlight = f.orchestrator.requestNextFromShade(renderedRunId = 7L)
        assertTrue(midFlight is NextAdmission.Busy)
        assertEquals(NextBusyReason.OPERATION_IN_PROGRESS, (midFlight as NextAdmission.Busy).reason)
        assertEquals((accepted as NextAdmission.Accepted).operationId, midFlight.activeOwner)
        f.orchestrator.reportShadeNextAdmission(midFlight)
        assertEquals(
            "The busy report is sticky-visible for the one-shot notice without queueing a competing switch",
            midFlight,
            f.orchestrator.uiState.nextActionAdmission,
        )
        assertEquals(
            "A busy press must not start a competing transaction",
            1,
            f.switchSteps.map { it.operationId }.distinct().size,
        )

        // T3: after verified READY the held rollback watch is handoff-eligible: the same
        // explicit press is ADMITTED as supersession (promoted watch, Q67 handoff).
        assertTrue(f.ready(8L))
        assertTrue("The target READY must hold the rollback watch (promoted)", f.orchestrator.operationTokenHeld)
        val superseded = f.orchestrator.requestNextFromShade(renderedRunId = 8L)
        assertTrue("Explicit Next against the promoted watch is admitted as supersession", superseded is NextAdmission.Accepted)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
    }

    /** CT-I06-2.13 / TEST-I06-2.13: repeated deliberate Next survives more than one ten-row pool cycle. */
    @Test
    fun repeatedNextAcrossPoolCyclesKeepsOneVerifiedOwnerAtEachStep() {
        val f = Fixture()
        val incumbent = SessionState("pool-10", listOf("old.com"))
        f.sessionFake.current = incumbent
        f.orchestrator.setPreset(ActiveStrategy("pool-10", "#10", listOf("--port", "1080")), validated = true)
        f.reachReady(runId = 100L)
        val targets = (1..12).map { index ->
            switchTarget(line = "pool-$index", arguments = listOf("--split", index.toString()), label = "#$index")
        }
        targets.forEach { f.ladderFake.targets.add(it) }

        var runId = 100L
        targets.forEachIndexed { index, target ->
            assertTrue("explicit Next #${index + 1} is admitted after prior READY", f.orchestrator.requestNext())
            runId++
            assertTrue(f.ready(runId))
            assertEquals(target.state.strategyLine, f.orchestrator.uiState.activeStrategy.line)
            assertEquals(runId, f.orchestrator.uiState.stableRunId)
            assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        }
        assertEquals("pool-1", targets.first().state.strategyLine)
        assertEquals("pool-10", targets[9].state.strategyLine)
        assertEquals("pool-11", targets[10].state.strategyLine)
        assertEquals("pool-12", targets[11].state.strategyLine)
    }

    /** CT-I06-2.13 / TEST-I06-2.13: arbitrary-row selection uses the switch owner and commits only on matching READY. */
    @Test
    fun selectedPoolRowUsesOwnerAndBusyTapHasNoSideEffect() {
        val f = Fixture()
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.orchestrator.setPreset(ActiveStrategy("old-line", "Old", listOf("--port", "1080")), validated = true)
        f.reachReady(runId = 20L)
        f.orchestrator.setPreset(ActiveStrategy("stale-row", "Stale", listOf("--split", "77")), validated = true)
        assertEquals("A restoration callback cannot rewrite a verified running projection", "old-line", f.orchestrator.uiState.activeStrategy.line)
        val target = switchTarget(line = "chosen-row", arguments = listOf("--split", "9"), label = "Chosen")
        assertTrue(f.orchestrator.selectStrategy(target))
        assertEquals("The running projection remains the incumbent during transition", "old-line", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertFalse(
            "A duplicate incumbent READY cannot promote the newly selected target",
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY, 20L, dispatchId = f.incumbentTicket?.dispatchId, argsDigest = f.incumbentTicket?.argsDigest,
            ),
        )
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        val sessionWritesBeforeBusy = f.sessionFake.persisted.size
        assertFalse("A second row tap during transition is rejected", f.orchestrator.selectStrategy(switchTarget(line = "other-row")))
        assertEquals(sessionWritesBeforeBusy, f.sessionFake.persisted.size)
        assertEquals("Rejected Busy taps do not replace the incumbent projection", "old-line", f.orchestrator.uiState.activeStrategy.line)

        assertEquals(target.arguments, f.engine.lastArgs)
        assertTrue(f.ready(21L))
        assertEquals(target.state, f.sessionFake.persisted.last())
        assertEquals("chosen-row", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(21L, f.orchestrator.uiState.stableRunId)
    }

    /** CT-I06-2.13 / TEST-I06-2.13: invalid explicit row selection never silently advances to another pool candidate. */
    @Test
    fun rejectedExplicitPoolRowLeavesIncumbentAndDoesNotAutoSkip() {
        val f = Fixture(scriptedValidation = listOf(false to "rejected by test"))
        val previous = SessionState("incumbent", listOf("old.com"))
        f.sessionFake.current = previous
        f.orchestrator.setPreset(ActiveStrategy("incumbent", "Incumbent", listOf("--port", "1080")), validated = true)
        f.reachReady()
        val selected = switchTarget(line = "explicit-rejected", arguments = listOf("--split", "8"))
        assertTrue(f.orchestrator.selectStrategy(selected))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals("incumbent", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(previous, f.sessionFake.current)
        assertTrue(f.engine.calls.none { it == "stop" })
        assertTrue(f.orchestrator.uiState.validationError.contains("rejected by test"))
    }

    /** CT-I06-2.13 / TEST-I06-2.13: a stopped row tap stages selected config without inventing a running run. */
    @Test
    fun stoppedPoolRowSelectionStagesThroughOwnerWithoutRunningClaim() {
        val f = Fixture()
        val target = switchTarget(line = "staged-row", arguments = listOf("--split", "3"), label = "Staged")
        assertTrue(f.orchestrator.selectStrategy(target))
        assertTrue("A stopped selection is staged, not written over the last confirmed SessionState", f.sessionFake.persisted.isEmpty())
        assertNull(f.sessionFake.current)
        assertEquals("staged-row", f.orchestrator.uiState.activeStrategy.line)
        assertFalse("A staged pool row must still be validated on Start", f.orchestrator.uiState.activeArgumentsValidated)
        assertNull(f.orchestrator.uiState.stableRunId)
        assertEquals(0L, f.orchestrator.uiState.activeRunId)
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)

        assertTrue(f.orchestrator.requestStart(target.arguments, preValidated = false))
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue("The staged selection is not last-good until matching READY", f.sessionFake.persisted.isEmpty())
        assertTrue(f.ready(1L))
        assertEquals(target.state, f.sessionFake.current)
        assertEquals(target.state, f.sessionFake.persisted.last())
        assertEquals(1L, f.orchestrator.uiState.stableRunId)
    }

    /**
     * CT-I06-2.1 (review finding F-C): a terminal consumes the dispatch context, so a later
     * bare READY for a newer run is applied (runId discipline), not rejected as a foreign receipt.
     */
    @Test
    fun terminalReceiptClearsDispatchContextSoNewerBareReadyApplies() {
        val f = Fixture()
        f.reachReady(runId = 1L)
        assertTrue(f.result(EngineResults.ENGINE_STOPPED, 1L))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertTrue(
            "a newer bare READY must be applied by run-id discipline",
            f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 2L),
        )
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.RUNNING, f.orchestrator.uiState.proxyPhase)
    }

    @Test
    fun shadeNextRequiresVerifiedOwnerAndColdStartStillRequiresExplicitStart() {
        val unverified = Fixture()
        assertTrue(unverified.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 7L))
        assertEquals(
            NextAdmission.NotReady(EngineOpState.READY, NextNotReadyReason.NO_VERIFIED_RUN),
            unverified.orchestrator.requestNextFromShade(renderedRunId = 7L),
        )

        val ticket = DispatchTicket(
            dispatchId = "dispatch-cold-shade",
            operationId = "operation-cold-shade",
            role = RunRole.NORMAL,
            config = ConfigIdentity.LegacyV1("strategy-cold", "c".repeat(64), null),
            argsDigest = "d".repeat(64),
            createdAtMs = 456L,
            commitState = DispatchCommitState.COMMITTED,
            committedRunId = 9L,
        )
        val cold = Fixture(ticketStore = FakeDispatchTicketStore().apply { current = ticket })
        cold.orchestrator.coldStart()
        assertTrue(
            cold.orchestrator.onEngineResult(
                EngineResults.ENGINE_READY,
                runId = 9L,
                queryId = cold.engine.lastQueryId,
                dispatchId = ticket.dispatchId,
                argsDigest = ticket.argsDigest,
            ),
        )
        assertEquals(
            NextAdmission.NotReady(EngineOpState.READY, NextNotReadyReason.COLD_START_REQUIRES_EXPLICIT_START),
            cold.orchestrator.requestNextFromShade(renderedRunId = 9L),
        )
    }

    @Test
    fun failedAfterReadyDuringActiveSwitchRollsBackToLastGoodImmediately() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.reachReady(arguments = previousArgs)
        f.transactionTrace.clear()
        f.promoteSwitch(target = switchTarget())
        assertEquals(EngineOpState.READY, f.orchestrator.opState)

        // F-01 / matrix (6): FAILED after READY while the switch operation is ACTIVE.
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
        assertTrue("rollback restart must remain inside the expected-gap guard", f.orchestrator.uiState.expectedGapOpen)
        // Rollback: previous SessionState restored and previous argv restarted (bounded once).
        assertEquals(previous, f.sessionFake.persisted.last())
        assertEquals(previousArgs, f.engine.lastArgs)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(3L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(
            listOf(
                "ticketWrite",
                "sessionPersist", "ticketCommit",
                "sessionPersist", "ticketWrite",
                "sessionPersist", "ticketCommit",
            ),
            f.transactionTrace,
        )
        assertEquals(RunRole.ROLLBACK, f.tickets.current?.role)
        assertEquals(DispatchCommitState.COMMITTED, f.tickets.current?.commitState)
        assertEquals(3L, f.tickets.current?.committedRunId)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(previousArgs, f.orchestrator.uiState.activeStrategy.arguments)
        val rollbackPhases = f.switchSteps.map { it.phase }
        assertTrue(rollbackPhases.contains("ROLLBACK_STARTED"))
        assertTrue(rollbackPhases.contains("ROLLED_BACK"))
        // Switch state fully cleared: the gate admits the next step again.
        f.ladderFake.targets += switchTarget(line = "third-line")
        assertTrue(f.orchestrator.requestNext())
    }

    /** CT-I06-2.1 / Q64: foreign target and rollback terminals cannot advance or release the current switch owner. */
    @Test
    fun foreignTerminalCannotAdvanceOrClearTheActiveSwitchRollbackOwner() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.promoteSwitch()
        assertTrue("target READY keeps the single operation token through its rollback watch", f.orchestrator.operationTokenHeld)

        assertFalse(
            "a foreign target terminal cannot begin rollback or advance the owner",
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_FAILED,
                runId = 2L,
                error = "foreign target failure",
                dispatchId = "foreign-dispatch",
                argsDigest = "f".repeat(64),
            ),
        )
        assertEquals(2L, f.orchestrator.uiState.activeRunId)
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(DispatchCommitState.COMMITTED, f.tickets.current?.commitState)
        assertTrue("a foreign terminal cannot release the active owner", f.orchestrator.operationTokenHeld)

        assertTrue("the matching promoted-run terminal starts incumbent rollback", f.result(EngineResults.ENGINE_FAILED, 2L, "target failure"))
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue("the same token remains held during rollback dispatch", f.orchestrator.operationTokenHeld)
        assertEquals(RunRole.ROLLBACK, f.tickets.current?.role)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)

        assertFalse(
            "a foreign terminal cannot close the rollback watch or poison the next run id",
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_FAILED,
                runId = 3L,
                error = "foreign rollback failure",
                dispatchId = "foreign-rollback",
                argsDigest = "e".repeat(64),
            ),
        )
        assertEquals(2L, f.orchestrator.uiState.activeRunId)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)
        assertTrue("a foreign rollback terminal cannot release the owner", f.orchestrator.operationTokenHeld)

        assertTrue("the matching rollback READY settles the same owner", f.ready(3L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(3L, f.orchestrator.uiState.activeRunId)
        assertFalse("matching rollback READY closes the operation token", f.orchestrator.operationTokenHeld)
    }

    /** CT-I06-2.1 / Q64: a duplicate target terminal and nonterminal rollback timeout keep the owner held until Stop. */
    @Test
    fun duplicateTargetTerminalAndRollbackExitTimeoutCannotClosePostReadyOwner() {
        val f = Fixture()
        f.process.lingers = true
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.promoteSwitch()

        assertTrue("the matching promoted target terminal starts rollback", f.result(EngineResults.ENGINE_FAILED, 2L, "target failed"))
        assertEquals(EngineOpState.AWAITING_EXIT, f.orchestrator.opState)
        val targetTicket = f.tickets.current
        assertFalse(
            "a duplicate target terminal is not a rollback terminal and cannot clear the owner",
            f.result(EngineResults.ENGINE_FAILED, 2L, "duplicate target failure"),
        )
        assertEquals(targetTicket, f.tickets.current)
        assertTrue(f.orchestrator.operationTokenHeld)

        f.process.staysSilent()
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertTrue("timeout is not a truthful rollback terminal", f.orchestrator.operationTokenHeld)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertFalse(f.orchestrator.requestNext())
        assertFalse("Start cannot supersede unresolved rollback ownership", f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))

        assertTrue("only explicit Stop may cancel the unresolved watch", f.orchestrator.requestStop())
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertTrue(f.orchestrator.operationTokenHeld)
    }

    /** CT-I06-2.1 / Q64: explicit Stop cancels the watch but transfers its token through VPN and engine cleanup. */
    @Test
    fun explicitStopKeepsPostReadyOwnerUntilVpnAndEngineCleanupFinish() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.promoteSwitch()
        assertTrue(f.orchestrator.operationTokenHeld)

        val engineStopCountBeforeStopCascade = f.engine.calls.count { it == "stop" }
        f.markers.persistResult = false
        assertFalse("a failed Stop marker write does not pretend cleanup completed", f.orchestrator.requestStop())
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue("failed Stop remains the owner until cleanup can be retried", f.orchestrator.operationTokenHeld)
        assertFalse("Start cannot supersede an unresolved Stop", f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))

        f.markers.persistResult = true
        assertTrue("explicit Stop retries the cancelled watch's cleanup", f.orchestrator.requestStop())
        assertEquals(AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertTrue("cancelling the watch transfers, not releases, its operation token", f.orchestrator.operationTokenHeld)

        assertFalse(
            "a target terminal before VPN cleanup cannot release Stop or skip the cascade",
            f.result(EngineResults.ENGINE_FAILED, 2L, "late target failure"),
        )
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
        assertTrue(f.markers.pending)
        assertEquals(engineStopCountBeforeStopCascade, f.engine.calls.count { it == "stop" })
        assertTrue("late target terminal must leave Stop's owner token held", f.orchestrator.operationTokenHeld)

        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_READY))
        assertEquals(1, f.vpn.stops)
        assertTrue(f.orchestrator.operationTokenHeld)
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        assertEquals(engineStopCountBeforeStopCascade + 1, f.engine.calls.count { it == "stop" })
        assertTrue(f.orchestrator.operationTokenHeld)

        assertTrue("only the post-VPN engine terminal completes Stop cleanup", f.result(EngineResults.ENGINE_STOPPED, 2L))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertFalse(f.markers.pending)
        assertFalse("terminal cleanup releases the token", f.orchestrator.operationTokenHeld)
    }

    @Test
    fun failedTargetSessionPromotionNeverCommitsTargetAndRollbackCommitsAfterRestore() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.reachReady(arguments = previousArgs)
        f.transactionTrace.clear()
        // Target promotion fails; incumbent restore in beginRollback and READY completion succeed.
        f.sessionFake.persistResults.add(false)
        f.sessionFake.persistResults.add(true)
        f.sessionFake.persistResults.add(true)
        f.ladderFake.targets += switchTarget()

        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.ready(2L))
        assertEquals("the target is running and has to go first", "stop", f.engine.calls.last())
        f.process.exit()
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(RunRole.ROLLBACK, f.tickets.current?.role)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)
        assertEquals(previous, f.sessionFake.current)

        assertTrue(f.ready(3L))
        assertEquals(
            listOf(
                "ticketWrite", "sessionPersist", "sessionPersist", "ticketWrite",
                "sessionPersist", "ticketCommit",
            ),
            f.transactionTrace,
        )
        assertEquals(RunRole.ROLLBACK, f.tickets.current?.role)
        assertEquals(DispatchCommitState.COMMITTED, f.tickets.current?.commitState)
        assertEquals(3L, f.tickets.current?.committedRunId)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertEquals(previous, f.sessionFake.current)
    }

    /** CT-I06-1.4 / CT-I06-2.1 / Q64: rollback READY needs checked proof; stale target STOPPING cannot poison that owner. */
    @Test
    fun failedCheckedCommitCannotPublishTargetOrRollbackAttribution() {
        val f = Fixture()
        val previous = SessionState("old-line", listOf("old.com"))
        f.sessionFake.current = previous
        f.reachReady()
        f.transactionTrace.clear()
        f.tickets.commitResult = false
        f.ladderFake.targets += switchTarget()

        assertTrue(f.orchestrator.requestNext())
        val targetTicket = requireNotNull(f.tickets.current)
        assertTrue(f.ready(2L)) // matching echo, but target commit fails and rollback is dispatched
        f.process.exit()
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(RunRole.ROLLBACK, f.tickets.current?.role)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)
        assertFalse(
            "a stale target STOPPING receipt cannot move the rollback owner into the stop domain",
            f.orchestrator.onEngineResult(
                EngineResults.ENGINE_STOPPING,
                runId = 2L,
                dispatchId = targetTicket.dispatchId,
                argsDigest = targetTicket.argsDigest,
            ),
        )
        assertEquals("stale target STOPPING leaves rollback STARTING", EngineOpState.STARTING, f.orchestrator.opState)

        assertTrue(f.ready(3L)) // matching rollback echo also cannot substitute for checked commit
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
        assertEquals(DispatchCommitState.PREPARED, f.tickets.current?.commitState)
        val commitFailure = f.switchSteps.last { it.phase == "ROLLBACK_PENDING" }
        assertEquals("false", commitFailure.details["commitProof"])
        assertTrue(commitFailure.expectedGapOpen)
        assertTrue("missing durable rollback proof keeps the same operation owner", f.orchestrator.operationTokenHeld)
        assertTrue("uncommitted rollback READY does not close the guard gap", f.orchestrator.uiState.expectedGapOpen)
        assertFalse("Next stays disabled without a durable rollback proof", f.orchestrator.requestNext())
        assertTrue("explicit Stop may cancel an unresolved rollback proof", f.orchestrator.requestStop())
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue("Stop transfers the same token into cleanup", f.orchestrator.operationTokenHeld)
    }

    /** CT-I06-1.4 / CT-I06-2.1 / Q64: target READY is not rollback proof before a matching rollback ticket exists. */
    @Test
    fun duplicateTargetReadyCannotSettleRollbackBeforeRollbackTicketExists() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        // Target promotion and the attempted incumbent restoration both fail, so no
        // ROLLBACK ticket is installed. A repeated target READY is not rollback proof.
        f.sessionFake.persistResults.add(false)
        f.sessionFake.persistResults.add(false)
        f.ladderFake.targets += switchTarget()

        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.ready(2L))
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertEquals(RunRole.NORMAL, f.tickets.current?.role)
        assertTrue(f.orchestrator.operationTokenHeld)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(
            "incumbent-state persistence failure is a typed failed transition, not rollback success",
            f.switchSteps.any { it.phase == "ROLLBACK_PENDING" && it.expectedGapOpen },
        )

        assertFalse(
            "matching target READY cannot masquerade as rollback READY without a rollback ticket",
            f.ready(2L),
        )
        assertEquals(RunRole.NORMAL, f.tickets.current?.role)
        assertEquals(2L, f.orchestrator.uiState.activeRunId)
        assertTrue(f.orchestrator.operationTokenHeld)
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.switchSteps.none { it.phase == "ROLLED_BACK" })
        assertFalse("Next stays unavailable while rollback ownership is unresolved", f.orchestrator.requestNext())
        assertTrue("explicit Stop is the recovery path", f.orchestrator.requestStop())
        assertTrue(f.orchestrator.operationTokenHeld)
    }

    /** CT-I06-1.4 / CT-I06-2.1 / Q64: failed incumbent persistence cannot close the rollback owner or publish attribution. */
    @Test
    fun rollbackReadyWithoutIncumbentStatePersistenceKeepsWatchUntilExplicitStop() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        // Target promotion and pre-dispatch incumbent restoration succeed; rollback READY restore fails.
        f.sessionFake.persistResults.add(true)
        f.sessionFake.persistResults.add(true)
        f.sessionFake.persistResults.add(false)
        f.ladderFake.targets += switchTarget()

        assertTrue(f.orchestrator.requestNext())
        assertTrue(f.ready(2L))
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "target failed"))
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.ready(3L))

        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertTrue("failed incumbent read-back must not close the rollback owner", f.orchestrator.uiState.expectedGapOpen)
        assertTrue("failed incumbent read-back keeps the operation token held", f.orchestrator.operationTokenHeld)
        assertTrue(
            "failed incumbent read-back is retained as an unresolved rollback transition",
            f.switchSteps.any { it.phase == "ROLLBACK_PENDING" && it.details["statePersisted"] == "false" },
        )
        assertEquals(AttributionStatus.UNVERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
        assertFalse("Next remains unavailable while the post-READY owner is unresolved", f.orchestrator.requestNext())

        assertTrue("explicit Stop is the recovery path that cancels the watch", f.orchestrator.requestStop())
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
    }

    @Test
    fun stoppedAfterReadyDuringActiveSwitchAlsoRollsBack() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        f.promoteSwitch(target = switchTarget())
        // F-01 covers both terminal codes.
        assertTrue(f.result(EngineResults.ENGINE_STOPPED, 2L))
        assertEquals(previousArgs, f.engine.lastArgs)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertTrue(f.ready(3L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
    }

    /** CT-I07-2.5: the guard window opens only for a restart of the engine. */
    @Test
    fun guardWindowOpensForARestartOnlyAndClosesOnCancel() {
        val f = Fixture(holdValidation = true)
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        f.ladderFake.targets += switchTarget()
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertTrue(f.orchestrator.requestNext())
        f.validationFake!!.pending!!.invoke(true, null)
        assertEquals(EngineOpState.STARTING, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        f.process.staysSilent()
        assertTrue(f.orchestrator.uiState.expectedGapOpen)
        // Cancel (requestStop) clears the switch and closes the window immediately.
        assertTrue(f.orchestrator.requestStop())
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertEquals(AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
        assertTrue(f.orchestrator.uiState.stableRunId == null)
        assertTrue(f.orchestrator.uiState.stableConfigToken == null)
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
        // Stale validation result (old generation) must not reach the engine.
        f.validationFake!!.pending!!.invoke(true, null)
        assertTrue(f.engine.calls.none { it == "switchTo" })
        assertEquals(stopsBefore, f.engine.calls.count { it == "stop" })
        assertEquals(EngineOpState.AWAITING_VPN_TERMINAL, f.orchestrator.opState)
    }

    /** CT-I06-2.1 / Q64: only a matching terminal rollback failure closes the owner and records engine-down truth. */
    @Test
    fun rollbackFailureEndsEngineDownWithVisibleErrorAndClearsSwitch() {
        val f = Fixture()
        val previousArgs = listOf("--port", "1080")
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(arguments = previousArgs)
        f.promoteSwitch(target = switchTarget())
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
        // The single bounded rollback restart also fails → engine down + visible error.
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 3L, "rollback failed"))
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)
        assertFalse(f.orchestrator.uiState.expectedGapOpen)
        assertFalse("matching rollback terminal failure closes the operation token", f.orchestrator.operationTokenHeld)
        assertTrue(
            "truthful terminal rollback failure records engine-down without opening a false gap",
            f.switchSteps.any { it.phase == "FAILED" && it.details["engineDown"] == "true" && !it.expectedGapOpen },
        )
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
        f.promoteSwitch()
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
        f.promoteSwitch()
        assertTrue(f.result(EngineResults.ENGINE_FAILED, 2L, "boom"))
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
        f.promoteSwitch()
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
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_READY, runId = 1L, queryId = id))
        assertEquals(
            "status-query observations must not append journal entries",
            journalCountBeforeObservation,
            f.journal.entries().size,
        )
    }

    /**
     * Review finding F-D: a status snapshot is lifecycle-read-only (no owner release, no
     * run-id movement, no journal writes) but must materialize the settled outcome into
     * the sticky render state — the failure detail survives Activity recreation through
     * the status query path (CT-I06-1.6 device witness).
     */
    @Test
    fun statusSnapshotMaterializesTerminalFailureDetailAndSettlesStaleRun() {
        val f = Fixture()
        f.sessionFake.current = SessionState("old-line", listOf("old.com"))
        f.reachReady()
        val journalCountBefore = f.journal.entries().size
        val detail = "ByeDPI завершился до подтверждения готовности (код 4)"
        val id = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_FAILED, runId = 1L, error = detail, queryId = id))
        assertEquals(ProxyUiPhase.FAILED, f.orchestrator.uiState.proxyPhase)
        assertEquals(detail, f.orchestrator.uiState.validationError)
        // R4-05 (supersedes the read-only clause for the no-owner case): an authoritative
        // settled answer about the believed run settles stale lifecycle state (INV7 — a
        // dead run is never treated as READY); the in-flight protection stays pinned in
        // statusSnapshotDoesNotPaintOverAdmittedOwner and EngineStopAckCorrelationTest.
        assertEquals("stale READY settles on the authoritative settled answer", EngineOpState.FAILED, f.orchestrator.opState)
        assertEquals("a snapshot must not append journal entries", journalCountBefore, f.journal.entries().size)
        val stoppedId = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = stoppedId))
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
    }
}
