package io.github.firstagentdev.byezapret

/**
 * Real probe run action (WS-R L3-3; owner decisions 2026-12-22):
 *
 * - the neutral flag is switched on the ENGINE manually by the operator — this
 *   action never starts, reconfigures or persists engine state (INV5: plan and
 *   last-good restore only via the UI restore flow);
 * - the STRATEGY run measures the FIRST strategy-list entry by default — the one
 *   the operator applied manually ("по умолчанию стратегия из списка первая");
 * - every run tags mode/network/strategy provenance into the log (V-05) and
 *   commits ONLY the bounded run log, never the ranking snapshot
 *   ([RankingRunOutput.commitSnapshot] = false).
 */
internal object RealProbeRunAction {

    /** Paired rounds per real run (WS-R model: 3 rounds, cf. WsRankingRun). */
    const val DEFAULT_ROUNDS: Int = 3

    /**
     * Builds the one-shot controller task for a real run. [entries] is the
     * strategy pool; in [RealRunMode.STRATEGY] mode the first entry is the
     * strategy under test (provenance only — the operator runs the engine).
     */
    fun runTaskFor(
        mode: RealRunMode,
        network: ProbeNetwork,
        entries: List<StrategyPoolEntry>,
        fetcher: ProbeFetcher,
        catalog: List<ProbeTargetProfile> = ProbeCatalog.builtIn(),
        rounds: Int = DEFAULT_ROUNDS,
    ): () -> RankingRunOutput = {
        val strategy = if (mode == RealRunMode.STRATEGY) entries.firstOrNull() else null
        val config = RealRunConfig(
            mode = mode,
            network = network,
            strategyId = strategy?.id ?: RealProbeRun.NEUTRAL_FLAG_STRATEGY_ID,
            strategyLine = strategy?.sourceLine ?: "",
            rounds = rounds,
        )
        val result = RealProbeRun.run(config, catalog, fetcher)
        RankingRunOutput(
            entries = result.ranked,
            reportText = result.reportText,
            commitSnapshot = false,
        )
    }
}

/**
 * UI selection state for the real-run entry: mode is chosen by button (two run
 * buttons), the network tag toggles. Defaults: STRATEGY + WIFI (the operator's
 * common case); kept as data so the Activity only renders and forwards (§6).
 */
internal data class RealRunSelection(
    val network: ProbeNetwork = ProbeNetwork.WIFI,
) {
    fun toggledNetwork(): RealRunSelection =
        copy(network = if (network == ProbeNetwork.WIFI) ProbeNetwork.LTE else ProbeNetwork.WIFI)
}
