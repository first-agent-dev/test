package io.github.firstagentdev.byezapret

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * WS-R ranking snapshot — the committed state of the last synthetic run
 * (TEST-WSR-L2-02). Display-only evidence: it never feeds production decisions,
 * selection, or plan writes (WS-R contract 5). Schema is versioned; any parse
 * failure fails closed to "no snapshot" (contract 6).
 */
internal data class RankingSnapshot(
    val createdAtMs: Long,
    val entries: List<RankedStrategy>,
) {
    fun toJson(): String {
        val json = JSONObject()
        json.put("wsrVersion", SCHEMA_VERSION)
        json.put("createdAtMs", createdAtMs)
        val array = JSONArray()
        for (r in entries) {
            val obj = JSONObject()
            obj.put("id", r.entry.id)
            obj.put("name", r.entry.name)
            obj.put("sourceLine", r.entry.sourceLine)
            obj.put("provenance", r.entry.provenance)
            obj.put("score", r.score.score)
            obj.put("validRounds", r.score.validRounds)
            obj.put("candidatePasses", r.score.candidatePasses)
            obj.put("neutralPasses", r.score.neutralPasses)
            obj.put("passRate", r.score.passRate)
            obj.put("uplift", r.score.uplift)
            obj.put("passRateLower", r.score.passRateLower)
            obj.put("upliftLower", r.score.upliftLower)
            obj.put("workability", r.workability.name)
            obj.put("tier", r.tier)
            array.put(obj)
        }
        json.put("entries", array)
        return json.toString()
    }

    companion object {
        const val SCHEMA_VERSION = 1

        /** Fail-closed: corrupt/foreign payloads return null, never a partial snapshot. */
        fun fromJson(raw: String): RankingSnapshot? {
            return runCatching {
                val json = JSONObject(raw)
                if (json.optInt("wsrVersion", -1) != SCHEMA_VERSION) return null
                val array = json.optJSONArray("entries") ?: return null
                val entries = ArrayList<RankedStrategy>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: return null
                    val entry = StrategyPoolEntry(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        sourceLine = obj.getString("sourceLine"),
                        provenance = obj.getString("provenance"),
                    )
                    val score = StrategyScore(
                        strategyId = entry.id,
                        name = entry.name,
                        validRounds = obj.getInt("validRounds"),
                        candidatePasses = obj.getInt("candidatePasses"),
                        neutralPasses = obj.getInt("neutralPasses"),
                        passRate = obj.getDouble("passRate"),
                        uplift = obj.getDouble("uplift"),
                        passRateLower = obj.getDouble("passRateLower"),
                        upliftLower = obj.getDouble("upliftLower"),
                        score = obj.getDouble("score"),
                    )
                    val workability = Workability.valueOf(obj.getString("workability"))
                    entries.add(RankedStrategy(entry, score, workability, obj.getInt("tier")))
                }
                RankingSnapshot(json.getLong("createdAtMs"), entries)
            }.getOrNull()
        }
    }
}

/** Typed store result (engineering contract rule 5): a failed commit is never reported as success. */
internal sealed interface RankingCommitResult {
    data class Committed(val logFile: File, val logSeq: Int) : RankingCommitResult
    data class Failed(val reason: String) : RankingCommitResult
}

/** Commit-checked SharedPreferences payload storage for [RankingSnapshotStore]. */
internal class SharedPrefsWsRankingPersistence(
    private val prefs: android.content.SharedPreferences,
) : JsonPayloadPersistence {
    override fun read(): String? = prefs.getString(KEY_WSR_SNAPSHOT_JSON, null)

    override fun write(rawJson: String): Boolean =
        prefs.edit().putString(KEY_WSR_SNAPSHOT_JSON, rawJson).commit()
}

internal const val KEY_WSR_SNAPSHOT_JSON = "wsr_snapshot_json"

