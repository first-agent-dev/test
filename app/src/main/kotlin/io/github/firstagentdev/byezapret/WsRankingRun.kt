package io.github.firstagentdev.byezapret

/**
 * WS-R synthetic run composition (TEST-WSR-L2-06; L2 steps 5-6): one run probes the
 * rankable catalog through per-candidate [WsFixtureServer] instances (raw-socket twin,
 * loopback) and produces exactly the controller payload — ranked display rows plus the
 * full unredacted log text (contract 8: every attempt, no redaction).
 *
 * Android-free (pure Kotlin + java.net) so the on-device contour is JVM-tested end to
 * end. Profile assignment is a deterministic cycle over probeable entries: fixture demo
 * data, never a claim about real network properties of these strategies (V-05 honesty:
 * the badges say «проходит в синтетическом прогоне», never «улучшит …»).
 */
internal object WsRankingRun {

    private val DEMO_PROFILE_CYCLE = listOf(
        GroundTruthProfile.WORKS,
        GroundTruthProfile.NOISY_HALF,
        GroundTruthProfile.BROKEN,
        GroundTruthProfile.TRUNCATED_BODY,
        GroundTruthProfile.NEUTRAL_LIKE,
    )

    /**
     * Probes only rankable entries (customs with [STRATEGY_ID_CUSTOM] are display-only,
     * contract 2) and returns the terminal payload. Network/IO failures land in the log
     * with status=-1 — never a fake pass (INV5).
     */
    fun run(
        entries: List<StrategyPoolEntry>,
        roundsPerStrategy: Int = 3,
    ): RankingRunOutput {
        val probeable = entries.filter { it.id != STRATEGY_ID_CUSTOM }
        val profiles = LinkedHashMap<String, GroundTruthProfile>()
        for ((index, entry) in probeable.withIndex()) {
            profiles[entry.id] = DEMO_PROFILE_CYCLE[index % DEMO_PROFILE_CYCLE.size]
        }
        return WsFixtureServer(NeutralMode.BLOCKED, profiles).use { server ->
            val runs = RankingTrialRunner(server.baseUrl, roundsPerStrategy).run(probeable)
            val ranked = RankingScorer.rank(runs)
            val headers = listOf(
                "fixture=WsFixtureServer neutralMode=BLOCKED",
                "roundsPerStrategy=$roundsPerStrategy",
            ) + profiles.entries.map { "profile ${it.key}=${it.value}" }
            RankingRunOutput(ranked, RankingReport.render(headers, runs, ranked))
        }
    }
}
