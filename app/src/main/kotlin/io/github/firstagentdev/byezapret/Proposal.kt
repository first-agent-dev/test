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
            // CT-I07-16.5 (INV13.13, CZ-06): the active line is excluded from its own replacements.
            val replacements = troubles.associateWith {
                NextShortlist.replacement(it.service, entries, facts, excludeHash = strategyHashOf(activeLine))
            }
            val trouble = troubles.firstOrNull { replacements[it] != null } ?: troubles.firstOrNull() ?: return null
            val proposed = replacements[trouble]
            // CT-I07-16.7 (INV13.13, H-08): checked speaks about the proposed line itself; with no
            // proposal it keeps meaning "a check for this service already looked".
            val checked = proposed?.let { line ->
                facts.checks.any { it.network == facts.networkName && it.service == trouble.service && it.line == strategyHashOf(line.sourceLine) }
            } ?: facts.checks.any { it.network == facts.networkName && it.service == trouble.service }
            return Proposal(trouble, proposed, checked)
        }

        /**
         * The same decision, with the reason in words. The owner's log of 2026-12-24 proved the trouble
         * was written down (42 of 42 no answer) while the shade said nothing; the reason has to be in
         * the file he shares, otherwise a silent shade can only be guessed at.
         */
        fun trace(activeLine: String?, entries: List<StrategyPoolEntry>, facts: NextFacts): ProposalTrace {
            val here = facts.live.troubles.filter { it.network == facts.networkName }
            val proposal = activeLine?.let { of(it, entries, facts) }
            return ProposalTrace(
                network = facts.networkName,
                activeLine = activeLine?.let(::strategyHashOf),
                troubles = facts.live.troubles.size,
                troublesHere = here.size,
                services = here.map { it.service },
                troubleLines = here.map { it.line },
                service = proposal?.trouble?.service,
                proposed = proposal?.strategy?.id,
                checked = proposal?.checked == true,
                shown = proposal != null,
            )
        }
    }
}

/** What the shade was told, and why — one line in the file the owner shares. */
internal data class ProposalTrace(
    val network: String,
    /** Hash of the line the app believes is running; null: the app does not know. */
    val activeLine: String?,
    val troubles: Int,
    val troublesHere: Int,
    val services: List<String>,
    val troubleLines: List<String>,
    val service: String?,
    val proposed: String?,
    val checked: Boolean,
    val shown: Boolean,
) {
    val why: String
        get() = when {
            shown && proposed != null -> "предложена $proposed для $service"
            shown -> "беда на $service есть, замены проверка не нашла"
            activeLine == null -> "приложение не знает, какая стратегия включена"
            troubles == 0 -> "нет беды: движок о ней не написал"
            troublesHere == 0 -> "беда записана для другой сети, а не для $network"
            else -> "беда записана для другой стратегии: включённая и та, о которой беда, не совпадают"
        }
}
