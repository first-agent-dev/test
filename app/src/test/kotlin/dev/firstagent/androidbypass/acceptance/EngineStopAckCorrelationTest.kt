package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.CascadeMarkersPort
import io.github.firstagentdev.byezapret.DispatchCommitState
import io.github.firstagentdev.byezapret.DispatchTicket
import io.github.firstagentdev.byezapret.DispatchTicketStore
import io.github.firstagentdev.byezapret.EngineClientPort
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.EngineResults
import io.github.firstagentdev.byezapret.ExitWaitPort
import io.github.firstagentdev.byezapret.LadderPort
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.RuntimeArgsPort
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.SwitchTarget
import io.github.firstagentdev.byezapret.ValidationPort
import io.github.firstagentdev.byezapret.VpnCascadePort
import io.github.firstagentdev.byezapret.decodeDispatchTicket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R4-05/R4-06 regression oracles (INV7 callback lifecycle + projection SSOT):
 *
 * - every explicit Stop caller receives a fresh acknowledgement, correlated by the
 *   stop request id the service echoes — a fresh/isolated service process that cannot
 *   echo run/dispatch identity must still settle the switch/stop cascade (the observed
 *   device deadlock: switch stop-in-IDLE ack rejected by run-identity fencing, the
 *   Start button then refused with «UI start not admitted by orchestrator» forever);
 * - run-identity fencing still rejects uncorrelated identity-less terminals;
 * - with no owner in flight, an authoritative settled snapshot about the believed run
 *   settles stale READY/FAILED state instead of rendering a healthy dead engine.
 */
class EngineStopAckCorrelationTest {

    // ---------- fakes ----------

    private class FakeEngineClient : EngineClientPort {
        val calls = mutableListOf<String>()
        var lastArgs: List<String> = emptyList()
        var lastDispatchTicketJson: String? = null
        val stopRequestIds = mutableListOf<Long>()
        override fun start(arguments: List<String>) {
            calls += "start"; lastArgs = arguments
        }

        override fun start(arguments: List<String>, dispatchTicketJson: String?) {
            start(arguments)
            lastDispatchTicketJson = dispatchTicketJson
        }

        override fun stop() {
            calls += "stop"; stopRequestIds += 0L
        }

        override fun stop(requestId: Long) {
            calls += "stop"; stopRequestIds += requestId
        }

        override fun queryStatus(queryId: Long) {
            calls += "queryStatus"
        }
    }

    private class AutoValidation : ValidationPort {
        override fun validate(arguments: List<String>, onResult: (Boolean, String?) -> Unit) {
            onResult(true, null)
        }
    }

    /** Exit-wait that never fires on its own; tests complete the pending edge explicitly. */
    private class DeferredExitWait : ExitWaitPort {
        private val pending = ArrayDeque<Pair<() -> Unit, () -> Unit>>()
        val arms: Int get() = pending.size

        override fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit) {
            pending.addLast(onExited to onTimeout)
        }