/**
 * WS-R snapshot + run-log store (TEST-WSR-L2-02; contracts 6 and 8).
 *
 * Commit order is evidence-first: the full run log is written (tmp -> rename,
 * verified) BEFORE the snapshot payload, so `Done` can never be claimed without
 * a preserved full log. A failed payload write keeps prior state intact
 * ([JsonPayloadPersistence.write] contract) and keeps the evidence log — the run
 * really happened; only the visible state stays at the previous snapshot.
 *
 * Log sequence `ws-r-run-<seq>.log` is monotonic and capped at [maxRunLogs]
 * (oldest deleted) — storage hygiene, not redaction (INV3-amendment: content is
 * always complete and unredacted).
 */
internal class RankingSnapshotStore(
    private val persistence: JsonPayloadPersistence,
    private val logDir: File,
    private val maxRunLogs: Int = MAX_RUN_LOGS,
) {

    /** Fail-closed: missing or corrupt payload reads as "no snapshot" (catalog order in UI). */
    fun load(): RankingSnapshot? {
        val raw = persistence.read() ?: return null
        return RankingSnapshot.fromJson(raw)
    }

    fun commit(snapshot: RankingSnapshot, reportText: String): RankingCommitResult {
        if (!logDir.isDirectory && !logDir.mkdirs()) {
            return RankingCommitResult.Failed("log dir unavailable: ${logDir.path}")
        }
        val logSeq = nextLogSeq()
        val logFile = writeRunLog(logSeq, reportText)
            ?: return RankingCommitResult.Failed("log write failed for seq=$logSeq")
        pruneOldestLogs(logSeq)
        if (!persistence.write(snapshot.toJson())) {
            return RankingCommitResult.Failed("snapshot payload write failed")
        }
        return RankingCommitResult.Committed(logFile, logSeq)
    }

    /**
     * Evidence-only log write (WS-R L3 real probe runs): the report lands in the
     * same bounded `ws-r-run-<seq>.log` sequence, but the ranking snapshot payload
     * is NEVER touched (V-05: the ranking display carries synthetic-run claims
     * only; INV5: a real run is measurement, not state).
     */
    fun appendRunLog(reportText: String): RankingCommitResult {
        if (!logDir.isDirectory && !logDir.mkdirs()) {
            return RankingCommitResult.Failed("log dir unavailable: ${logDir.path}")
        }
        val logSeq = nextLogSeq()
        val logFile = writeRunLog(logSeq, reportText)
            ?: return RankingCommitResult.Failed("log write failed for seq=$logSeq")
        pruneOldestLogs(logSeq)
        return RankingCommitResult.Committed(logFile, logSeq)
    }

    /** Atomic tmp->rename write of one run log; null on failure (no partial log). */
    private fun writeRunLog(logSeq: Int, reportText: String): File? {
        val logFile = File(logDir, "ws-r-run-$logSeq.log")
        val tmpFile = File(logDir, "ws-r-run-$logSeq.log.tmp")
        val written = runCatching {
            tmpFile.writeText(reportText, Charsets.UTF_8)
            if (!tmpFile.renameTo(logFile)) {
                tmpFile.delete()
                false
            } else {
                logFile.isFile
            }
        }.getOrDefault(false)
        if (!written) {
            tmpFile.delete()
            return null
        }
        return logFile
    }

    private fun nextLogSeq(): Int {
        var maxSeq = 0
        val files = logDir.listFiles() ?: return 1
        for (file in files) {
            val match = LOG_NAME.matchEntire(file.name) ?: continue
            val seq = match.groupValues[1].toIntOrNull() ?: continue
            if (seq > maxSeq) maxSeq = seq
        }
        return maxSeq + 1
    }

    private fun pruneOldestLogs(currentSeq: Int) {
        val files = logDir.listFiles() ?: return
        for (file in files) {
            val match = LOG_NAME.matchEntire(file.name) ?: continue
            val seq = match.groupValues[1].toIntOrNull() ?: continue
            if (seq <= currentSeq - maxRunLogs) file.delete()
        }
    }

    companion object {
        internal const val MAX_RUN_LOGS = 8
        private val LOG_NAME = Regex("ws-r-run-(\\d+)\\.log")
    }
}
