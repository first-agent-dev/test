package io.github.firstagentdev.byezapret

import android.content.SharedPreferences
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
data class SessionState(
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

    // Shared prefs keys (single vocabulary for the orchestrator promote path and UI).
    const val KEY_SESSION_STATE_JSON = "session_state_json"
    const val KEY_LAST_GOOD_PRESET_JSON = "last_good_preset_json"
    const val KEY_LAST_GOOD_ARGUMENTS = "last_good_arguments"
    const val KEY_LAST_GOOD_ARGV_JSON = "last_good_argv_json"
    const val KEY_LAST_GOOD_LABEL = "last_good_label"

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
        // CT-I05-5.2: a strategy-owned -H scope wins over the session selection;
        // strategies without -H keep today's session behavior.
        val strategyHostlist = preset.strategyHostlist
        val hostlist = if (strategyHostlist != null) {
            strategyHostlist
        } else when (val parsed = ByedpiHostlist.parse(state.hostlistDomains.joinToString("\n"))) {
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

/**
 * Commit-checked shared writer for the session state (STEP-I05-3.1(d)): the
 * orchestrator's promote-on-READY and the UI import path write through this one
 * class, so a promotion can never diverge from what the Activity persists. Legacy
 * last-good keys are removed on every successful write (they only ever served as
 * the pre-session fallback and must not resurrect over a promoted session).
 */
internal class SharedSessionStateWriter(private val prefs: SharedPreferences) {
    fun write(state: SessionState): Boolean = prefs.edit()
        .putString(SessionStateStore.KEY_SESSION_STATE_JSON, SessionStateStore.encode(state))
        .remove(SessionStateStore.KEY_LAST_GOOD_PRESET_JSON)
        .remove(SessionStateStore.KEY_LAST_GOOD_ARGUMENTS)
        .remove(SessionStateStore.KEY_LAST_GOOD_ARGV_JSON)
        .remove(SessionStateStore.KEY_LAST_GOOD_LABEL)
        .commit()

    fun read(): SessionLoadResult = SessionStateStore.decode(
        prefs.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
    )
}
