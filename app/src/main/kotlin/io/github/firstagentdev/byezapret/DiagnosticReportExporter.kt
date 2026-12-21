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
 * Full-file output is valid JSON with at most 1000 rows and strictly fewer than 256 KiB;
 * clipboard output is an independently counted compact projection ≤64 KiB. Count and
 * UTF-8 byte budgets are enforced separately; whole rows are dropped, never truncated.
 */
internal object DiagnosticReportExporter {
    const val MAX_EVENTS = 1_000
    const val MAX_CLIPBOARD_BYTES = 64 * 1024
    /** Strictly less than 256 KiB, not an inclusive 256-KiB cap. */
    const val MAX_FILE_BYTES = 256 * 1024 - 1

    private val ENUM_VALUES = mapOf(
        "silenceClass" to setOf("NO_TRAFFIC", "TX_WITHOUT_RX", "OTHER_QUIESCENT"),
        "voteKind" to setOf("CONFIRMED", "REJECTED", "CLEARED"),
        "mutation" to setOf("SET", "REPLACED", "CLEARED"),
        "transportKind" to setOf("H2_MEDIA", "DIRECT_WS", "CF_WS", "DIRECT_TCP"),
        "closedBy" to setOf("CLIENT_EOF", "CLIENT_GONE", "UPSTREAM_EOF", "UPSTREAM_ERROR", "LOCAL_CAPACITY", "LOCAL_ERROR", "HANDSHAKE_REJECTED", "CANCELLED"),
        "firstStage" to setOf("DNS", "TCP", "TLS", "UPGRADE", "READY", "UNKNOWN"),
        "firstRoute" to setOf("KWS_MAIN", "KWS_MAIN_FRONTED", "KWS_MEDIA_1", "KWS_MEDIA", "KWS_MEDIA_FRONTED", "CF_TLS", "CF_PLAIN", "DC_TCP"),
        "coverage" to setOf("PENDING", "ACTIVE", "LOST", "UNKNOWN"),
        "role" to setOf("NORMAL", "MANUAL_TARGET", "LAB_APPLY_TARGET", "ROLLBACK"),
        "result" to setOf("STOPPED", "FAILED", "NETWORK_CHANGE", "ENGINE_STARTING", "ENGINE_READY", "SCHEDULING_GAP", "SWITCH_GAP", "SWITCH_GAP_CLOSED", "ENGINE_TERMINAL", "TUNNEL_LOST"),
        "outcome" to setOf("STARTED", "TARGET_SELECTED", "GAP_OPEN", "COMMITTED", "ROLLBACK_STARTED", "ROLLBACK_PENDING", "ROLLED_BACK", "ABORTED", "FAILED", "CANCELLED"),
        "voided" to setOf("GAP", "REBASE", "RESET"),
        "admissionReason" to setOf(
            "OPERATION_IN_PROGRESS",
            "POST_READY_ROLLBACK_WATCH_ACTIVE",
            "STOP_CLEANUP_PENDING",
            "NO_VERIFIED_RUN",
            "COLD_START_REQUIRES_EXPLICIT_START",
            "ENGINE_NOT_READY",
        ),
    )
    private val NUMERIC_KEYS = setOf("dcIdx", "bytesUp", "bytesDown", "setupMs", "attemptsCount", "succeededCount", "intervalCount", "latencyMs", "txPackets", "txBytes", "rxPackets", "rxBytes", "sampleCount")
    private val SAFE_GROUPS = setOf("youtube", "instagram", "discord", "cloudflare", "general", "custom")
    private val SAFE_PHASES = setOf("DISPATCHED", "STARTING", "READY", "STOPPED", "FAILED", "VOTE", "CLOSED", "STARTED", "ENDED", "TARGET_SELECTED", "GAP_OPEN", "COMMITTED", "ROLLBACK_STARTED", "ROLLBACK_PENDING", "ROLLED_BACK", "ABORTED", "CANCELLED", "JOURNAL_RECOVERED", "NETWORK_ACTIVE", "NETWORK_PENDING", "NETWORK_LOST", "NETWORK_UNKNOWN", "NETWORK_CALLBACK_UNAVAILABLE", "ACCEPTED", "BUSY", "NOT_READY", "STALE")

    fun build(
        events: List<TelemetryEvent>,
        reportNonceHex: String,
        aliasRegistry: ReportAliasRegistry = ReportAliasRegistry(),
    ): DiagnosticReport {
        require(reportNonceHex.length == 32 && reportNonceHex.all { it in "0123456789abcdef" }) {
            "report nonce must be 128-bit lowercase hex"
        }

        // The journal is ordered oldest-to-newest. Bound the input count first, retaining
        // the newest whole rows; the file and clipboard then apply independent byte caps.
        val candidates = events.takeLast(MAX_EVENTS)
        val baseOmissions = mutableListOf<String>()
        if (events.size > candidates.size) addOmission(baseOmissions, "dropped-event:count-budget")
        val projectedRows = candidates.map { event ->
            val row = project(event, aliasRegistry, baseOmissions)
            ProjectedRow(
                value = row,
                jsonBytes = row.toString().toByteArray(Charsets.UTF_8).size,
            )
        }

        val file = fitVariant(
            reportNonceHex = reportNonceHex,
            rows = projectedRows,
            sourceEventCount = events.size,
            baseOmissions = baseOmissions,
            maxBytes = MAX_FILE_BYTES,
            variant = FILE_VARIANT,
        )
        val clipboard = fitVariant(
            reportNonceHex = reportNonceHex,
            rows = projectedRows,
            sourceEventCount = events.size,
            baseOmissions = baseOmissions,
            maxBytes = MAX_CLIPBOARD_BYTES,
            variant = CLIPBOARD_VARIANT,
        )
        return DiagnosticReport(
            clipboardJson = clipboard.json,
            fileJson = file.json,
            omissions = (file.omissions + clipboard.omissions).distinct(),
            reportNonceHex = reportNonceHex,
        )
    }

