package io.github.firstagentdev.byezapret

import org.json.JSONArray
import org.json.JSONObject

/** One exported report: compact clipboard JSON + complete file JSON + typed omissions. */
internal data class DiagnosticReport(
    val clipboardJson: String,
    val fileJson: String,
    val omissions: List<String>,
    val reportNonceHex: String,
)

/** Per-report aliases: never a stable cross-report identity or unsalted custom hash. */
internal class ReportAliasRegistry {
    private val configAliases = linkedMapOf<String, String>()
    private val runAliases = linkedMapOf<Long, String>()

    fun configAlias(configToken: String): String = configAliases.getOrPut(configToken) { "cfg-${configAliases.size + 1}" }
    fun runAlias(runId: Long): String = runAliases.getOrPut(runId) { "run-${runAliases.size + 1}" }
}

/**
 * CT-I06-1.8: explicit manual allowlist projector.
 *
 * It constructs new JSON rows from typed fields only. Unknown keys/values are dropped
 * fail-closed; raw config tokens become report-local aliases; time is hour-coarsened.
 * File output is valid JSON ≤512 KiB, clipboard output is a compact valid prefix ≤64 KiB,
 * and omissions are typed. Whole rows are dropped, never truncated mid-string.
 */
internal object DiagnosticReportExporter {
    const val MAX_CLIPBOARD_BYTES = 64 * 1024
    const val MAX_FILE_BYTES = 512 * 1024

    private val ENUM_VALUES = mapOf(
        "silenceClass" to setOf("NO_TRAFFIC", "TX_WITHOUT_RX", "OTHER_QUIESCENT"),
        "voteKind" to setOf("CONFIRMED", "REJECTED", "CLEARED"),
        "mutation" to setOf("SET", "REPLACED", "CLEARED"),
        "transportKind" to setOf("H2_MEDIA", "DIRECT_WS", "CF_WS", "DIRECT_TCP"),
        "closedBy" to setOf("CLIENT_EOF", "CLIENT_GONE", "UPSTREAM_EOF", "UPSTREAM_ERROR", "LOCAL_CAPACITY", "LOCAL_ERROR", "HANDSHAKE_REJECTED", "CANCELLED"),
        "firstStage" to setOf("DNS", "TCP", "TLS", "UPGRADE", "READY", "UNKNOWN"),
        "firstRoute" to setOf("KWS_MAIN", "KWS_MAIN_FRONTED", "KWS_MEDIA_1", "KWS_MEDIA", "KWS_MEDIA_FRONTED", "CF_TLS", "CF_PLAIN", "DC_TCP"),
        "coverage" to setOf("PENDING", "ACTIVE", "LOST", "UNKNOWN"),
        "voided" to setOf("GAP", "REBASE"),
        "role" to setOf("NORMAL", "MANUAL_TARGET", "LAB_APPLY_TARGET", "ROLLBACK"),
        "result" to setOf("STOPPED", "FAILED", "NETWORK_CHANGE", "ENGINE_STARTING", "ENGINE_READY", "SCHEDULING_GAP", "SWITCH_GAP", "SWITCH_GAP_CLOSED", "ENGINE_TERMINAL", "TUNNEL_LOST"),
        "outcome" to setOf("STARTED", "TARGET_SELECTED", "GAP_OPEN", "COMMITTED", "ROLLBACK_STARTED", "ROLLED_BACK", "ABORTED", "FAILED", "CANCELLED"),
        "voided" to setOf("GAP", "REBASE", "RESET"),
    )
    private val NUMERIC_KEYS = setOf("dcIdx", "bytesUp", "bytesDown", "setupMs", "attemptsCount", "succeededCount", "intervalCount", "latencyMs", "txPackets", "txBytes", "rxPackets", "rxBytes", "sampleCount")
    private val SAFE_GROUPS = setOf("youtube", "instagram", "discord", "cloudflare", "general", "custom")
    private val SAFE_PHASES = setOf("DISPATCHED", "STARTING", "READY", "STOPPED", "FAILED", "VOTE", "CLOSED", "STARTED", "ENDED", "TARGET_SELECTED", "GAP_OPEN", "COMMITTED", "ROLLBACK_STARTED", "ROLLED_BACK", "ABORTED", "CANCELLED", "JOURNAL_RECOVERED", "NETWORK_ACTIVE", "NETWORK_PENDING", "NETWORK_LOST", "NETWORK_UNKNOWN", "NETWORK_CALLBACK_UNAVAILABLE")

