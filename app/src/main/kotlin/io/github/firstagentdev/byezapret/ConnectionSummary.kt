package io.github.firstagentdev.byezapret

import org.json.JSONObject

internal data class ServiceSummary(val service: String, val paths: List<PathSummary>)

/** One service through one strategy on one network. [failures]: outcome or [ConnectionSummary.STALLED] to count. */
internal data class PathSummary(
    val network: String,
    val strategy: String,
    val ok: Int,
    val failures: Map<String, Int>,
    val unrated: Int,
)

/** CT-I07-1.7 (INV10): the journal counted per service. It shows connections, not whether a video plays. */
internal object ConnectionSummary {
    const val STALLED = "stalled"
    private val UNRATED = setOf(Outcome.CANCELLED.wire, Outcome.UNKNOWN.wire)

    /** Services and paths come in the order of their first connection. Damaged lines are skipped. */
    fun of(lines: List<String>, since: Long): List<ServiceSummary> =
        lines.filter { (ConnectionJournal.timeOf(it) ?: 0) >= since }
            .mapNotNull { runCatching { connection(JSONObject(it)) }.getOrNull() }
            .groupBy { it.service }
            .map { (service, connections) ->
                ServiceSummary(service, connections.groupBy { it.network to it.strategy }.map { (path, own) -> path(path, own) })
            }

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
        val counts = connections.groupingBy { it.result }.eachCount()
        return PathSummary(
            network = path.first,
            strategy = path.second,
            ok = counts[Outcome.OK.wire] ?: 0,
            failures = counts.filterKeys { it != Outcome.OK.wire && it !in UNRATED }.toList().sortedByDescending { it.second }.toMap(),
            unrated = UNRATED.sumOf { counts[it] ?: 0 },
        )
    }
}
