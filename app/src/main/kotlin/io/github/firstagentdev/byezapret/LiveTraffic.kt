package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** [troubles]: services that work badly right now. [results]: the last word about every strategy the user has been on. */
internal data class LiveReport(val troubles: List<LiveResult> = emptyList(), val results: List<LiveResult> = emptyList())

/**
 * What [ServiceHealth] has found out, for "Next" and for the shade in the app's process. Only `:engine`
 * writes. A result holds for its network, service and exact line, and for 7 days, like a vote.
 */
internal class LiveTraffic(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    fun read(): LiveReport = try {
        val json = JSONObject(file.readText())
        LiveReport(results(json.getJSONArray("troubles")), results(json.getJSONArray("results")))
    } catch (_: Exception) { // no file yet, or a damaged one: nothing is known
        LiveReport()
    }

    /** The file as it is, one line, for sharing. */
    fun raw(): String? = runCatching { file.readText() }.getOrNull()

    /** [current]: everything that can be said about the current strategy in the current network. */
    fun write(current: List<LiveResult>) {
        val known = (read().results + current).associateBy { Triple(it.network, it.service, it.line) }.values
        val json = JSONObject().put("troubles", json(current.filter { !it.works })).put("results", json(known))
        val next = File(file.path + ".tmp")
        try {
            next.writeText(json.toString())
            if (!next.renameTo(file)) throw IOException("cannot replace ${file.name}")
        } catch (_: IOException) {
            next.delete() // a full disk: the next change writes everything anew
        }
    }

    // CT-I07-16.8 (INV13.4, CZ-08): a future stamp is inert until its time comes.
    private fun results(array: JSONArray): List<LiveResult> = (0 until array.length()).map(array::getJSONObject).map { result ->
        LiveResult(
            network = result.getString("net"),
            service = result.getString("service"),
            line = result.getString("line"),
            works = result.getBoolean("works"),
            failed = result.getInt("failed"),
            tried = result.getInt("tried"),
            ms = if (result.has("ms")) result.getLong("ms") else null,
            time = result.getLong("time"),
        )
    }.filter { val now = clock(); it.time <= now && now - it.time <= NextShortlist.VOTE_TTL_MS }

    private fun json(results: Collection<LiveResult>) = JSONArray(
        results.map {
            JSONObject().put("net", it.network).put("service", it.service).put("line", it.line).put("works", it.works)
                .put("failed", it.failed).put("tried", it.tried).put("ms", it.ms).put("time", it.time)
        },
    )

    companion object {
        const val FILE = "live-traffic.json"
    }
}
