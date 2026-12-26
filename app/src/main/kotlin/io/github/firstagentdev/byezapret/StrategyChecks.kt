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
    /** CT-I07-21.3 (INV11.27, A1-2): the service answered directly this run; no strategy was judged. */
    val directOk: Boolean = false,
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

/** When the last run in a network began, and whether it has found out anything at all. */
internal data class CheckStart(val time: Long, val useful: Boolean)

internal data class CheckReport(
    val status: CheckStatus?,
    val checks: List<StrategyCheck>,
    val starts: Map<String, CheckStart> = emptyMap(),
)

/** One service in one network as the app shows it. Strategies by their number in the main list, the fastest first. */
internal data class CheckedService(
    val network: String,
    val service: String,
    val time: Long,
    val works: List<Pair<Int, Long>>,
    val passed: List<Pair<Int, Long>>,
    val fails: Int,
    val unclear: Int,
    val directOk: Boolean = false,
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
                    directOk = own.any { it.directOk },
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
        if (json.optString("engine", "") == engine) CheckReport(status, checks(json.getJSONArray("checks")), json.optJSONObject("starts")?.let(::starts).orEmpty())
        else CheckReport(status, emptyList())
    } catch (_: Exception) { // no file yet, or a damaged one: the same as no checks
        CheckReport(null, emptyList())
    }

    /** The file as it is, one line, for sharing. Null: there has been no check. */
    fun raw(): String? = runCatching { file.readText() }.getOrNull()

    /** Writes are read-modify-write of the whole file: serialized, so parallel lanes cannot lose each other's results. */
    private val lock = Any()

    private var lastStatusWriteAt: Long? = null
    private var lastStatusTrying: String? = null

    /**
     * CT-I07-12.1a (INV14.1, B16/P13): a status write is a full read-modify-write of the file, and a run
     * asks for hundreds of them (every progress step, every pacing wait, every attempt). Intermediate
     * words are throttled to one per [SHOW_MIN_MS] - except a change of the strategy being tried:
     * [CheckStatus.trying] is crash-recovery data (the next run skips that strategy), so it is never
     * delayed. The final word ([force]) never waits either.
     */
    fun write(status: CheckStatus, force: Boolean = false) {
        synchronized(lock) {
            val now = clock()
            val last = lastStatusWriteAt
            if (!force && last != null && now - last < SHOW_MIN_MS && status.trying == lastStatusTrying) return@synchronized
            lastStatusWriteAt = now
            lastStatusTrying = status.trying
            read().let { write(status, it.checks, it.starts) }
        }
    }

    /** The first word of a run: the pause before the next one is counted from here (CT-I07-3.1). */
    fun begin(status: CheckStatus) = synchronized(lock) {
        read().let { write(status, it.checks, it.starts + (status.network to CheckStart(clock(), useful = false))) }
    }

    /** The new results of a service replace the old ones of this network, but "unclear" does not erase what was known. */
    fun write(status: CheckStatus, service: String, results: List<CheckResult>, directOk: Boolean = false) {
        synchronized(lock) { writeResults(status, service, results, directOk) }
    }

    private fun writeResults(status: CheckStatus, service: String, results: List<CheckResult>, directOk: Boolean) {
        val now = clock()
        val report = read()
        val (old, others) = report.checks.partition { it.network == status.network && it.service == service }
        val start = report.starts[status.network]
        write(
            status,
            others + results.map { result ->
                val line = strategyHashOf(result.strategy.sourceLine)
                // CT-I07-21.3 (INV11.27, A1-2): a direct-ok write is fresh knowledge ("reachable
                // without bypass now"), not an unclear — it replaces the service's old verdicts
                // wholesale instead of being merged underneath them.
                val kept = if (directOk) null else old.firstOrNull { it.line == line && result.verdict == Verdict.UNCLEAR }
                kept ?: StrategyCheck(status.network, service, result.strategy.id, line, result.verdict, result.ms, now, directOk)
            },
            if (start != null && (directOk || results.any { it.verdict != Verdict.UNCLEAR })) report.starts + (status.network to start.copy(useful = true)) else report.starts,
        )
    }

    private fun write(status: CheckStatus, checks: List<StrategyCheck>, starts: Map<String, CheckStart>) {
        val next = File(file.path + ".tmp")
        try {
            next.writeText(json(status, checks, starts).toString())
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
            directOk = check.optBoolean("direct"),
        )
    }.filter { clock() - it.time in 0..KEEP_MS }

    private fun starts(json: JSONObject): Map<String, CheckStart> = json.keys().asSequence().associateWith { network ->
        json.getJSONObject(network).let { CheckStart(it.getLong("time"), it.getBoolean("useful")) }
    }

    /** Null for a state this version does not know: a newer app may have written it, and the results are still good. */
    private fun status(json: JSONObject): CheckStatus? {
        val state = CheckState.entries.firstOrNull { it.wire == json.getString("state") } ?: return null
        return CheckStatus(
            network = json.getString("net"),
            state = state,
            updated = json.getLong("updated"),
            progress = json.optJSONObject("progress")?.let {
                CheckProgress(
                    it.getString("service"), it.getInt("done"), it.getInt("total"), it.getBoolean("confirming"),
                    name = it.optString("name", "").ifEmpty { null },
                    outcome = it.optString("outcome", "").ifEmpty { null },
                    answered = it.optInt("answered", 0),
                    noTcp = it.optInt("noTcp", 0),
                )
            },
            trying = json.optString("trying", "").ifEmpty { null },
            skipped = json.optJSONArray("skipped")?.let { ids -> (0 until ids.length()).map(ids::getString) }.orEmpty(),
        )
    }

    private fun json(status: CheckStatus, checks: List<StrategyCheck>, starts: Map<String, CheckStart>) = JSONObject()
        .put("engine", engine)
        .put(
            "starts",
            JSONObject().also { json -> starts.forEach { (network, start) -> json.put(network, JSONObject().put("time", start.time).put("useful", start.useful)) } },
        )
        .put(
            "status",
            JSONObject().put("net", status.network).put("state", status.state.wire).put("updated", status.updated)
                .put("trying", status.trying)
                .put("skipped", JSONArray(status.skipped))
                .put(
                    "progress",
                    status.progress?.let {
                        JSONObject().put("service", it.service).put("done", it.done).put("total", it.total).put("confirming", it.confirming)
                            .put("name", it.name).put("outcome", it.outcome).put("answered", it.answered).put("noTcp", it.noTcp)
                    },
                ),
        )
        .put(
            "checks",
            JSONArray(
                checks.map {
                    JSONObject().put("net", it.network).put("service", it.service).put("id", it.strategyId).put("line", it.line)
                        .put("verdict", it.verdict.wire).put("ms", it.ms).put("time", it.time).put("direct", it.directOk)
                },
            ),
        )

    companion object {
        const val FILE = "strategy-checks.json"
        private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
        private const val SHOW_MIN_MS = 500L
    }
}
