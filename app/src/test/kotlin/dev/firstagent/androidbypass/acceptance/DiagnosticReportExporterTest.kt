package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DiagnosticReportExporter
import io.github.firstagentdev.byezapret.ReportAliasRegistry
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.8 / TEST-I06-1.8: manual allowlist export with a fresh report nonce and
 * per-report aliases. Only allowlisted fields are projected; planted secrets and unknown
 * fields fail closed (dropped); clipboard ≤64 KiB and full file strictly <256 KiB, with exact per-variant counts.
 */
class DiagnosticReportExporterTest {

    /** CT-I06-1.8 / Q64: typed rollback-pending and engine-down proofs survive the report allowlist. */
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
                    "commitProof" to "true", "statePersisted" to "true", "engineDown" to "false",
                ),
            ),
            TelemetryEvent(
                type = TelemetryEventType.SWITCH_TRANSITION,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "switch-43",
                phase = "ROLLBACK_PENDING",
                payload = mapOf(
                    "outcome" to "ROLLBACK_PENDING", "expectedGapOpen" to "true",
                    "commitProof" to "false", "statePersisted" to "true",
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
            TelemetryEvent(
                type = TelemetryEventType.NEXT_ADMISSION,
                timestampMs = 7_200_000L,
                runId = 42L,
                txId = "admit-7200000-42-1",
                phase = "BUSY",
                payload = mapOf(
                    "admissionReason" to "OPERATION_IN_PROGRESS",
                    "rawInternalDetail" to "CANARY-ADMISSION-DETAIL",
                ),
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
        // F4 (adversarial review 2026-12-21): NEXT_ADMISSION verdict rows survive the
        // exporter allowlist — SAFE_PHASES keeps the claim phase, ENUM_VALUES keeps the
        // enum-names-only payload — and unknown payload keys still drop fail-closed.
        assertTrue(report.fileJson.contains("\"phase\":\"BUSY\""))
        assertTrue(report.fileJson.contains("\"admissionReason\":\"OPERATION_IN_PROGRESS\""))
        assertFalse(report.fileJson.contains("CANARY-ADMISSION-DETAIL"))
        assertTrue(report.fileJson.contains("\"sampleCount\":\"2\""))
        assertTrue(report.fileJson.contains("ROLLED_BACK"))
        assertTrue(report.fileJson.contains("\"fromAlias\":\"cfg-3\""))
        assertTrue(report.fileJson.contains("\"toAlias\":\"cfg-4\""))
        assertTrue(report.fileJson.contains("\"commitProof\":\"true\""))
        assertTrue(report.fileJson.contains("\"statePersisted\":\"true\""))
        assertTrue(report.fileJson.contains("\"engineDown\":\"false\""))
        assertTrue(report.fileJson.contains("\"phase\":\"ROLLBACK_PENDING\""))
        assertTrue(report.fileJson.contains("\"outcome\":\"ROLLBACK_PENDING\""))
        assertTrue(report.fileJson.contains("\"commitProof\":\"false\""))
        assertTrue(report.fileJson.contains("\"expectedGapOpen\":\"true\""))
        assertFalse(report.fileJson.contains("ffeeddccbbaa"))
        assertFalse(report.fileJson.contains("CANARY-SECRET"))
        assertFalse(report.fileJson.contains("-f-1 -Qr"))
        assertFalse(report.fileJson.contains("203.0.113.7"))
        assertFalse(report.fileJson.contains("internal-config-token"))
        assertTrue(report.omissions.contains("dropped-field:unknown"))
        // Budgets hold.
        assertTrue(report.clipboardJson.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertTrue(report.fileJson.toByteArray(Charsets.UTF_8).size < 256 * 1024)

        // A second report with the same inputs gets fresh aliases (no stable identity).
        val second = DiagnosticReportExporter.build(
            events = events,
            reportNonceHex = "fedcba9876543210fedcba9876543210",
            aliasRegistry = ReportAliasRegistry(),
        )
        assertTrue(second.fileJson.contains("\"runAlias\":\"run-1\""))
        assertFalse(second.fileJson.contains("0123456789abcdef"))

        // Q65: row-count and UTF-8 byte limits are independent, and each output variant
        // reports counts against the full source list (not only its own candidate prefix).
        assertEquals(1_000, DiagnosticReportExporter.MAX_EVENTS)
        assertEquals(256 * 1024 - 1, DiagnosticReportExporter.MAX_FILE_BYTES)
        assertEquals(64 * 1024, DiagnosticReportExporter.MAX_CLIPBOARD_BYTES)
        val compactMany = (1..1_002).map { index ->
            TelemetryEvent(
                type = TelemetryEventType.TELEMETRY_HEALTH,
                timestampMs = 3_600_000L,
                runId = index.toLong(),
            )
        }
        val countBounded = DiagnosticReportExporter.build(
            events = compactMany,
            reportNonceHex = "0123456789abcdef0123456789abcdef",
            aliasRegistry = ReportAliasRegistry(),
        )
        val countFileJson = JSONObject(countBounded.fileJson)
        val countClipboardJson = JSONObject(countBounded.clipboardJson)
        val countFileEvents = countFileJson.getJSONArray("events")
        val countClipboardEvents = countClipboardJson.getJSONArray("events")
        assertEquals(1_000, countFileEvents.length())
        assertEquals(1_000, countFileJson.optInt("fileEventsIncluded", -1))
        assertEquals(2, countFileJson.optInt("fileEventsOmitted", -1))
        assertEquals(countFileEvents.length(), countFileJson.optInt("fileEventsIncluded", -1))
        assertEquals("newest event remains in the file report", "run-1000", countFileEvents.getJSONObject(999).getString("runAlias"))
        assertEquals(countClipboardEvents.length(), countClipboardJson.optInt("clipboardEventsIncluded", -1))
        assertEquals(1_002 - countClipboardEvents.length(), countClipboardJson.optInt("clipboardEventsOmitted", -1))
        assertTrue(countBounded.omissions.contains("dropped-event:count-budget"))
        assertTrue(countBounded.omissions.contains("dropped-event:clipboard-budget"))
        assertTrue(countBounded.fileJson.toByteArray(Charsets.UTF_8).size < 256 * 1024)
        assertTrue(countBounded.clipboardJson.toByteArray(Charsets.UTF_8).size <= 64 * 1024)

        // A valid allowlisted worst-case fixture exceeds the file byte budget: the
        // final JSON stays strictly under 256 KiB, remains parseable, and counts whole rows.
        val widePayload = mapOf(
            "silenceClass" to "TX_WITHOUT_RX", "voteKind" to "CONFIRMED", "mutation" to "REPLACED",
            "transportKind" to "CF_WS", "closedBy" to "UPSTREAM_ERROR", "firstStage" to "UNKNOWN",
            "firstRoute" to "CF_PLAIN", "coverage" to "ACTIVE", "role" to "NORMAL",
            "result" to "FAILED", "outcome" to "ROLLBACK_STARTED", "voided" to "REBASE",
            "dcIdx" to "9".repeat(20), "bytesUp" to "8".repeat(20), "bytesDown" to "7".repeat(20),
            "setupMs" to "6".repeat(20), "attemptsCount" to "5".repeat(20), "succeededCount" to "4".repeat(20),
            "intervalCount" to "3".repeat(20), "latencyMs" to "2".repeat(20), "txPackets" to "1".repeat(20),
            "txBytes" to "9".repeat(20), "rxPackets" to "8".repeat(20), "rxBytes" to "7".repeat(20),
            "sampleCount" to "6".repeat(20), "group" to "youtube", "expectedGapOpen" to "true",
            "statePersisted" to "false", "configAlias" to "0123456789ab",
            "fromAlias" to "112233445566", "toAlias" to "ffeeddccbbaa",
        )
        val wideEvents = (1..1_000).map { index ->
            TelemetryEvent(
                type = TelemetryEventType.TELEMETRY_HEALTH,
                timestampMs = 3_600_000L,
                runId = index.toLong(),
                phase = "NETWORK_ACTIVE",
                payload = widePayload,
            )
        }
        assertTrue(
            "wide allowlisted source rows remain valid under the 2-KiB event ceiling",
            wideEvents.all { it.serializedBytes() <= 2 * 1024 },
        )
        val byteBounded = DiagnosticReportExporter.build(
            events = wideEvents,
            reportNonceHex = "fedcba9876543210fedcba9876543210",
            aliasRegistry = ReportAliasRegistry(),
        )
        val fileBytes = byteBounded.fileJson.toByteArray(Charsets.UTF_8).size
        val byteFileJson = JSONObject(byteBounded.fileJson)
        val byteClipboardJson = JSONObject(byteBounded.clipboardJson)
        val fileRowsIncluded = byteFileJson.optInt("fileEventsIncluded", -1)
        val clipboardRowsIncluded = byteClipboardJson.optInt("clipboardEventsIncluded", -1)
        assertTrue("strict file byte ceiling includes the complete JSON metadata", fileBytes < 256 * 1024)
        assertTrue("byte budget omits whole rows from the file", fileRowsIncluded in 1 until 1_000)
        assertEquals(1_000 - fileRowsIncluded, byteFileJson.optInt("fileEventsOmitted", -1))
        assertEquals(fileRowsIncluded, byteFileJson.getJSONArray("events").length())
        assertEquals("byte truncation keeps the newest file row", "run-1000", byteFileJson.getJSONArray("events").getJSONObject(fileRowsIncluded - 1).getString("runAlias"))
        assertTrue(byteBounded.clipboardJson.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
        assertTrue(clipboardRowsIncluded in 1..fileRowsIncluded)
        assertEquals(1_000 - clipboardRowsIncluded, byteClipboardJson.optInt("clipboardEventsOmitted", -1))
        assertEquals(clipboardRowsIncluded, byteClipboardJson.getJSONArray("events").length())
        assertEquals("clipboard is independently capped but retains the newest row", "run-1000", byteClipboardJson.getJSONArray("events").getJSONObject(clipboardRowsIncluded - 1).getString("runAlias"))
        assertTrue(byteBounded.omissions.contains("dropped-event:file-budget"))
        assertTrue(byteBounded.omissions.contains("dropped-event:clipboard-budget"))
    }
}
