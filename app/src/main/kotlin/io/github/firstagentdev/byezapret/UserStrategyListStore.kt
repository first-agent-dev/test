package io.github.firstagentdev.byezapret

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * STEP-I05-5.4 (UX-P1): редактируемый пользовательский список стратегий.
 * Отсутствующий/битый/чужой-version payload → пинned-стандарт [StrategyPool.entries].
 * Запись commit-checked; отказ записи возвращает false и не трогает прошлый payload.
 */
/**
 * Raw string persistence seam shared by the user-strategy list (the interface
 * survived the legacy stepping store; shape = read/commit-checked write).
 */
internal interface StrategyPoolPersistence {
    fun read(): String?

    /** Commit-checked atomic write; `false` must leave prior state intact. */
    fun write(rawJson: String): Boolean
}

internal class UserStrategyListStore(
    private val persistence: StrategyPoolPersistence,
) {
    fun load(): List<StrategyPoolEntry> {
        val raw = persistence.read()
        if (raw.isNullOrBlank()) return StrategyPool.entries
        val json = runCatching { JSONObject(raw) }.getOrElse { return StrategyPool.entries }
        if (json.optInt("schemaVersion", -1) != SCHEMA_VERSION) return StrategyPool.entries
        val array = json.optJSONArray("strategies") ?: return StrategyPool.entries
        val entries = ArrayList<StrategyPoolEntry>(array.length())
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: return StrategyPool.entries
            val entry = StrategyPoolEntry(
                id = obj.optString("id"),
                name = obj.optString("name"),
                sourceLine = obj.optString("sourceLine"),
                provenance = obj.optString("provenance"),
            )
            if (entry.id.isBlank() || entry.sourceLine.isBlank()) return StrategyPool.entries
            entries.add(entry)
        }
        return entries
    }

    fun save(entries: List<StrategyPoolEntry>): Boolean {
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put(
                "strategies",
                JSONArray().also { array ->
                    entries.forEach { entry ->
                        array.put(
                            JSONObject()
                                .put("id", entry.id)
                                .put("name", entry.name)
                                .put("sourceLine", entry.sourceLine)
                                .put("provenance", entry.provenance),
                        )
                    }
                },
            )
            .toString()
        return persistence.write(payload)
    }

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

/** Commit-checked SharedPreferences-backed persistence для пользовательского списка. */
internal class SharedPrefsUserStrategyListPersistence(
    private val prefs: SharedPreferences,
) : StrategyPoolPersistence {
    override fun read(): String? = prefs.getString(KEY_USER_STRATEGY_LIST_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_USER_STRATEGY_LIST_JSON, rawJson).commit()
}

internal const val KEY_USER_STRATEGY_LIST_JSON = "user_strategy_list_json"
