package io.github.firstagentdev.byezapret

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun Context.tgJournalDirectory() = File(noBackupFilesDir, TgJournal.DIRECTORY)

/**
 * CT-I07-15.1 (INV15.1): the TG contour's own on-disk journal - one JSON line per finished relay
 * session. The line carries shape only (enum names and numbers): the raw error text, domains and
 * secrets never reach it (INV3), so it is safe to share as-is. Sessions are rare next to relay
 * connections, so the append is synchronous under a lock; a write failure is swallowed - the
 * journal must never break the relay. The file is pruned to its newest tail once over the cap.
 */
class TgJournal(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = MAX_FILE_BYTES,
) {
    private val lock = Any()

    fun record(summary: TgSessionSummary) {
        val line = lineOf(summary, clock())
        synchronized(lock) {
            runCatching {
                directory.mkdirs()
                File(directory, FILE).appendText(line + "\n")
                pruneLocked()
            }
        }
    }

    private fun pruneLocked() {
        val file = File(directory, FILE)
        if (!file.isFile || file.length() <= maxBytes) return
        val kept = ArrayList<String>()
        var keptBytes = 0L
        for (line in file.readLines().asReversed()) {
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (keptBytes + bytes > maxBytes / 2 && kept.isNotEmpty()) break
            kept += line
            keptBytes += bytes
        }
        val next = File(file.path + ".tmp")
        runCatching {
            next.writeText(kept.asReversed().joinToString("\n", postfix = "\n"))
            if (!next.renameTo(file)) next.delete()
        }
    }

    companion object {
        const val DIRECTORY = "tg-journal"
        const val SHARE_FILE_NAME = "tg-journal.txt"

        /** A day of TG sessions is nowhere near this; the cap is a safety bound, not a budget. */
        const val MAX_FILE_BYTES = 4L * 1024 * 1024
        private const val FILE = "tg.jsonl"

        /** All lines, oldest first. Empty when nothing was ever recorded. */
        fun read(directory: File): List<String> =
            runCatching { File(directory, FILE).readLines() }.getOrDefault(emptyList())

        fun clear(directory: File): Boolean {
            val file = File(directory, FILE)
            return !file.exists() || file.delete()
        }

        internal fun lineOf(summary: TgSessionSummary, atMs: Long): String {
            val json = JSONObject().put("t", atMs)
            summary.dcIdx?.let { json.put("dc", it) }
            summary.transportKind?.let { json.put("transport", it.name) }
            json.put("up", summary.bytesClientToUpstream)
                .put("down", summary.bytesUpstreamToClient)
                .put("closed", summary.closedBy.name)
                .put("setup", summary.setupMs)
            val attempts = JSONArray()
            summary.attempts.forEach { attempt ->
                val one = JSONObject()
                    .put("kind", attempt.kind.name)
                    .put("ok", attempt.succeeded)
                    .put("ms", attempt.elapsedMs)
                    .put("stage", attempt.stage.name)
                attempt.route?.let { one.put("route", it.name) }
                attempts.put(one)
            }
            json.put("attempts", attempts)
            return json.toString()
        }
    }
}

/**
 * CT-I07-15.2 (INV15.2): what the diagnostics screen can say about the TG contour over a window -
 * sessions, failed ones, volumes, and attempts that died at each stage. Damaged lines are skipped.
 */
internal data class TgJournalSummary(
    val sessions: Int,
    val failedSessions: Int,
    val up: Long,
    val down: Long,
    val attemptsByStage: Map<TgAttemptStage, Int>,
) {
    val isEmpty: Boolean get() = sessions == 0

    companion object {
        fun of(lines: List<String>, sinceMs: Long): TgJournalSummary {
            var sessions = 0
            var failed = 0
            var up = 0L
            var down = 0L
            val byStage = HashMap<TgAttemptStage, Int>()
            for (line in lines) {
                val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (json.optLong("t", 0L) < sinceMs) continue
                sessions++
                if (json.optString("closed") == TgSessionCloseCause.UPSTREAM_ERROR.name) failed++
                up += json.optLong("up", 0L)
                down += json.optLong("down", 0L)
                val attempts = json.optJSONArray("attempts") ?: continue
                for (at in 0 until attempts.length()) {
                    val attempt = attempts.optJSONObject(at) ?: continue
                    if (attempt.optBoolean("ok", true)) continue
                    val stage = TgAttemptStage.entries.firstOrNull { it.name == attempt.optString("stage") } ?: continue
                    byStage[stage] = (byStage[stage] ?: 0) + 1
                }
            }
            return TgJournalSummary(sessions, failed, up, down, byStage)
        }
    }
}

/**
 * CT-I07-15.3 (INV15.3): which journal files a share sends for the picked contour - only the
 * non-empty ones, each under its own name. The caller toasts for the pick when the plan is empty.
 */
internal object JournalSharePlan {
    enum class Pick { DPI, TG, BOTH }

    fun plan(dpiText: String, tgText: String, pick: Pick): List<Pair<String, String>> {
        val dpi = ConnectionJournal.SHARE_FILE_NAME to dpiText
        val tg = TgJournal.SHARE_FILE_NAME to tgText
        val wanted = when (pick) {
            Pick.DPI -> listOf(dpi)
            Pick.TG -> listOf(tg)
            Pick.BOTH -> listOf(dpi, tg)
        }
        return wanted.filter { it.second.isNotBlank() }
    }
}
