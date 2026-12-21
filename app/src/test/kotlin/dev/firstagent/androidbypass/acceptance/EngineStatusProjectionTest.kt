package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ActiveStrategy
import io.github.firstagentdev.byezapret.AttributionStatus
import io.github.firstagentdev.byezapret.DpiUiState
import io.github.firstagentdev.byezapret.EngineStatusProjection
import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategySnapshot
import io.github.firstagentdev.byezapret.engineStatusProjection
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Task 2026-12-21 (notification/status projection): exactly TWO global states on every
 * status surface — the applied strategy (`#N` derives from the catalog) or the coarse
 * phase (stopped / running / switching). Stopping beats transitions, transitions beat
 * the strategy claim; only a VERIFIED committed run with a known line renders a strategy.
 */
class EngineStatusProjectionTest {

    private fun entry(id: String, line: String) = StrategyPoolEntry(
        id = id,
        name = id,
        sourceLine = line,
        provenance = "test",
    )

    private val catalog = listOf(
        entry("s1", "fake-line-alpha"),
        entry("s2", "fake-line-beta"),
    )

    private fun snapshot(line: String?): StrategySnapshot = StrategySnapshot.capture(
        line = line,
        hostlistText = "",
        label = "summary",
        arguments = listOf("--dpi", "120"),
        runId = 7L,
        catalog = catalog,
    )

    private fun runningState(
        attribution: AttributionStatus = AttributionStatus.VERIFIED,
        stableRunId: Long? = 7L,
        pendingTransition: Boolean = false,
    ): DpiUiState = DpiUiState(
        proxyPhase = ProxyUiPhase.RUNNING,
        activeStrategy = ActiveStrategy(line = "fake-line-beta", label = "summary", arguments = listOf("--dpi", "120")),
        activeRunId = 7L,
        stableRunId = stableRunId,
        attributionStatus = attribution,
        pendingTransition = pendingTransition,
    )

    @Test
    fun verifiedRunWithCatalogLineIsStateOneStrategy() {
        val projection = engineStatusProjection(runningState(), snapshot("fake-line-beta"))
        assertEquals(EngineStatusProjection.Strategy(number = 2, line = "fake-line-beta"), projection)
    }

    @Test
    fun verifiedRunWithCustomLineRendersBareStrategyState() {
        val projection = engineStatusProjection(runningState(), snapshot("custom-line"))
        assertEquals(EngineStatusProjection.Strategy(number = null, line = "custom-line"), projection)
    }

    @Test
    fun pendingTransitionIsSwitchingEvenWhilePhaseStillRunning() {
        val projection = engineStatusProjection(
            runningState(pendingTransition = true),
            snapshot("fake-line-beta"),
        )
        assertEquals(EngineStatusProjection.Switching, projection)
    }

    @Test
    fun startPhasesAreSwitching() {
        val state = DpiUiState(proxyPhase = ProxyUiPhase.STARTING, pendingTransition = true)
        assertEquals(EngineStatusProjection.Switching, engineStatusProjection(state, null))
        val validating = DpiUiState(proxyPhase = ProxyUiPhase.VALIDATING, pendingTransition = true)
        assertEquals(EngineStatusProjection.Switching, engineStatusProjection(validating, null))
    }

    @Test
    fun stoppingBeatsTransitionsAndIsStopped() {
        val state = DpiUiState(proxyPhase = ProxyUiPhase.STOPPING, pendingTransition = true)
        assertEquals(EngineStatusProjection.Stopped, engineStatusProjection(state, null))
    }

    @Test
    fun stoppedFailedAndUnknownAreStopped() {
        for (phase in listOf(ProxyUiPhase.STOPPED, ProxyUiPhase.FAILED, ProxyUiPhase.UNKNOWN)) {
            assertEquals(
                "phase=$phase must render Остановлен",
                EngineStatusProjection.Stopped,
                engineStatusProjection(DpiUiState(proxyPhase = phase), null),
            )
        }
    }

    @Test
    fun runningWithoutCommittedProofIsJustRunning() {
        val unproven = runningState(attribution = AttributionStatus.UNVERIFIED, stableRunId = null)
        assertEquals(EngineStatusProjection.Running, engineStatusProjection(unproven, snapshot("fake-line-beta")))
    }

    @Test
    fun runningWithoutALineIsJustRunning() {
        assertEquals(EngineStatusProjection.Running, engineStatusProjection(runningState(), snapshot(line = null)))
    }
}
