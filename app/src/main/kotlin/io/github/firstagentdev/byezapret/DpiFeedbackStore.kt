package io.github.firstagentdev.byezapret

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/** CT-I05-3.3 vote kinds: 👍 = confirmed, 👍 = rejected; absence = UNTESTED. */
internal enum class FeedbackVote { CONFIRMED, REJECTED }

/** CT-I06-1.5: typed accepted-mutation result of one toggle. */
internal enum class FeedbackToggleKind { SET, REPLACED, CLEARED }

internal data class FeedbackToggleOutcome(
    val kind: FeedbackToggleKind,
    val persisted: Boolean,
)

/**
 * One 👍/👎 binding. Display/toggle key = `(strategyHash, group)`
 * (CT-I05-3.3 amendment 2026-12-13, BUG-F1); `sessionRunId` := the engine
 * runId of the vote's run — provenance for telemetry only; `strategyId` +
 * `strategyHash` pin the strategy identity; `networkType` +
 * `activeDomainSetHash` + `engineRevision` pin the profile context of the vote.
 */
internal data class FeedbackRecord(
    val sessionRunId: Long,
    val timestamp: Long,
    val group: String,
    val vote: FeedbackVote,
    val strategyId: String,
    val strategyHash: String,
    val networkType: NetworkType,
    val activeDomainSetHash: String,
    val engineRevision: String,
)

internal interface FeedbackPersistence {
    fun read(): String?

    /** Commit-checked atomic write. */
    fun write(rawJson: String): Boolean
}

/**
 * CT-I05-3.3 (amendment 2026-12-13): one vote per `(strategyHash, group)` —
 * visible across ladder runs, restarts and context changes (BUG-F1); toggling
 * the same vote removes the row (back to UNTESTED), switching replaces in
 * place and refreshes the record's provenance. Absence of a row IS the
 * UNTESTED state — it is never stored explicitly. Corrupt persistence
 * degrades to an empty store.
 */
internal class DpiFeedbackStore(
    private val persistence: FeedbackPersistence,
) {
    /** Toggle semantics: same vote again clears; a different vote replaces. Returns persistence success. */
    fun toggle(record: FeedbackRecord): Boolean = toggleTyped(record).persisted

    /**
     * CT-I06-1.5: typed accepted-mutation result. Telemetry records only an accepted
     * mutation; persistence failure is reported truthfully via [FeedbackToggleOutcome.persisted].
     */
    fun toggleTyped(record: FeedbackRecord): FeedbackToggleOutcome {
        val records = load()
        val index = records.indexOfFirst { existing ->
            existing.strategyHash == record.strategyHash && existing.group == record.group
        }
        val kind = when {
            index < 0 -> {
                records.add(record)
                FeedbackToggleKind.SET
            }
            records[index].vote == record.vote -> {
                records.removeAt(index)
                FeedbackToggleKind.CLEARED
            }
            else -> {
                records[index] = record
                FeedbackToggleKind.REPLACED
            }
        }
        return FeedbackToggleOutcome(kind = kind, persisted = persistence.write(encode(records)))
    }

    fun votesForStrategy(strategyHash: String): Map<String, FeedbackVote> =
        recordsForStrategy(strategyHash).associate { record -> record.group to record.vote }

    /** All current votes; [NextShortlist] ranks by them. */
    fun records(): List<FeedbackRecord> = load()

    fun recordsForStrategy(strategyHash: String): List<FeedbackRecord> =
        load().filter { record -> record.strategyHash == strategyHash }

    private fun load(): MutableList<FeedbackRecord> {
        val raw = persistence.read()
        if (raw.isNullOrBlank()) return mutableListOf()
        val array = runCatching { JSONArray(raw) }.getOrElse { return mutableListOf() }
        return (0 until array.length()).mapNotNull { index ->
            runCatching {
                val json = array.getJSONObject(index)
                FeedbackRecord(
                    sessionRunId = json.getLong("sessionRunId"),
                    timestamp = json.optLong("timestamp", 0L),
                    group = json.getString("group"),
                    vote = FeedbackVote.valueOf(json.getString("vote")),
                    strategyId = json.getString("strategyId"),
                    strategyHash = json.getString("strategyHash"),
                    networkType = NetworkType.valueOf(json.getString("networkType")),
                    activeDomainSetHash = json.getString("activeDomainSetHash"),
                    engineRevision = json.getString("engineRevision"),
                )
            }.getOrNull()
        }.toMutableList()
    }

    private fun encode(records: List<FeedbackRecord>): String =
        JSONArray().also { array ->
            records.forEach { record ->
                array.put(
                    JSONObject()
                        .put("sessionRunId", record.sessionRunId)
                        .put("timestamp", record.timestamp)
                        .put("group", record.group)
                        .put("vote", record.vote.name)
                        .put("strategyId", record.strategyId)
                        .put("strategyHash", record.strategyHash)
                        .put("networkType", record.networkType.name)
                        .put("activeDomainSetHash", record.activeDomainSetHash)
                        .put("engineRevision", record.engineRevision),
                )
            }
        }.toString()
}

/** Strategy identity: list entries use their own id; lines outside the list use [STRATEGY_ID_CUSTOM]. */
internal const val STRATEGY_ID_CUSTOM = "custom"

/** Deterministic strategy hash: lowercase SHA-256 hex of the exact strategy line. */
internal fun strategyHashOf(line: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(line.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte) }

/** Commit-checked SharedPreferences-backed vote persistence (STEP-I05-3.2). */
internal class SharedPrefsFeedbackPersistence(
    private val prefs: android.content.SharedPreferences,
) : FeedbackPersistence {
    override fun read(): String? = prefs.getString(KEY_FEEDBACK_RECORDS_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_FEEDBACK_RECORDS_JSON, rawJson).commit()
}

internal const val KEY_FEEDBACK_RECORDS_JSON = "feedback_records_json"

/**
 * Pure record builder shared by the in-app feedback_panel and the shade vote
 * path (STEP-I05-3.2, CT-I05-6.3): `strategyId` = the catalog entry id passed in by
 * the snapshot seam, else [STRATEGY_ID_CUSTOM]; `strategyHash` pins the exact line.
 */
internal fun feedbackRecordFor(
    sessionRunId: Long,
    timestamp: Long,
    strategyLine: String,
    entryId: String?,
    group: String,
    vote: FeedbackVote,
    networkType: NetworkType,
    activeDomainSetHash: String,
    engineRevision: String,
): FeedbackRecord = FeedbackRecord(
    sessionRunId = sessionRunId,
    timestamp = timestamp,
    group = group,
    vote = vote,
    strategyId = entryId ?: STRATEGY_ID_CUSTOM,
    strategyHash = strategyHashOf(strategyLine),
    networkType = networkType,
    activeDomainSetHash = activeDomainSetHash,
    engineRevision = engineRevision,
)
