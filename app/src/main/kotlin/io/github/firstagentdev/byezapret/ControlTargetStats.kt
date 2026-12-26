package io.github.firstagentdev.byezapret

import android.content.Context
import org.json.JSONObject

/**
 * CT-I07-20.3 (INV11.26, A1-1): persistence of the adaptive control-endpoint stats.
 * Absent or unreadable stats load as empty — the safe default is the full endpoint set.
 */
internal class ControlTargetStatsStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): ControlStats = try {
        decode(prefs.getString(KEY, null))
    } catch (_: Exception) {
        ControlStats()
    }

    fun save(stats: ControlStats) {
        runCatching { prefs.edit().putString(KEY, encode(stats).toString()).apply() }
    }

    private fun encode(stats: ControlStats): JSONObject {
        val nets = JSONObject()
        for ((network, per) in stats.networks) {
            val targets = JSONObject()
            for ((id, stat) in per) {
                targets.put(id, JSONObject().put("f", stat.consecutiveFails).put("at", stat.demotedAtSeq))
            }
            nets.put(network, targets)
        }
        val seen = JSONObject()
        for ((network, seq) in stats.lastSeen) seen.put(network, seq)
        return JSONObject().put("seq", stats.seq).put("nets", nets).put("seen", seen)
    }

    private fun decode(raw: String?): ControlStats {
        if (raw.isNullOrBlank()) return ControlStats()
        val root = JSONObject(raw)
        val nets = mutableMapOf<String, Map<String, ControlTargetStat>>()
        val netsObject = root.optJSONObject("nets") ?: return ControlStats(seq = root.optLong("seq"))
        for (network in netsObject.keys()) {
            val targetsObject = netsObject.optJSONObject(network) ?: continue
            val per = mutableMapOf<String, ControlTargetStat>()
            for (id in targetsObject.keys()) {
                val statObject = targetsObject.optJSONObject(id) ?: continue
                per[id] = ControlTargetStat(
                    consecutiveFails = statObject.optInt("f"),
                    demotedAtSeq = statObject.optLong("at", -1),
                )
            }
            nets[network] = per
        }
        val seen = mutableMapOf<String, Long>()
        val seenObject = root.optJSONObject("seen")
        if (seenObject != null) {
            for (network in seenObject.keys()) seen[network] = seenObject.optLong(network)
        }
        return ControlStats(seq = root.optLong("seq"), networks = nets, lastSeen = seen)
    }

    private companion object {
        const val PREFS = "control-target-stats"
        const val KEY = "stats_v1"
    }
}
