package io.github.firstagentdev.byezapret

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Raw JSON payload seam shared by the user-strategy list and the RunJournal
 * (one interface, review F7): read + commit-checked write.
 */
internal interface JsonPayloadPersistence {
    fun read(): String?

    /** Commit-checked atomic write; `false` must leave prior state intact. */
    fun write(rawJson: String): Boolean
}

/**
 * STEP-I05-5.4 (UX-P1): редактируемый пользовательский список стратегий.
 * Отсутствующий/битый/чужой-version payload → пинned-стандарт [StrategyPool.entries].
 * Запись commit-checked; отказ записи возвращает false и не трогает прошлый payload.
 */
internal class UserStrategyListStore(
    private val persistence: JsonPayloadPersistence,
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
        val current = if (json.optInt("poolRevision", 1) < StrategyPool.REVISION) migrated(entries) else entries
        // INV12.7 (owner, 2026-12-24): the standard list first, in its own order, then the user's own
        // lines in his. The numbers of the standard lines therefore never move when he adds one.
        return current.sortedBy { entry ->
            StrategyPool.entries.indexOfFirst { it.sourceLine == entry.sourceLine }.takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
    }

    /**
     * The standard list changed after this list was saved: drop its retired lines, keep
     * everything else and add the new standard lines. An edited
     * standard line becomes the user's own (INV12: an id belongs to one exact line).
     */
    private fun migrated(saved: List<StrategyPoolEntry>): List<StrategyPoolEntry> {
        val standard = StrategyPool.entries.associateBy { it.sourceLine }
        val kept = saved.filter { it.sourceLine !in StrategyPool.retiredLines }.map { entry ->
            standard[entry.sourceLine]
                ?: if (entry.id.startsWith("pool-")) entry.copy(id = userStrategyId(entry.sourceLine)) else entry
        }
        return (kept + StrategyPool.entries).distinctBy { it.sourceLine }
    }

    fun save(entries: List<StrategyPoolEntry>): Boolean {
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("poolRevision", StrategyPool.REVISION)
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

/** Id of a line the user added or edited. */
internal fun userStrategyId(line: String): String = "user-" + line.hashCode()

/** Commit-checked SharedPreferences-backed persistence для пользовательского списка. */
internal class SharedPrefsUserStrategyListPersistence(
    private val prefs: SharedPreferences,
) : JsonPayloadPersistence {
    override fun read(): String? = prefs.getString(KEY_USER_STRATEGY_LIST_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_USER_STRATEGY_LIST_JSON, rawJson).commit()
}

internal const val KEY_USER_STRATEGY_LIST_JSON = "user_strategy_list_json"
