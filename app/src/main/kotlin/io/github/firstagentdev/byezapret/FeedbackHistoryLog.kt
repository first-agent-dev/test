package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Outcome of one tap: the vote itself and its history line are reported separately. */
internal data class VoteResult(val vote: FeedbackToggleOutcome, val historySaved: Boolean)

/**
 * CT-I06-6.3 (INV13): shareable history of votes, one tab-separated line per tap:
 * time, network, domain group, strategy id, strategy line, vote. [DpiFeedbackStore]
 * keeps only the current vote; this file keeps what was pressed and when.
 * It contains group ids, never host names. Local file, exported only by the user.
 */
internal class FeedbackHistoryLog(
    private val file: File,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val maxBytes: Long = MAX_BYTES,
) {
    /** Single entry point for the app panel and the shade: save the vote, then its history line. */
    fun accept(store: DpiFeedbackStore, record: FeedbackRecord, strategyLine: String): VoteResult {
        val outcome = store.toggleTyped(record)
        return VoteResult(outcome, outcome.persisted && append(record, strategyLine, outcome.kind))
    }

    /** Whole history, or null while there is nothing to share. */
    fun text(): String? = synchronized(LOCK) {
        runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()
    }

    /** CT-I07-3.4: the shade has offered this strategy. Together with the votes it tells how often the offer was good (Q50). */
    fun proposed(time: Long, network: NetworkType, group: String, strategy: StrategyPoolEntry): Boolean =
        append(time, network, group, strategy.id, strategy.sourceLine, PROPOSED)

    private fun append(record: FeedbackRecord, strategyLine: String, kind: FeedbackToggleKind): Boolean {
        val mark = when {
            kind == FeedbackToggleKind.CLEARED -> "снята"
            record.vote == FeedbackVote.CONFIRMED -> "👍"
            else -> "👎"
        }
        return append(record.timestamp, record.networkType, record.group, record.strategyId, strategyLine, mark)
    }

    private fun append(time: Long, networkType: NetworkType, group: String, strategyId: String, strategyLine: String, mark: String): Boolean {
        val network = when (networkType) {
            NetworkType.WIFI -> "Wi-Fi"
            NetworkType.CELLULAR -> "LTE"
            NetworkType.OTHER -> "другая"
        }
        val row = listOf(
            TIME.format(Instant.ofEpochMilli(time).atZone(zone)),
            network,
            group,
            strategyId,
            strategyLine,
            mark,
        ).joinToString("\t") { cell -> cell.replace(Regex("\\s+"), " ") } + "\n"
        return synchronized(LOCK) {
            try {
                file.parentFile?.mkdirs()
                if (!file.exists()) file.writeText(HEADER)
                file.appendText(row)
                if (file.length() > maxBytes) dropOldest()
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    /** Keeps the newest whole lines that fit into half of the limit. */
    private fun dropOldest() {
        var size = 0L
        val kept = file.readLines().drop(1).takeLastWhile { line ->
            size += line.toByteArray().size + 1
            size <= maxBytes / 2
        }
        val next = File(file.path + ".tmp")
        next.writeText(HEADER + kept.joinToString("") { "$it\n" })
        if (!next.renameTo(file)) throw IOException("cannot replace ${file.name}")
    }

    companion object {
        const val MAX_BYTES = 512L * 1024
        const val SHARE_FILE_NAME = "feedback-history.txt"
        private const val PROPOSED = "предложена"
        private const val HEADER = "время\tсеть\tгруппа доменов\tстратегия\tстрока\tоценка\n"
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx")
        private val LOCK = Any()
    }
}
