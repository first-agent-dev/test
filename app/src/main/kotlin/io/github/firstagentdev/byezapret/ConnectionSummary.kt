package io.github.firstagentdev.byezapret

import org.json.JSONObject

internal data class ServiceSummary(val service: String, val paths: List<PathSummary>)

/**
 * One service through one strategy on one network ([net]). [failures] count against the strategy:
 * outcome or [ConnectionSummary.STALLED] to count. [network] failures (DNS, TCP) do not.
 *
 * [strategy] is the identity the journal holds (INV12.2). [strategyNumber] is how the main list
 * numbers it — the one number the list, the shade and this page all show (INV12.7); null when the
 * strategy is no longer in the list, and then the caller shows [strategy] itself rather than a number
 * nobody can find.
 */
internal data class PathSummary(
    val net: String,
    val strategy: String,
    val ok: Int,
    val failures: Map<String, Int>,
    val network: Map<String, Int>,
    val unrated: Int,
    val strategyNumber: Int? = null,
) {
    val rated: Int get() = ok + failures.values.sum()

    /** What to put in front of the numbers: the number of the main list, or the id when there is none. */
    val label: String get() = strategyNumber?.let { "#$it" } ?: strategy
}

/** CT-I07-1.7 (INV10): the journal counted per service. It shows connections, not whether a video plays. */
internal object ConnectionSummary {
    const val STALLED = "stalled"
    private val UNRATED = setOf(Outcome.CANCELLED.wire, Outcome.UNKNOWN.wire)
    private val STRATEGY = Outcome.entries.filter { it.blamesStrategy }.map { it.wire } + STALLED

    /**
     * Services and paths come in the order of their first connection. Damaged lines are skipped.
     * [numberOf] turns the id the journal holds into the number the main list shows (INV12.7).
     */
    fun of(lines: List<String>, since: Long, numberOf: (String) -> Int? = { null }): List<ServiceSummary> =
        since(lines, since) { connection(it) }
            .groupBy { it.service }
            .map { (service, connections) ->
                ServiceSummary(service, connections.groupBy { it.network to it.strategy }.map { (path, own) -> path(path, own, numberOf) })
            }

    /** Records that never reached the disk. */
    fun lost(lines: List<String>, since: Long): Long =
        since(lines, since) { it.optLong("lost") }.sum()

    private fun <T : Any> since(lines: List<String>, since: Long, read: (JSONObject) -> T): List<T> =
        lines.filter { (ConnectionJournal.timeOf(it) ?: 0) >= since }.mapNotNull { runCatching { read(JSONObject(it)) }.getOrNull() }

    private class Connection(val service: String, val network: String, val strategy: String, val result: String)

    private fun connection(line: JSONObject): Connection {
        val attempts = line.getJSONArray("attempts")
        val last = attempts.getJSONObject(attempts.length() - 1)
        val stalled = line.optString("stall") in setOf(Stall.RECORD.wire, Stall.ANSWER.wire)
        return Connection(
            service = line.getString("service"),
            network = line.getString("net"),
            strategy = last.getString("strategy"),
            result = if (stalled) STALLED else last.getString("outcome"),
        )
    }

    private fun path(path: Pair<String, String>, connections: List<Connection>, numberOf: (String) -> Int?): PathSummary {
        val counts = connections.groupingBy { it.result }.eachCount().toList().sortedByDescending { it.second }.toMap()
        return PathSummary(
            net = path.first,
            strategy = path.second,
            ok = counts[Outcome.OK.wire] ?: 0,
            failures = counts.filterKeys { it in STRATEGY },
            network = counts.filterKeys { it != Outcome.OK.wire && it !in STRATEGY && it !in UNRATED },
            unrated = UNRATED.sumOf { counts[it] ?: 0 },
            strategyNumber = numberOf(path.second),
        )
    }
}
