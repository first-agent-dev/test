package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** A finished check of one strategy and one service in one network. [line]: hash of the exact strategy line. */
internal data class StrategyCheck(
    val network: String,
    val service: String,
    val strategyId: String,
    val line: String,
    val verdict: Verdict,
    val ms: Long?,
    val time: Long,
)

/** The run that is going on or was the last one. [updated] tells a run that goes on from one that died. */
internal data class CheckStatus(
    val network: String,
    val state: CheckState,
    val updated: Long,
    val progress: CheckProgress?,
    /** What was being tried: if the process dies here, the next run leaves this line out. */
    val trying: String?,
    /** What this run leaves out because earlier runs died there. */
    val skipped: List<String> = emptyList(),
) {
    /** A run writes down every step, and once a second while it waits. */
    fun isGoing(now: Long): Boolean = state == CheckState.RUNNING && now - updated in 0..SILENCE_MS

    private companion object {
        /** One attempt takes up to 17 s, the control sites with a slow DNS longer. */
        const val SILENCE_MS = 60_000L
    }
}

internal data class CheckReport(val status: CheckStatus?, val checks: List<StrategyCheck>)

/** One service in one network as the app shows it. Strategies by their number in the main list, the fastest first. */
internal data class CheckedService(
    val network: String,
    val service: String,
    val time: Long,
    val works: List<Pair<Int, Long>>,
    val passed: List<Pair<Int, Long>>,
    val fails: Int,
    val unclear: Int,
) {
    companion object {
        /** [entries]: the main list. A strategy that is no longer there is not shown. */
        fun of(checks: List<StrategyCheck>, entries: List<StrategyPoolEntry>): List<CheckedService> {
            val numbers = entries.withIndex().associate { (at, entry) -> strategyHashOf(entry.sourceLine) to at + 1 }
            return checks.filter { it.line in numbers }.groupBy { it.network to it.service }.map { (key, own) ->
                fun numbered(verdict: Verdict) = own.filter { it.verdict == verdict }
                    .map { numbers.getValue(it.line) to (it.ms ?: 0) }.sortedWith(compareBy({ it.second }, { it.first }))
                CheckedService(
                    network = key.first, service = key.second, time = own.maxOf { it.time },
                    works = numbered(Verdict.WORKS), passed = numbered(Verdict.PASSED),
                    fails = own.count { it.verdict == Verdict.FAILS }, unclear = own.count { it.verdict == Verdict.UNCLEAR },
                )
            }.sortedByDescending { it.time }
        }
    }
}

/**
 * CT-I07-3.9 (INV11.8): results of the checks. Only `:lab` writes, the app reads at any moment. A result
 * holds for its network, service, exact line and engine, and for 7 days: what is older or strange is not there.
 */
internal class StrategyChecks(
    private val file: File,
    private val engine: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun read(): CheckReport = try {
        val json = JSONObject(file.readText())
        val status = json.optJSONObject("status")?.let(::status)
        CheckReport(status, if (json.optString("engine", "") == engine) checks(json.getJSONArray("checks")) else emptyList())
    } catch (_: Exception) { // no file yet, or a damaged one: the same as no checks
        CheckReport(null, emptyList())
    }

    /** The file as it is, one line, for sharing. Null: there has been no check. */
    fun raw(): String? = runCatching { file.readText() }.getOrNull()

    fun write(status: CheckStatus) = write(status, read().checks)

    /** The new results of a service replace the old ones of this network, but "unclear" does not erase what was known. */
    fun write(status: CheckStatus, service: String, results: List<CheckResult>) {
        val now = clock()
        val (old, others) = read().checks.partition { it.network == status.network && it.service == service }
        write(
            status,
            others + results.map { result ->
                val line = strategyHashOf(result.strategy.sourceLine)
                old.firstOrNull { it.line == line && result.verdict == Verdict.UNCLEAR }
                    ?: StrategyCheck(status.network, service, result.strategy.id, line, result.verdict, result.ms, now)
            },
        )
    }

    private fun write(status: CheckStatus, checks: List<StrategyCheck>) {
        val next = File(file.path + ".tmp")
        try {
            next.writeText(json(status, checks).toString())
            if (!next.renameTo(file)) throw IOException("cannot replace ${file.name}")
        } catch (_: IOException) {
            next.delete() // the previous results stay
        }
    }

    private fun checks(array: JSONArray): List<StrategyCheck> = (0 until array.length()).map(array::getJSONObject).map { check ->
        StrategyCheck(
            network = check.getString("net"),
            service = check.getString("service"),
            strategyId = check.getString("id"),
            line = check.getString("line"),
            verdict = Verdict.entries.first { it.wire == check.getString("verdict") },
            ms = check.optLong("ms", -1).takeIf { it >= 0 },
            time = check.getLong("time"),
        )
    }.filter { clock() - it.time in 0..KEEP_MS }

    private fun status(json: JSONObject) = CheckStatus(
        network = json.getString("net"),
        state = CheckState.entries.first { it.wire == json.getString("state") },
        updated = json.getLong("updated"),
        progress = json.optJSONObject("progress")?.let {
            CheckProgress(it.getString("service"), it.getInt("done"), it.getInt("total"), it.getBoolean("confirming"))
        },
        trying = json.optString("trying", "").ifEmpty { null },
        skipped = json.optJSONArray("skipped")?.let { ids -> (0 until ids.length()).map(ids::getString) }.orEmpty(),
    )

    private fun json(status: CheckStatus, checks: List<StrategyCheck>) = JSONObject()
        .put("engine", engine)
        .put(
            "status",
            JSONObject().put("net", status.network).put("state", status.state.wire).put("updated", status.updated)
                .put("trying", status.trying)
                .put("skipped", JSONArray(status.skipped))
                .put(
                    "progress",
                    status.progress?.let {
                        JSONObject().put("service", it.service).put("done", it.done).put("total", it.total).put("confirming", it.confirming)
                    },
                ),
        )
        .put(
            "checks",
            JSONArray(
                checks.map {
                    JSONObject().put("net", it.network).put("service", it.service).put("id", it.strategyId).put("line", it.line)
                        .put("verdict", it.verdict.wire).put("ms", it.ms).put("time", it.time)
                },
            ),
        )

    companion object {
        const val FILE = "strategy-checks.json"
        private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
    }
}
