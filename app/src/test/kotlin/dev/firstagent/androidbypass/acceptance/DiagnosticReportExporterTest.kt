package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DiagnosticReportExporter
import io.github.firstagentdev.byezapret.ReportAliasRegistry
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.8 / TEST-I06-1.8: manual allowlist export with a fresh report nonce and
 * per-report aliases. Only allowlisted fields are projected; planted secrets and unknown
 * fields fail closed (dropped); clipboard ≤64 KiB and file ≤512 KiB with typed omissions.
 */
class DiagnosticReportExporterTest {

    @Test
    fun projectsOnlyAllowlistedAliasesWithinClipboardAndFileBudgets() {
        val events = listOf(
            TelemetryEvent(
                type = TelemetryEventType.ENGINE_RUN_READY,
                timestampMs = 3_600_000L + 123_456L,
                runId = 42L,
                segmentId = 7L,
                phase = "READY",
                payload = mapOf(
                    "configToken" to "internal-config-token",
                    "silenceClass" to "NO_TRAFFIC",
                    "plantedSecret" to "CANARY-SECRET",
                    "rawStrategyLine" to "-f-1 -Qr",
                    "ip" to "203.0.113.7",
                ),
            ),
            TelemetryEvent(
                type = TelemetryEventType.USER_VOTE,
                timestampMs = 7_200_000L,
                runId = 42L,
                phase = "VOTE",
                payload = mapOf("voteKind" to "CLEARED", "mutation" to "CLEARED", "group" to "youtube", "configAlias" to "aabbccddeeff"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.TUNNEL_SEGMENT_CLOSED,
                timestampMs = 7_200_000L,
                runId = 42L,
                segmentId = 7L,
                phase = "CLOSED",
                payload = mapOf("result" to "SWITCH_GAP", "txBytes" to "500", "rxBytes" to "350", "sampleCount" to "2"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_STARTED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-15000",
                segmentId = 7L,
                phase = "STARTED",
                payload = mapOf("silenceClass" to "TX_WITHOUT_RX", "intervalCount" to "3"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_ENDED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-15000",
                segmentId = 7L,
                phase = "ENDED",
                payload = mapOf("silenceClass" to "TX_WITHOUT_RX", "intervalCount" to "3", "voided" to "GAP"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_STARTED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-35000",
                segmentId = 7L,
                phase = "STARTED",
                payload = mapOf("silenceClass" to "OTHER_QUIESCENT", "intervalCount" to "3"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_ENDED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-35000",
                segmentId = 7L,
                phase = "ENDED",
                payload = mapOf("silenceClass" to "OTHER_QUIESCENT", "voided" to "REBASE"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_STARTED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-55000",
                segmentId = 7L,
                phase = "STARTED",
                payload = mapOf("silenceClass" to "NO_TRAFFIC", "intervalCount" to "3"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_ENDED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-55000",
                segmentId = 7L,
                phase = "ENDED",
                payload = mapOf("silenceClass" to "NO_TRAFFIC", "voided" to "RESET"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.RX_ZERO_WINDOW_ENDED,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "rx-42-7-65000",
                segmentId = 7L,
                phase = "ENDED",
                payload = mapOf("voided" to "SNEAKY_REASON"),
            ),
            TelemetryEvent(
                type = TelemetryEventType.SWITCH_TRANSITION,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "switch-42",
                phase = "ROLLED_BACK",
                payload = mapOf(
                    "outcome" to "ROLLED_BACK", "expectedGapOpen" to "false", "latencyMs" to "2500",
                    "fromAlias" to "112233445566", "toAlias" to "ffeeddccbbaa",
                ),
            ),
            TelemetryEvent(
                type = TelemetryEventType.TUNNEL_SEGMENT_CLOSED,
                timestampMs = 7_200_000L,
                runId = 42L,
                segmentId = 8L,
                phase = "CLOSED",
                payload = mapOf("result" to "SCHEDULING_GAP", "txBytes" to "700", "sampleCount" to "3"),
            ),
        )
        val report = DiagnosticReportExporter.build(
            events = events,
            reportNonceHex = "0123456789abcdef0123456789abcdef",
            aliasRegistry = ReportAliasRegistry(),
        )
        // Fresh nonce + per-report aliases; no stable cross-report identity.
        assertTrue(report.reportNonceHex.length == 32)
        assertTrue(report.fileJson.contains("\"runAlias\":\"run-1\""))
        assertTrue(report.fileJson.contains("\"configAlias\":\"cfg-1\""))
        // Coarse time only (hour bucket), never the exact millisecond.
        assertTrue(report.fileJson.contains("\"timestampCoarse\":3600000"))
        assertFalse(report.fileJson.contains("3723456"))
        // Allowlisted fields survive; planted/unknown fields are dropped fail-closed.
        assertTrue(report.fileJson.contains("NO_TRAFFIC"))
        assertTrue(report.fileJson.contains("\"voided\":\"GAP\""))
        assertTrue(report.fileJson.contains("\"voided\":\"REBASE\""))
        assertTrue(report.fileJson.contains("\"voided\":\"RESET\""))
        assertFalse(report.fileJson.contains("SNEAKY_REASON"))
        assertTrue(report.fileJson.contains("CLEARED"))
        assertTrue(report.fileJson.contains("\"configAlias\":\"cfg-2\""))
        assertFalse(report.fileJson.contains("aabbccddeeff"))
        assertTrue(report.fileJson.contains("\"txBytes\":\"500\""))
        assertTrue("scheduling-gap close rows survive the allowlist", report.fileJson.contains("SCHEDULING_GAP"))
        assertTrue(report.fileJson.contains("\"sampleCount\":\"2\""))
        assertTrue(report.fileJson.contains("ROLLED_BACK"))
        assertTrue(report.fileJson.contains("\"fromAlias\":\"cfg-3\""))
        assertTrue(report.fileJson.contains("\"toAlias\":\"cfg-4\""))
        assertFalse(report.fileJson.contains("ffeeddccbbaa"))
        assertFalse(report.fileJson.contains("CANARY-SECRET"))
        assertFalse(report.fileJson.contains("-f-1 -Qr"))
        assertFalse(report.fileJson.contains("203.0.113.7"))
        assertFalse(report.fileJson.contains("internal-config-token"))
        assertTrue(report.omissions.contains("dropped-field:unknown"))
        // Budgets hold.
        assertTrue(report.clipboardJson.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertTrue(report.fileJson.toByteArray(Charsets.UTF_8).size <= 512 * 1024)

        // A second report with the same inputs gets fresh aliases (no stable identity).
        val second = DiagnosticReportExporter.build(
            events = events,
            reportNonceHex = "fedcba9876543210fedcba9876543210",
            aliasRegistry = ReportAliasRegistry(),
        )
        assertTrue(second.fileJson.contains("\"runAlias\":\"run-1\""))
        assertFalse(second.fileJson.contains("0123456789abcdef"))

        // Oversized input is bounded with a typed omission, never a mid-string cut.
        val many = (1..2_000).map { index ->
            TelemetryEvent(
                type = TelemetryEventType.TELEMETRY_HEALTH,
                timestampMs = 3_600_000L,
                runId = index.toLong(),
                payload = mapOf("note" to "x".repeat(200)),
            )
        }
        val bounded = DiagnosticReportExporter.build(
            events = many,
            reportNonceHex = "0123456789abcdef0123456789abcdef",
            aliasRegistry = ReportAliasRegistry(),
        )
        assertTrue(bounded.fileJson.toByteArray(Charsets.UTF_8).size <= 512 * 1024)
        assertTrue(bounded.clipboardJson.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertTrue(bounded.omissions.isNotEmpty())
    }
}
