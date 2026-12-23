package io.github.firstagentdev.byezapret

import org.json.JSONObject

internal data class ServiceSummary(val service: String, val paths: List<PathSummary>)

/**
 * One service through one strategy on one network ([net]). [failures] count against the strategy:
 * outcome or [ConnectionSummary.STALLED] to count. [network] failures (DNS, TCP) do not.
 */
internal data class PathSummary(
    val net: String,
    val strategy: String,
    val ok: Int,
    val failures: Map<String, Int>,
    val network: Map<String, Int>,
    val unrated: Int,
) {
    val rated: Int get() = ok + failures.values.sum()
}

/** CT-I07-1.7 (INV10): the journal counted per service. It shows connections, not whether a video plays. */
internal object ConnectionSummary {
    const val STALLED = "stalled"
    private val UNRATED = setOf(Outcome.CANCELLED.wire, Outcome.UNKNOWN.wire)
    private val STRATEGY = Outcome.entries.filter { it.blamesStrategy }.map { it.wire } + STALLED

    /** Services and paths come in the order of their first connection. Damaged lines are skipped. */
    fun of(lines: List<String>, since: Long): List<ServiceSummary> =
        since(lines, since) { connection(it) }
            .groupBy { it.service }
            .map { (service, connections) ->
                ServiceSummary(service, connections.groupBy { it.network to it.strategy }.map { (path, own) -> path(path, own) })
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

    private fun path(path: Pair<String, String>, connections: List<Connection>): PathSummary {
        val counts = connections.groupingBy { it.result }.eachCount().toList().sortedByDescending { it.second }.toMap()
        return PathSummary(
            net = path.first,
            strategy = path.second,
            ok = counts[Outcome.OK.wire] ?: 0,
            failures = counts.filterKeys { it in STRATEGY },
            network = counts.filterKeys { it != Outcome.OK.wire && it !in STRATEGY && it !in UNRATED },
            unrated = UNRATED.sumOf { counts[it] ?: 0 },
        )
    }
}
