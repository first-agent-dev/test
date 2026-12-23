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
     * The neutral strategy line for calibration runs (owner operational contract
     * 2026-12-22): the importer REJECTS blank lines («Строка стратегии пуста») and
     * requires >=1 operation per group, so "no bypass" is expressed as
     * `--udp-fake 0` — the one admitted operation that does nothing (zero UDP
     * fakes; HTTPS probes are unaffected). The engine then runs the listener
     * profile only (EngineDefaults.neutralArguments: 127.0.0.1:1080).
     */
    const val NEUTRAL_STRATEGY_LINE: String = "--udp-fake 0"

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
        engineProbe: () -> EngineListenerProbe.Result = { EngineListenerProbe.Result(true, "synthetic: probe not run") },
        attemptDeadlineMs: Long = DeadlineProbeFetcher.ATTEMPT_DEADLINE_MS,
        engineState: () -> EngineStateFacts = { EngineStateFacts(null, "") },
        transportProbe: () -> String = { "UNKNOWN" },
    ): () -> RankingRunOutput = {
        val strategy = if (mode == RealRunMode.STRATEGY) entries.firstOrNull() else null
        val engine = engineState()
        val config = RealRunConfig(
            mode = mode,
            network = network,
            strategyId = strategy?.id ?: RealProbeRun.NEUTRAL_FLAG_STRATEGY_ID,
            strategyLine = strategy?.sourceLine ?: NEUTRAL_STRATEGY_LINE,
            rounds = rounds,
            engineStrategyLine = engine.line,
            engineStrategyArgv = engine.argv,
            transport = transportProbe(),
        )
        val deadlineFetcher = DeadlineProbeFetcher(fetcher, attemptDeadlineMs)
        val result = RealProbeRun.run(config, catalog, deadlineFetcher, engineProbe = engineProbe)
        RankingRunOutput(
            entries = result.ranked,
            reportText = result.reportText,
            commitSnapshot = false,
            abortedReason = result.abortedReason,
            abortedDetail = result.abortedDetail,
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

/**
 * What the engine REALLY runs at run start (WS-R-ADV-2, owner correction
 * 2026-12-22: the log must state the loaded strategy, not a disclaimer).
 * Read display-only from the orchestrator's active-strategy triple (INV5).
 */
internal data class EngineStateFacts(
    /** Source line currently applied; null = no line (neutral/default argv). */
    val line: String?,
    /** The argv the engine process actually runs. */
    val argv: String,
)
