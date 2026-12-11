package io.github.firstagentdev.byezapret

import org.json.JSONArray
import org.json.JSONObject

/**
 * Structured, restart-safe session state (architecture review 2026-12-11).
 *
 * The validated strategy line and the hostlist domains are the persisted source of
 * truth; typed preset, label and native argv are derived deterministically. A
 * re-materialized session therefore cannot silently lose hosts the way a flattened
 * argv re-import could (F/G regression classes).
 */
internal data class SessionState(
    val strategyLine: String,
    val hostlistDomains: List<String>,
)

internal sealed interface SessionLoadResult {
    data object Absent : SessionLoadResult
    data class Corrupt(val reason: String) : SessionLoadResult
    data class Valid(val state: SessionState) : SessionLoadResult
}

internal sealed interface SessionMaterializeResult {
    data class Materialized(
        val state: SessionState,
        val preset: ByeDpiPreset,
        val configuration: ByedpiConfiguration,
        val argv: List<String>,
        val label: String,
    ) : SessionMaterializeResult

    data class Invalid(val reason: String) : SessionMaterializeResult
}

internal object SessionStateStore {
    const val SCHEMA_VERSION = 1

    fun encode(state: SessionState): String = JSONObject()
        .put("schemaVersion", SCHEMA_VERSION)
        .put("strategyLine", state.strategyLine)
        .put(
            "hostlistDomains",
            JSONArray().also { array -> state.hostlistDomains.forEach { domain -> array.put(domain) } },
        )
        .toString()

    fun decode(rawJson: String?): SessionLoadResult {
        if (rawJson.isNullOrBlank()) return SessionLoadResult.Absent
        val json = runCatching { JSONObject(rawJson) }.getOrElse {
            return SessionLoadResult.Corrupt("session state is not valid JSON")
        }
        if (json.optInt("schemaVersion", -1) != SCHEMA_VERSION) {
            return SessionLoadResult.Corrupt("unsupported session state schema")
        }
        val domains = runCatching {
            val array = json.getJSONArray("hostlistDomains")
            List(array.length()) { index -> array.getString(index) }
        }.getOrElse {
            return SessionLoadResult.Corrupt("session state hostlist is malformed")
        }
        return SessionLoadResult.Valid(SessionState(json.optString("strategyLine", ""), domains))
    }

    /** Legacy flattened StoredPreset → structured state; blank provenance never yields state. */
    fun deriveFromLegacy(legacy: StoredPreset): SessionState? {
        val line = legacy.sourceProvenance
        if (line.isBlank()) return null
        val domains = ByedpiHostlist.hostlistTextFromArgv(legacy.canonicalArgv)
            .lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toList()
        return SessionState(line, domains)
    }

    /** Deterministic derivation: same state always yields the same validated argv + label. */
    fun materialize(state: SessionState, neutralArguments: List<String>): SessionMaterializeResult {
        val preset = when (val imported = ByedpiCliImporter.parse(state.strategyLine)) {
            is ImportResult.Rejected -> return SessionMaterializeResult.Invalid(imported.message)
            is ImportResult.Accepted -> imported.preset
        }
        val hostlist = when (val parsed = ByedpiHostlist.parse(state.hostlistDomains.joinToString("\n"))) {
            is HostlistResult.Rejected ->
                return SessionMaterializeResult.Invalid("hostlist: ${parsed.reason}")
            is HostlistResult.Accepted -> parsed.hostlist
        }
        val configuration = ByedpiConfiguration(preset, hostlist)
        val argv = try {
            configuration.toNativeArgv() + neutralArguments
        } catch (error: IllegalArgumentException) {
            return SessionMaterializeResult.Invalid(error.message ?: "native composition failed")
        }
        return SessionMaterializeResult.Materialized(
            state = state,
            preset = preset,
            configuration = configuration,
            argv = argv,
            label = configuration.summary(),
        )
    }
}