        fun fireExit() {
            val (onExited, _) = pending.removeFirstOrNull() ?: error("no pending exit wait")
            onExited()
        }
    }

    private class FakeRuntimeArgs : RuntimeArgsPort {
        val calls = mutableListOf<String>()
        override fun persist(arguments: List<String>): Boolean {
            calls += "persist"; return true
        }

        override fun clear() {
            calls += "clearArgs"
        }
    }

    private class FakeMarkers : CascadeMarkersPort {
        var pending = false
        var enginePhase = false
        val log = mutableListOf<String>()
        override fun persistStopMarkers(): Boolean {
            log += "persistMarkers"; pending = true; enginePhase = false; return true
        }

        override fun markEnginePhase(): Boolean {
            log += "markEnginePhase"; enginePhase = true; return true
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
        override fun queryStatus() {
            queries++
        }

        override fun stop() {
            stops++
        }
    }

    private class FakeLadder : LadderPort {
        val targets = ArrayDeque<SwitchTarget>()
        override fun nextTarget(excluded: List<String>): SwitchTarget? = targets.removeFirstOrNull()
    }

    private class FakeSessionState : SessionStatePort {
        var current: SessionState? = null
        val persisted = mutableListOf<SessionState>()
        override fun current(): SessionState? = current
        override fun persist(state: SessionState): Boolean {
            persisted += state; current = state; return true
        }
    }

    private class FakeDispatchTicketStore : DispatchTicketStore {
        var current: DispatchTicket? = null
        override fun read(): DispatchTicket? = current
        override fun write(ticket: DispatchTicket): Boolean {
            current = ticket; return true
        }

        override fun commit(dispatchId: String, runId: Long): Boolean {
            val ticket = current ?: return false
            if (ticket.dispatchId != dispatchId) return false
            if (ticket.commitState == DispatchCommitState.COMMITTED) return ticket.committedRunId == runId
            current = ticket.copy(commitState = DispatchCommitState.COMMITTED, committedRunId = runId)
            return true
        }
    }

    private class Fixture {
        val engine = FakeEngineClient()
        val validation = AutoValidation()
        val exitWait = DeferredExitWait()
        val args = FakeRuntimeArgs()
        val markers = FakeMarkers()
        val vpn = FakeVpn()
        val ladder = FakeLadder()
        val session = FakeSessionState()
        val tickets = FakeDispatchTicketStore()
        val orchestrator = EngineOrchestrator(
            engineClient = engine,
            validation = validation,
            exitWait = exitWait,
            runtimeArgs = args,
            markers = markers,
            vpn = vpn,
            ladder = ladder,
            sessionState = session,
            runJournal = null,
            dispatchTicketStore = tickets,
            profileKeyProvider = { PoolProfileKey(NetworkType.WIFI, "scope-hash", "rev-test") },
        )

        /** Drives the fixture to a verified READY run through the pre-validated start path. */
        fun reachReady(runId: Long = 1L, arguments: List<String> = listOf("--port", "1080")) {
            require(orchestrator.requestStart(arguments, preValidated = true))
            exitWait.fireExit() // the start flow's exit-wait completes → persist + dispatch
            ready(runId)
            check(orchestrator.opState == EngineOpState.READY) { "fixture not READY: ${orchestrator.opState}" }
        }

        fun ready(runId: Long): Boolean = result(EngineResults.ENGINE_READY, runId)

        fun result(resultCode: Int, runId: Long): Boolean {
            val ticket = decodeDispatchTicket(engine.lastDispatchTicketJson)
            return orchestrator.onEngineResult(
                resultCode,
                runId = runId,
                dispatchId = ticket?.dispatchId,
                argsDigest = ticket?.argsDigest,
            )
        }

        /** The fresh/isolated-service process shape: terminal without run/dispatch echo. */
        fun identityLessStopAck(stopRequestId: Long, retainedRunId: Long): Boolean =
            orchestrator.onEngineResult(
                EngineResults.ENGINE_STOPPED,
                runId = retainedRunId,
                stopRequestId = stopRequestId,
            )

        fun switchTarget(
            line: String = "chosen-row",
            arguments: List<String> = listOf("--split", "9"),
            label: String = "Chosen",
        ) = SwitchTarget(arguments, label, SessionState(line, listOf("new.com")))
    }

    // ---------- R4-06: correlated stop acknowledgement settles the owner ----------

    /**
     * The observed device deadlock (startHevVpn…): a strategy switch dispatches a stop,
     * a fresh/isolated engine service answers the stop-in-IDLE terminal WITHOUT run or
     * dispatch echo, run-identity fencing drops that fresh acknowledgement, the switch
     * transaction never reaches exit-wait and the admission gate is held forever — the
     * next Start returns «UI start not admitted by orchestrator».
     */
    @Test
    fun switchStopAckWithoutRunIdentityCompletesSwitchToPromote() {
        val f = Fixture()
        f.session.current = SessionState("old-line", listOf("old.com"))
        f.orchestrator.setPreset(ActiveStrategy("old-line", "Old", listOf("--port", "1080")), validated = true)
        f.reachReady(runId = 3L)
        val target = f.switchTarget()

        assertTrue("row tap is admitted as a validated switch", f.orchestrator.selectStrategy(target))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        val stopRequestId = f.engine.stopRequestIds.single()
        assertTrue("the dispatched stop carries a request id", stopRequestId > 0L)

        // Fresh service process: retained outcome runId echoes, dispatch identity does not.
        assertTrue(
            "the correlated fresh acknowledgement settles the switch stop edge",
            f.identityLessStopAck(stopRequestId = stopRequestId, retainedRunId = 3L),
        )
        f.exitWait.fireExit()
        assertEquals("switch proceeds to the target start", target.arguments, f.engine.lastArgs)

        assertTrue(f.ready(4L))
        assertEquals(EngineOpState.READY, f.orchestrator.opState)
        assertEquals("target promoted", "chosen-row", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(4L, f.orchestrator.uiState.stableRunId)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
        assertTrue("promoted run holds the rollback watch", f.orchestrator.operationTokenHeld)
    }

    /** The same fresh acknowledgement settles the plain stop cascade (Stop button):
     *  a NoPriorRun-style answer (runId 0) used to be dropped by `callbackRunId <
     *  activeRunId` and left `stopCleanupPending` stuck until process restart. */
    @Test
    fun plainStopAckWithoutRunIdentitySettlesTheCascade() {
        val f = Fixture()
        f.reachReady(runId = 1L)
        assertTrue(f.orchestrator.requestStop())
        assertTrue(f.orchestrator.onVpnCascadeResult(EngineResults.VPN_STOPPED))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        val stopRequestId = f.engine.stopRequestIds.single()

        assertTrue("the correlated fresh acknowledgement settles the cascade", f.identityLessStopAck(stopRequestId = stopRequestId, retainedRunId = 0L))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
        assertEquals("the settled run is no longer rendered as active", AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
        assertFalse("cascade markers are cleared", f.markers.pending)
        assertTrue("the next Start is admitted", f.orchestrator.requestStart(listOf("--port", "1080")))
    }

    /** Run-identity fencing is preserved: uncorrelated identity-less terminals cannot
     *  settle (or advance) the switch owner — only the correlated fresh acknowledgement
     *  or a run-identity-matching terminal may. */
    @Test
    fun uncorrelatedIdentityLessTerminalStaysRejectedDuringSwitch() {
        val f = Fixture()
        f.session.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(runId = 3L)
        assertTrue(f.orchestrator.selectStrategy(f.switchTarget()))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)

        assertFalse(
            "an identity-less terminal without request correlation is not a fresh acknowledgement",
            f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 3L),
        )
        assertEquals("the switch owner stays unresolved", EngineOpState.STOPPING, f.orchestrator.opState)

        assertFalse(
            "a foreign request id does not settle our stop edge",
            f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 3L, stopRequestId = 999L),
        )
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
    }

    /**
     * The service's stop-deadline kill exits the isolated process with no terminal at all.
     * The authoritative process exit — never an inferred timeout — settles the stop edge.
     */
    @Test
    fun switchStopDeadlineExitWithoutTerminalCompletesSwitch() {
        val f = Fixture()
        f.session.current = SessionState("old-line", listOf("old.com"))
        f.reachReady(runId = 2L)
        val target = f.switchTarget()
        assertTrue(f.orchestrator.selectStrategy(target))
        val stopRequestId = f.engine.stopRequestIds.single()

        // Correlated phase ack arms the exit-proof fallback; then the process dies.
        assertTrue(
            f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPING, runId = 2L, stopRequestId = stopRequestId),
        )
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)
        f.exitWait.fireExit()
        f.exitWait.fireExit()
        assertEquals("switch proceeds to the target start after engine-process exit", target.arguments, f.engine.lastArgs)

        assertTrue(f.ready(3L))
        assertEquals("target promoted", "chosen-row", f.orchestrator.uiState.activeStrategy.line)
        assertEquals(3L, f.orchestrator.uiState.stableRunId)
    }

    // ---------- R4-05: authoritative snapshot settles stale lifecycle state ----------

    /** INV7: on process death no unverified run is treated as READY; the projection heals
     *  from the authoritative settled answer and the next command is admitted again. */
    @Test
    fun staleReadyAfterEngineDeathSettlesOnAuthoritativeSnapshot() {
        val f = Fixture()
        f.reachReady(runId = 1L)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)

        // Engine died out of band; the app learns it through its own status query.
        val queryId = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = queryId))

        assertEquals("stale READY settles to IDLE", EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(ProxyUiPhase.STOPPED, f.orchestrator.uiState.proxyPhase)
        assertEquals(AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
        assertFalse("no owner token is left holding admission", f.orchestrator.operationTokenHeld)
        assertTrue(
            "the next Start is admitted instead of reading stale READY forever",
            f.orchestrator.requestStart(listOf("--port", "1080")),
        )
    }

    /** F-D preservation: a snapshot never paints over — or settles — in-flight work. */
    @Test
    fun authoritativeSnapshotNeverSettlesWhileOwnerInFlight() {
        val f = Fixture()
        f.reachReady(runId = 1L)
        assertTrue(f.orchestrator.selectStrategy(f.switchTarget()))
        assertEquals(EngineOpState.STOPPING, f.orchestrator.opState)

        val queryId = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = queryId))
        assertEquals("in-flight switch owns the state", EngineOpState.STOPPING, f.orchestrator.opState)
    }

    /** A settled answer about an OLDER run must not settle the believed current run. */
    @Test
    fun staleSnapshotOfOlderRunRendersOnly() {
        val f = Fixture()
        f.reachReady(runId = 2L)
        val queryId = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = queryId))
        assertEquals("older-run answer cannot settle the live run", EngineOpState.READY, f.orchestrator.opState)
        assertEquals(AttributionStatus.VERIFIED, f.orchestrator.uiState.attributionStatus)
    }

    /** The failure flavour of the stale-READY hole: stale FAILED settles on its answer. */
    @Test
    fun staleFailedStateSettlesOnAuthoritativeStoppedSnapshot() {
        val f = Fixture()
        require(f.orchestrator.requestStart(listOf("--port", "1080"), preValidated = true))
        f.exitWait.fireExit()
        assertTrue(f.result(EngineResults.ENGINE_FAILED, runId = 1L))
        assertNotNull(f.orchestrator.uiState.validationError)
        assertEquals(EngineOpState.FAILED, f.orchestrator.opState)

        val queryId = f.orchestrator.requestStatusQuery()
        assertTrue(f.orchestrator.onEngineResult(EngineResults.ENGINE_STOPPED, runId = 1L, queryId = queryId))
        assertEquals(EngineOpState.IDLE, f.orchestrator.opState)
        assertEquals(AttributionStatus.NONE, f.orchestrator.uiState.attributionStatus)
    }
}
