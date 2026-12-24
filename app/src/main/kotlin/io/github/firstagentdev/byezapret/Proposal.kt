package io.github.firstagentdev.byezapret

/**
 * CT-I07-3.4 (INV13): what the shade says while a service works badly. It is only words: the strategy changes
 * when the user presses "Next", and "Next" asks here where to go first.
 */
internal data class Proposal(
    val trouble: LiveResult,
    /** Null: nothing known to work here. */
    val strategy: StrategyPoolEntry?,
    /** Whether a check has looked for it in this network. */
    val checked: Boolean,
) {
    companion object {
        /** Null: everything works, or what is known is about another strategy or another network. */
        fun of(activeLine: String, entries: List<StrategyPoolEntry>, facts: NextFacts): Proposal? {
            val troubles = facts.live.troubles.filter { it.network == facts.networkName && it.line == strategyHashOf(activeLine) }
            val replacements = troubles.associateWith { NextShortlist.replacement(it.service, entries, facts) }
            val trouble = troubles.firstOrNull { replacements[it] != null } ?: troubles.firstOrNull() ?: return null
            return Proposal(trouble, replacements[trouble], facts.checks.any { it.network == facts.networkName && it.service == trouble.service })
        }
    }
}