    private data class ProjectedRow(
        val value: JSONObject,
        val jsonBytes: Int,
    )

    private data class ReportVariant(
        val includedField: String,
        val omittedField: String,
        val budgetOmission: String,
    )

    private data class VariantReport(
        val json: String,
        val omissions: List<String>,
    )

    /**
     * Select newest rows first, then restore chronological order. Size estimates use the
     * exact UTF-8 row encodings and exact empty-report envelope/count metadata; the final
     * serialized JSON is measured again and oldest selected rows are removed if necessary.
     */
    private fun fitVariant(
        reportNonceHex: String,
        rows: List<ProjectedRow>,
        sourceEventCount: Int,
        baseOmissions: List<String>,
        maxBytes: Int,
        variant: ReportVariant,
    ): VariantReport {
        val selectedNewestFirst = mutableListOf<ProjectedRow>()
        var selectedRowBytes = 0
        for (row in rows.asReversed()) {
            val included = selectedNewestFirst.size + 1
            val omitted = sourceEventCount - included
            val emptyEnvelopeBytes = encode(
                reportNonceHex = reportNonceHex,
                rows = emptyList(),
                omissions = baseOmissions,
                included = included,
                omitted = omitted,
                variant = variant,
            ).toByteArray(Charsets.UTF_8).size
            val estimatedBytes = emptyEnvelopeBytes - EMPTY_ARRAY_BYTES + selectedRowBytes +
                row.jsonBytes + included - 1 // JSON array commas.
            if (estimatedBytes > maxBytes) break
            selectedNewestFirst += row
            selectedRowBytes += row.jsonBytes
        }

        val omissions = baseOmissions.toMutableList()
        if (selectedNewestFirst.size < rows.size) addOmission(omissions, variant.budgetOmission)
        fun encodeSelected(): String = encode(
            reportNonceHex = reportNonceHex,
            rows = selectedNewestFirst.asReversed().map(ProjectedRow::value),
            omissions = omissions,
            included = selectedNewestFirst.size,
            omitted = sourceEventCount - selectedNewestFirst.size,
            variant = variant,
        )

        var json = encodeSelected()
        while (json.toByteArray(Charsets.UTF_8).size > maxBytes && selectedNewestFirst.isNotEmpty()) {
            selectedNewestFirst.removeAt(selectedNewestFirst.lastIndex)
            addOmission(omissions, variant.budgetOmission)
            json = encodeSelected()
        }
        check(json.toByteArray(Charsets.UTF_8).size <= maxBytes) {
            "diagnostic report envelope exceeds its byte budget"
        }
        return VariantReport(json = json, omissions = omissions)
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
                    key == "expectedGapOpen" || key == "statePersisted" || key == "commitProof" || key == "engineDown" ->
                        value == "true" || value == "false"
                    else -> false
                }
                if (accepted) safe.put(key, value) else addOmission(omissions, "dropped-field:unknown")
            }
            put("payload", safe)
        }
        return row
    }

    private fun encode(
        reportNonceHex: String,
        rows: List<JSONObject>,
        omissions: List<String>,
        included: Int,
        omitted: Int,
        variant: ReportVariant,
    ): String {
        val array = JSONArray()
        rows.forEach(array::put)
        val omissionArray = JSONArray()
        omissions.forEach(omissionArray::put)
        return JSONObject().apply {
            put("schemaVersion", 1)
            put("reportNonce", reportNonceHex)
            put("events", array)
            put(variant.includedField, included)
            put(variant.omittedField, omitted)
            put("omissions", omissionArray)
        }.toString()
    }

    private fun addOmission(target: MutableList<String>, value: String) {
        if (value in target) return
        if (target.size < MAX_OMISSIONS) {
            target += value
        } else if (target.lastOrNull() != "omissions-truncated") {
            target[MAX_OMISSIONS - 1] = "omissions-truncated"
        }
    }

    private const val COARSE_TIME_MS = 3_600_000L
    private const val EMPTY_ARRAY_BYTES = 2
    private const val MAX_OMISSIONS = 256
    private val FILE_VARIANT = ReportVariant(
        includedField = "fileEventsIncluded",
        omittedField = "fileEventsOmitted",
        budgetOmission = "dropped-event:file-budget",
    )
    private val CLIPBOARD_VARIANT = ReportVariant(
        includedField = "clipboardEventsIncluded",
        omittedField = "clipboardEventsOmitted",
        budgetOmission = "dropped-event:clipboard-budget",
    )
}
