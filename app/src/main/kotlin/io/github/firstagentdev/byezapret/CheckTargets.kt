package io.github.firstagentdev.byezapret

import org.json.JSONObject

/**
 * CT-I07-3.8 (INV11.7): what to ask for each selected service. Video servers have other names in every
 * network, so they come from the journal of this network; without a journal the run asks YouTube itself.
 */
internal object CheckTargets {
    private const val YOUTUBE = "youtube"

    /** YouTube shows no video without its API, even when the video servers answer (E498). */
    private const val YOUTUBE_API = "youtubei.googleapis.com"
    internal val VIDEO = Regex("""rr?\d+---[a-z0-9-]+\.googlevideo\.com""")
    private val SITE = Regex("""=> ([a-z0-9-]+)\s""") // the space: the whole name has arrived
    private const val VIDEO_SITE = "video"
    private const val NAMES = 3

    /** Instagram answers from instagram.com and shows pictures from cdninstagram.com: one of them says nothing about the other. */
    private const val SITES = 2

    /** Connections of a service that tell which servers it uses now. */
    private const val RECENT = 300

    /** YouTube first: the video stream is what the owner wants unblocked before anything else. */
    fun of(selection: DomainSetSelection, journal: List<String>, network: String): List<CheckService> {
        val used = hosts(journal, network)
        return selection.groups.filter { it.enabled }.sortedByDescending { it.id == YOUTUBE }.mapNotNull { group ->
            val own = used[group.id].orEmpty()
            when {
                group.id == YOUTUBE -> CheckService(group.id, listOf(own.filter(VIDEO::matches).take(NAMES), listOf(YOUTUBE_API)))
                own.isNotEmpty() -> CheckService(group.id, own.distinctBy(::site).take(SITES).map(::listOf))
                else -> group.probeTargets.firstOrNull()?.let { CheckService(group.id, listOf(listOf(it))) }
            }
        }
    }

    /** `80.0.0.1 => sn-abc (80.0.0.0/16) …`: the first servers of the site nearest to the user. */
    fun videoNames(mapping: String): List<String> =
        SITE.find(mapping)?.let { site -> (1..NAMES).map { "rr$it---${site.groupValues[1]}.googlevideo.com" } }.orEmpty()

    /** Hosts that open or fail together. A video server is one of them, the rest of googlevideo.com is not: it opens almost always. */
    fun site(host: String): String = if (VIDEO.matches(host)) VIDEO_SITE else host.split('.').takeLast(2).joinToString(".")

    /** Sites without which the service shows nothing, whatever else opens. */
    fun needed(service: String): List<String> = if (service == YOUTUBE) listOf(VIDEO_SITE, site(YOUTUBE_API)) else emptyList()

    /**
     * Names of every service in this network, the most used first. Not the ones that have answered: on LTE
     * the servers inside the operator's network are filtered harder than those of Google (E497), and the
     * easy ones would say nothing about the video.
     */
    private fun hosts(journal: List<String>, network: String): Map<String, List<String>> = journal
        .filter { "\"net\":\"$network\"" in it && "\"proto\":\"tcp\"" in it }
        .mapNotNull { line -> runCatching { JSONObject(line) }.getOrNull() }
        .groupBy({ it.optString("service") }, { it.optString("host") })
        .mapValues { (_, own) ->
            own.takeLast(RECENT).filter { host -> host.any(Char::isLetter) && ':' !in host }
                .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        }
}
