package io.github.firstagentdev.byezapret

/** How the user's own connections to a service do through one strategy in one network. */
internal data class LiveResult(
    val network: String,
    val service: String,
    /** Hash of the exact strategy line. */
    val line: String,
    val works: Boolean,
    /** At the site that decided it: how many connections got no answer, and of how many. */
    val failed: Int,
    val tried: Int,
    /** Median time to the first answer at the slowest site. */
    val ms: Long?,
    val time: Long,
)

/**
 * CT-I07-3.6 (INV10.6): does a selected service work right now? Counts decided attempts of the current
 * strategy for the last ten minutes: a success from the first byte on, not when the connection closes, or a
 * video that plays for two minutes would be invisible all that time. Every site of a service is judged by
 * itself: icons open through strategies that show no video. The numbers come from seven logs (ADR-0001 §17.3).
 * [onChange]: another answer than before, another network or another strategy. Any thread.
 */
internal class ServiceHealth(private val clock: () -> Long = System::currentTimeMillis, private val onChange: () -> Unit) {
    private class Event(val time: Long, val network: String, val service: String, val site: String, val ok: Boolean, val ms: Long)

    private val events = ArrayDeque<Event>()
    private var strategyId = ""
    private var line = ""
    private var told: Pair<String, Map<String, Boolean>>? = null

    /** The last time anything outside the selected services has answered: there is internet. */
    private var othersOkAt = Long.MIN_VALUE

    /** From now on [line] is the current strategy. It must not inherit the failures of the last one. */
    @Synchronized
    fun restart(strategyId: String, line: String) {
        this.strategyId = strategyId
        this.line = line
        events.clear()
        told = null
        onChange()
    }

    /** [service] is null for everything that is not selected. */
    @Synchronized
    fun decided(service: String?, host: String, strategyId: String, network: String, outcome: Outcome, ms: Long) {
        val now = clock()
        when {
            service == null -> if (outcome == Outcome.OK) othersOkAt = now else return
            strategyId != this.strategyId || outcome != Outcome.OK && !outcome.blamesStrategy -> return
            else -> add(Event(now, network, service, CheckTargets.site(host), outcome == Outcome.OK, ms))
        }
        tell(network)
    }

    /** The connection has ended. If the answer broke off in the middle, its success is taken back. */
    @Synchronized
    fun ended(record: ConnectionRecord) {
        if (record.stall != Stall.RECORD && record.stall != Stall.ANSWER || record.attempts.last().strategy != strategyId) return
        val site = CheckTargets.site(record.host)
        val counted = events.indexOfLast { it.ok && it.network == record.network && it.service == record.service && it.site == site }
        if (counted >= 0) events.removeAt(counted)
        add(Event(clock(), record.network, record.service, site, ok = false, ms = 0))
        tell(record.network)
    }

    /** Only the services we can say something about. */
    @Synchronized
    fun read(network: String): List<LiveResult> {
        val now = clock()
        while (events.isNotEmpty() && events.first().time < now - WINDOW_MS) events.removeFirst()
        val here = events.filter { it.network == network }
        return here.groupBy { it.service }.mapNotNull { (service, own) ->
            val sites = own.groupBy { it.site }
            val bad = sites.values.filter { isBad(it, here) }.maxByOrNull { tries -> tries.count { !it.ok } }
            when {
                bad != null -> LiveResult(network, service, line, false, bad.count { !it.ok }, bad.size, null, now)
                isGood(service, sites) ->
                    LiveResult(network, service, line, true, own.count { !it.ok }, own.size, sites.values.maxOf(::medianMs), now)
                else -> null
            }
        }
    }

    /** Something else must have answered since the first failure. Otherwise the network is to blame, not the strategy. */
    private fun isBad(site: List<Event>, all: List<Event>): Boolean {
        val failed = site.count { !it.ok }
        if (failed < BAD_FAILURES || failed * 100 < site.size * BAD_PERCENT) return false
        val since = site.first { !it.ok }.time
        return othersOkAt >= since || all.any { it.ok && it.time >= since && (it.service != site[0].service || it.site != site[0].site) }
    }

    private fun isGood(service: String, sites: Map<String, List<Event>>): Boolean =
        sites.values.sumOf { it.size } >= GOOD_ATTEMPTS &&
            sites.values.all { tries -> tries.count { it.ok } * 100 >= tries.size * GOOD_PERCENT } &&
            sites.keys.containsAll(CheckTargets.needed(service))

    private fun medianMs(tries: List<Event>): Long = tries.filter { it.ok }.map { it.ms }.sorted().let { it[it.size / 2] }

    private fun add(event: Event) {
        if (events.size == MAX_EVENTS) events.removeFirst()
        events += event
    }

    private fun tell(network: String) {
        val answer = network to read(network).associate { it.service to it.works }
        if (answer == told) return
        told = answer
        onChange()
    }

    private companion object {
        const val WINDOW_MS = 10L * 60 * 1000
        const val BAD_FAILURES = 3
        const val BAD_PERCENT = 60
        const val GOOD_ATTEMPTS = 5
        const val GOOD_PERCENT = 80

        /** An hour of watching makes about a thousand connections. */
        const val MAX_EVENTS = 1_000
    }
}