    fun build(
        events: List<TelemetryEvent>,
        reportNonceHex: String,
        aliasRegistry: ReportAliasRegistry = ReportAliasRegistry(),
    ): DiagnosticReport {
        require(reportNonceHex.length == 32 && reportNonceHex.all { it in "0123456789abcdef" }) {
            "report nonce must be 128-bit lowercase hex"
        }
        val omissions = mutableListOf<String>()
        val rows = mutableListOf<JSONObject>()
        var estimatedFileBytes = HEADER_ESTIMATE
        for (event in events) {
            val row = project(event, aliasRegistry, omissions)
            val rowBytes = row.toString().toByteArray(Charsets.UTF_8).size + 1
            if (estimatedFileBytes + rowBytes > MAX_FILE_BYTES) {
                addOmission(omissions, "dropped-event:file-budget")
                break
            }
            rows += row
            estimatedFileBytes += rowBytes
        }
        var fileJson = encode(reportNonceHex, rows, omissions)
        while (fileJson.toByteArray(Charsets.UTF_8).size > MAX_FILE_BYTES && rows.isNotEmpty()) {
            rows.removeAt(rows.lastIndex)
            addOmission(omissions, "dropped-event:file-budget")
            fileJson = encode(reportNonceHex, rows, omissions)
        }

        val clipboardOmissions = omissions.toMutableList()
        val clipboardRows = mutableListOf<JSONObject>()
        var estimatedClipboardBytes = HEADER_ESTIMATE
        for (row in rows) {
            val rowBytes = row.toString().toByteArray(Charsets.UTF_8).size + 1
            if (estimatedClipboardBytes + rowBytes > MAX_CLIPBOARD_BYTES) {
                addOmission(clipboardOmissions, "dropped-event:clipboard-budget")
                break
            }
            clipboardRows += row
            estimatedClipboardBytes += rowBytes
        }
        var clipboardJson = encode(reportNonceHex, clipboardRows, clipboardOmissions)
        while (clipboardJson.toByteArray(Charsets.UTF_8).size > MAX_CLIPBOARD_BYTES && clipboardRows.isNotEmpty()) {
            clipboardRows.removeAt(clipboardRows.lastIndex)
            addOmission(clipboardOmissions, "dropped-event:clipboard-budget")
            clipboardJson = encode(reportNonceHex, clipboardRows, clipboardOmissions)
        }
        return DiagnosticReport(
            clipboardJson = clipboardJson,
            fileJson = fileJson,
            omissions = (omissions + clipboardOmissions).distinct(),
            reportNonceHex = reportNonceHex,
        )
    }

    private fun project(
        event: TelemetryEvent,
        aliases: ReportAliasRegistry,
        omissions: MutableList<String>,
    ): JSONObject {
        val row = JSONObject().apply {
            put("type", event.type.name)
            put("timestampCoarse", (event.timestampMs / COARSE_TIME_MS) * COARSE_TIME_MS)
            event.phase?.let { phase ->
                if (phase in SAFE_PHASES) put("phase", phase) else addOmission(omissions, "dropped-phase:unrecognized")
            }
            event.runId?.let { put("runAlias", aliases.runAlias(it)) }
            event.payload["configToken"]?.let { token -> put("configAlias", aliases.configAlias(token)) }
            val safe = JSONObject()
            event.payload.forEach { (key, value) ->
                if (key == "configToken") return@forEach
                if (key == "configAlias" || key == "fromAlias" || key == "toAlias") {
                    if (value.length == 12 && value.all { it in "0123456789abcdef" }) {
                        safe.put(key, aliases.configAlias(value))
                    } else {
                        addOmission(omissions, "dropped-field:unrecognized-alias")
                    }
                    return@forEach
                }
                val accepted = when {
                    key in ENUM_VALUES -> value in ENUM_VALUES.getValue(key)
                    key in NUMERIC_KEYS -> value.length <= 20 && value.all(Char::isDigit)
                    key == "group" -> value in SAFE_GROUPS
                    key == "expectedGapOpen" || key == "statePersisted" -> value == "true" || value == "false"
                    else -> false
                }
                if (accepted) safe.put(key, value) else addOmission(omissions, "dropped-field:unknown")
            }
            put("payload", safe)
        }
        return row
    }

    private fun encode(reportNonceHex: String, rows: List<JSONObject>, omissions: List<String>): String {
        val array = JSONArray()
        rows.forEach(array::put)
        val omissionArray = JSONArray()
        omissions.forEach(omissionArray::put)
        return JSONObject().apply {
            put("schemaVersion", 1)
            put("reportNonce", reportNonceHex)
            put("events", array)
            put("omissions", omissionArray)
        }.toString()
    }

    private fun addOmission(target: MutableList<String>, value: String) {
        if (target.size < MAX_OMISSIONS) {
            target += value
        } else if (target.lastOrNull() != "omissions-truncated") {
            target[MAX_OMISSIONS - 1] = "omissions-truncated"
        }
    }

    private const val COARSE_TIME_MS = 3_600_000L
    private const val HEADER_ESTIMATE = 160
    private const val MAX_OMISSIONS = 256
}
