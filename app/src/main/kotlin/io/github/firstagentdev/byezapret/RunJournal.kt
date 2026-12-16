package io.github.firstagentdev.byezapret

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * CT-I05-6.4 (Phase C, STEP-I05-6.3): terminal result of one engine run.
 */
internal enum class RunResult { READY, FAILED, STOPPED }

/** Profile key of a run: network × domain-set hash × engine revision (the legacy stepping-store key). */
internal data class PoolProfileKey(
    val networkType: NetworkType,
    val activeDomainSetHash: String,
    val engineRevision: String,
)

/** One appended journal record — the run history atom (CT-I05-6.4). */
internal data class RunJournalEntry(
    val runId: Long,
    val strategyId: String,
    val strategyHash: String,
    val line: String,
    val profileKey: PoolProfileKey,
    val startedAt: Long,
    val endedAt: Long,
    val result: RunResult,
)

/**
 * Append-only bounded run journal (CT-I05-6.4): cap [MAX_ENTRIES] with oldest-first
 * eviction, corrupt payloads fail closed to empty and recover on the next append.
 * Single writer = EngineOrchestrator at accepted engine terminals; readers derive
 * the stepping position (Q63 DECIDED = A — this journal absorbed the legacy stepping store).
 */
internal class RunJournal(
    private val persistence: JsonPayloadPersistence,
    private val strategyIdOf: (String) -> String = { STRATEGY_ID_CUSTOM },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MAX_ENTRIES = 100
        const val PAYLOAD_VERSION = 1
    }

    /** Append one terminal run; `false` = persistence rejected the write (state intact). */
    fun record(
        runId: Long,
        line: String,
        profileKey: PoolProfileKey,
        startedAt: Long,
        result: RunResult,
        strategyId: String? = null,
    ): Boolean {
        val entry = RunJournalEntry(
            runId = runId,
            strategyId = strategyId ?: strategyIdOf(line),
            strategyHash = strategyHashOf(line),
            line = line,
            profileKey = profileKey,
            startedAt = startedAt,
            endedAt = clock(),
            result = result,
        )
        val all = entries().toMutableList()
        val last = all.lastOrNull()
        // Review F11: one terminal record per (runId, result) — a duplicated terminal
        // callback must not append twice (append-only history stays unambiguous).
        if (last != null && last.runId == entry.runId && last.result == entry.result) return true
        all += entry
        while (all.size > MAX_ENTRIES) all.removeAt(0)
        return persistence.write(encode(all))
    }

    /**
     * Last READY entry of [profileKey] whose line is still in [entries] — the
     * line-keyed stepping position (Q61 reorder-safe); null = nothing to derive.
     */
    fun lastReadyCatalogLine(profileKey: PoolProfileKey, catalog: List<StrategyPoolEntry>): String? =
        entries().asReversed().firstOrNull { entry ->
            entry.result == RunResult.READY &&
                entry.profileKey == profileKey &&
                catalog.any { candidate -> candidate.sourceLine == entry.line }
        }?.line

    /** Read-only view in append order (oldest first). */
    fun entries(): List<RunJournalEntry> = decode(persistence.read())

    private fun encode(records: List<RunJournalEntry>): String {
        val array = JSONArray()
        records.forEach { entry ->
            array.put(
                JSONObject().apply {
                    put("runId", entry.runId)
                    put("strategyId", entry.strategyId)
                    put("strategyHash", entry.strategyHash)
                    put("line", entry.line)
                    put(
                        "profileKey",
                        JSONObject().apply {
                            put("networkType", entry.profileKey.networkType.name)
                            put("activeDomainSetHash", entry.profileKey.activeDomainSetHash)
                            put("engineRevision", entry.profileKey.engineRevision)
                        },
                    )
                    put("startedAt", entry.startedAt)
                    put("endedAt", entry.endedAt)
                    put("result", entry.result.name)
                },
            )
        }
        return JSONObject().apply {
            put("schemaVersion", PAYLOAD_VERSION)
            put("entries", array)
        }.toString()
    }

    private fun decode(raw: String?): List<RunJournalEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JSONObject(raw)
            if (root.optInt("schemaVersion", -1) != PAYLOAD_VERSION) return@runCatching emptyList<RunJournalEntry>()
            val array = root.getJSONArray("entries")
            (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                val key = obj.getJSONObject("profileKey")
                RunJournalEntry(
                    runId = obj.getLong("runId"),
                    strategyId = obj.getString("strategyId"),
                    strategyHash = obj.getString("strategyHash"),
                    line = obj.getString("line"),
                    profileKey = PoolProfileKey(
                        networkType = NetworkType.valueOf(key.getString("networkType")),
                        activeDomainSetHash = key.getString("activeDomainSetHash"),
                        engineRevision = key.getString("engineRevision"),
                    ),
                    startedAt = obj.getLong("startedAt"),
                    endedAt = obj.getLong("endedAt"),
                    result = RunResult.valueOf(obj.getString("result")),
                )
            }
        }.getOrElse { emptyList() }
    }
}

/** Commit-checked SharedPreferences payload storage for [RunJournal]. */
internal class SharedPrefsJsonPayloadPersistence(
    private val prefs: SharedPreferences,
) : JsonPayloadPersistence {
    override fun read(): String? = prefs.getString(KEY_RUN_JOURNAL_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_RUN_JOURNAL_JSON, rawJson).commit()
}

internal const val KEY_RUN_JOURNAL_JSON = "run_journal_json"
