package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.CascadeMarkersPort
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.EngineClientPort
import io.github.firstagentdev.byezapret.EngineOpState
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.ExitWaitPort
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.RuntimeArgsPort
import io.github.firstagentdev.byezapret.ValidationPort
import io.github.firstagentdev.byezapret.VpnCascadePort
import io.github.firstagentdev.byezapret.VpnModeService
import io.github.firstagentdev.byezapret.VpnUiPhase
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
        override fun start(arguments: List<String>) {
            calls += "start"; order += "start"; lastArgs = arguments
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

    private class Fixture(
        validation: ValidationPort? = null,
        exitWait: ExitWaitPort? = null,
    ) {
        val order = mutableListOf<String>()
        val engine = FakeEngineClient(order)
        val markers = FakeMarkers()
        val vpn = FakeVpn()
        val args = FakeRuntimeArgs(order)
        val orchestrator = EngineOrchestrator(
            engineClient = engine,
            validation = validation ?: FakeValidation(order, autoRespond = true, accepted = true),
            exitWait = exitWait ?: SyncExitWait(order, alive = false),
            runtimeArgs = args,
            markers = markers,
            vpn = vpn,
        )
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
        f.orchestrator.setPreset("Сохранённая пресет-строка", listOf("-s 2"), validated = true)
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
        assertEquals("Сохранённая пресет-строка", last.activeStrategyLabel)
    }

    @Test
    fun setPresetAndVpnPhaseUpdateRenderState() {
        val f = Fixture()
        val states = mutableListOf<DpiUiState>()
        f.orchestrator.attachListener { states += it }
        f.orchestrator.onVpnPhase(VpnUiPhase.RUNNING)
        f.orchestrator.setPreset("pool-03", listOf("--fake-sni", "google.com"), validated = true, warning = "w")
        val last = states.last()
        assertEquals(VpnUiPhase.RUNNING, last.vpnPhase)
        assertEquals("pool-03", last.activeStrategyLabel)
        assertEquals(listOf("--fake-sni", "google.com"), last.activeArguments)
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
}
