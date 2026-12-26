package io.github.firstagentdev.byezapret

/**
 * CT-I07-20.1/20.3 (INV11.22/11.26, A1-1): the control-point endpoints and their adaptive set.
 *
 * A control answer counts only when it is EXACT: for a generate_204 endpoint an empty body
 * (204, or 200 a proxy made of it) — a captive portal answers 200 with HTML and must never
 * pass as "the network is alive"; for the text endpoints the exact marker text, trimmed.
 * Which endpoints are asked is adaptive per network (INV11.26): the first probes ask all of
 * them; an endpoint that fails exactly while another succeeds is demoted after [DEMOTE_AFTER]
 * counted failures and re-probed every [REPROBE_AFTER] probes. A dead network counts nothing
 * against anybody, and the active set is never empty.
 */
internal data class ControlTargetStat(
    val consecutiveFails: Int = 0,
    val demotedAtSeq: Long = -1,
)

internal data class ControlStats(
    val seq: Long = 0,
    val networks: Map<String, Map<String, ControlTargetStat>> = emptyMap(),
    val lastSeen: Map<String, Long> = emptyMap(),
)

internal object ControlEndpoints {

    internal data class Target(
        val id: String,
        val url: String,
        val emptyBody: Boolean,
        /** Exact body text after trimming, when [emptyBody] is false and [contains] is null. */
        val text: String?,
        /** Required substring, when [text] is null. */
        val contains: String?,
    )

    val ALL: List<Target> = listOf(
        Target("gstatic", "https://connectivitycheck.gstatic.com/generate_204", emptyBody = true, text = null, contains = null),
        Target("msft", "https://www.msftconnecttest.com/connecttest.txt", emptyBody = false, text = "Microsoft Connect Test", contains = null),
        Target("firefox", "https://detectportal.firefox.com/success.txt", emptyBody = false, text = "success", contains = null),
        Target("apple", "https://captive.apple.com/hotspot-detect.html", emptyBody = false, text = null, contains = "<TITLE>Success</TITLE>"),
    )

    const val DEMOTE_AFTER = 2
    const val REPROBE_AFTER = 5L
    const val MAX_NETWORKS = 8

    /** CT-I07-20.1: an exact answer — status and body both as this endpoint promises. */
    fun exact(target: Target, code: Int, body: ByteArray): Boolean {
        if (target.emptyBody) return (code == 204 || code == 200) && body.isEmpty()
        if (code != 200) return false
        val textBody = body.decodeToString()
        return when {
            target.text != null -> textBody.trim() == target.text
            target.contains != null -> textBody.contains(target.contains)
            else -> false
        }
    }

    /** CT-I07-20.3: endpoints asked for [networkId] at probe step [seq]; never empty. */
    fun active(stats: ControlStats, networkId: String, seq: Long): List<Target> {
        val per = stats.networks[networkId].orEmpty()
        val live = ALL.filter { target ->
            val stat = per[target.id]
            stat == null || stat.demotedAtSeq < 0 || seq - stat.demotedAtSeq >= REPROBE_AFTER
        }
        return live.ifEmpty { ALL }
    }

    /**
     * CT-I07-20.3: fold one probe's exact answers into the stats. A failure counts only while
     * the network is proven alive by another exact answer in the same probe — a dead network
     * must not demote every endpoint (INV11.26).
     */
    fun record(
        stats: ControlStats,
        networkId: String,
        seq: Long,
        results: Map<String, Boolean>,
    ): ControlStats {
        val alive = results.values.any { it }
        val networks = stats.networks.toMutableMap()
        val per = (networks[networkId] ?: emptyMap()).toMutableMap()
        for ((id, ok) in results) {
            val stat = per[id] ?: ControlTargetStat()
            per[id] = when {
                ok -> ControlTargetStat()
                !alive -> stat
                else -> {
                    val fails = stat.consecutiveFails + 1
                    ControlTargetStat(fails, if (fails >= DEMOTE_AFTER) seq else stat.demotedAtSeq)
                }
            }
        }
        networks[networkId] = per
        var lastSeen = stats.lastSeen + (networkId to seq)
        if (lastSeen.size > MAX_NETWORKS) {
            val drop = lastSeen.entries.sortedBy { it.value }.take(lastSeen.size - MAX_NETWORKS).map { it.key }
            drop.forEach { network ->
                lastSeen = lastSeen - network
                networks.remove(network)
            }
        }
        return ControlStats(seq = seq, networks = networks, lastSeen = lastSeen)
    }
}
