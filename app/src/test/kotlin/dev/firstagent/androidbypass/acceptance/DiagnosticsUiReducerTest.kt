package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DiagnosticsCoverage
import io.github.firstagentdev.byezapret.DiagnosticsUiReducer
import io.github.firstagentdev.byezapret.EvidenceState
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.9 / TEST-I06-1.9: Diagnostics renders fresh/stale/incomplete/memory-only and
 * engine-layer evidence honestly. Slice 1 never claims a user capability verdict.
 */
class DiagnosticsUiReducerTest {

    private fun health(
        historyComplete: Boolean = true,
        memoryOnly: Long = 0L,
        rejected: Long = 0L,
        droppedCritical: Long = 0L,
        recovered: Boolean = false,
    ) = TelemetryHealth(
        accepted = 10L,
        coalesced = 0L,
        rejected = rejected,
        droppedCritical = droppedCritical,
        historyComplete = historyComplete,
        persisted = 10L,
        memoryOnly = memoryOnly,
        recovered = recovered,
    )

    private fun event(type: TelemetryEventType, atMs: Long) = TelemetryEvent(type = type, timestampMs = atMs)

    /** STEP-I06-5.3 twin strengthening: manual confirmation claims nothing measured. */
    @Test
    fun manualConfirmationEvidenceNeverClaimsMeasuredConnectivityOrYoutubePlayback() {
        val now = 86_400_000L
        // USER_VOTE rows (manual confirmation) are not network or capability evidence:
        // no measured-connectivity or YouTube-playback claim is derivable from them.
        val voteOnly = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.USER_VOTE, now - 1_000L)),
            health(),
            now,
        )
        assertEquals("NOT_RUN", voteOnly.capabilityState)
        assertEquals(DiagnosticsCoverage.NOT_RUN, voteOnly.networkCoverage)
        assertFalse("a manual vote is not engine evidence", voteOnly.engineLayerOnly)

        // Even an explicit USER_CAPABILITY_VERDICT never renders as a capability claim
        // (Slice 1: capabilityState is always NOT_RUN) and never fabricates coverage.
        val withVerdict = DiagnosticsUiReducer.reduce(
            listOf(
                event(TelemetryEventType.USER_VOTE, now - 2_000L),
                event(TelemetryEventType.USER_CAPABILITY_VERDICT, now - 1_000L),
            ),
            health(),
            now,
        )
        assertEquals("NOT_RUN", withVerdict.capabilityState)
        assertEquals(DiagnosticsCoverage.NOT_RUN, withVerdict.networkCoverage)
        assertFalse(withVerdict.engineLayerOnly)
    }

    @Test
    fun rendersFreshStaleIncompleteMemoryOnlyAndEngineLayerEvidenceHonestly() {
        val now = 86_400_000L
        // No events: NOT_RUN, never a healthy empty state.
        val empty = DiagnosticsUiReducer.reduce(emptyList(), health(), nowMs = now)
        assertEquals(EvidenceState.NOT_RUN, empty.evidenceState)
        assertEquals("NOT_RUN", empty.capabilityState)
        assertFalse("an empty journal has no engine-layer evidence", empty.engineLayerOnly)
        assertEquals(DiagnosticsCoverage.NOT_RUN, empty.networkCoverage)

        val recoveredEmpty = DiagnosticsUiReducer.reduce(
            emptyList(),
            health(historyComplete = true, recovered = true),
            nowMs = now,
        )
        assertEquals("corrupt history is not disguised as a clean first run", EvidenceState.INCOMPLETE_HISTORY, recoveredEmpty.evidenceState)
        assertTrue(recoveredEmpty.storageDegraded)

        // Fresh engine events: FRESH, engine-layer only, capability still NOT_RUN.
        val fresh = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.ENGINE_RUN_READY, now - 1_000L)),
            health(),
            nowMs = now,
        )
        assertEquals(EvidenceState.FRESH, fresh.evidenceState)
        assertTrue(fresh.engineLayerOnly)
        assertEquals("NOT_RUN", fresh.capabilityState)
        assertFalse(fresh.storageDegraded)
        val activeCoverage = DiagnosticsUiReducer.reduce(
            listOf(
                event(TelemetryEventType.ENGINE_RUN_READY, now - 1_000L),
                TelemetryEvent(
                    type = TelemetryEventType.TELEMETRY_HEALTH,
                    timestampMs = now,
                    phase = "NETWORK_ACTIVE",
                    payload = mapOf("coverage" to "ACTIVE"),
                ),
            ),
            health(),
            nowMs = now,
        )
        assertEquals(DiagnosticsCoverage.ACTIVE, activeCoverage.networkCoverage)
        assertTrue("physical-network coverage is not an app full-path verdict", activeCoverage.engineLayerOnly)

        // Old events: STALE, never shown as fresh.
        val stale = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.ENGINE_RUN_READY, now - 48L * 3_600_000L)),
            health(),
            nowMs = now,
        )
        assertEquals(EvidenceState.STALE, stale.evidenceState)

        // Incomplete history wins over freshness.
        val incomplete = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.ENGINE_RUN_READY, now - 1_000L)),
            health(historyComplete = false, droppedCritical = 2L),
            nowMs = now,
        )
        assertEquals(EvidenceState.INCOMPLETE_HISTORY, incomplete.evidenceState)
        assertTrue(incomplete.storageDegraded)

        // Memory-only storage is disclosed, not presented as persisted history.
        val memoryOnly = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.ENGINE_RUN_READY, now - 1_000L)),
            health(memoryOnly = 3L),
            nowMs = now,
        )
        assertEquals(EvidenceState.MEMORY_ONLY, memoryOnly.evidenceState)
        assertTrue(memoryOnly.storageDegraded)

        val rejected = DiagnosticsUiReducer.reduce(
            listOf(event(TelemetryEventType.ENGINE_RUN_READY, now - 1_000L)),
            health(historyComplete = true, rejected = 1L),
            nowMs = now,
        )
        assertEquals(EvidenceState.INCOMPLETE_HISTORY, rejected.evidenceState)
        assertTrue("a rejected telemetry row is disclosed as degraded history", rejected.storageDegraded)
    }
}
