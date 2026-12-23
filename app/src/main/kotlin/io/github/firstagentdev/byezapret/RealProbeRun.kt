package io.github.firstagentdev.byezapret

/**
 * Real probe run core (WS-R L3; owner hybrid decision 2026-12-22: foundation,
 * seams and full-run code up front; two owner-executed device runs follow —
 * NEUTRAL_FLAG then STRATEGY — each on Wi-Fi and LTE, two log sets).
 *
 * Round layout mirrors the synthetic paired trial (controls bracket the pair):
 * `CONTROL_PRE -> CANDIDATE -> NEUTRAL -> CONTROL_POST`.
 *
 * - CONTROL arms: control-group probes DIRECT (network witness, never through
 *   the engine under test). A round is valid only when every control attempt
 *   matches an accepted outcome; otherwise `reason=CONTROL_FAILED`, kept in the
 *   log (contract 8: every attempt, no redaction) and excluded from scoring.
 * - CANDIDATE arm: target probes through the engine (SOCKS hop when present).
 *   Engine config is whatever the operator applied before the run: the neutral
 *   flag ([RealRunMode.NEUTRAL_FLAG], empty strategy line) or one real strategy
 *   ([RealRunMode.STRATEGY]).
 * - NEUTRAL arm: target probes DIRECT — the in-run no-bypass baseline for uplift.
 *
 * Classification rules are [ProbeOutcomeClassifier]'s (ADR §5.4). Environment
 * classes ([ProbeClassification.UnexpectedRedirect], [ProbeClassification.CatalogMismatch])
 * are never a candidate penalty (V-05): the affected arm/round is excluded from
 * scoring (`reason=CANDIDATE_ENVIRONMENT` / `NEUTRAL_ENVIRONMENT`), not failed.
 * A round whose attempts all point at foreign-host redirects suspects a captive
 * portal and aborts the run; more than two degraded control attempts terminate
 * it as `CONTROL_CATALOG_UNSTABLE` (ADR §5.4). Transport failures stay failures
 * (INV5: never a fake pass).
 *
 * Scoring runs only in [RealRunMode.STRATEGY] and only per target probe, through
 * the unchanged layer-1 [RankingScorer]; [RealRunMode.NEUTRAL_FLAG] produces
 * calibration observations only (no tiers, no claims — V-05).
 */
internal object RealProbeRun {

    const val NEUTRAL_FLAG_STRATEGY_ID: String = "neutral-flag"

    const val ARM_CONTROL_PRE: String = "CONTROL_PRE"
    const val ARM_CANDIDATE: String = "CANDIDATE"
    const val ARM_NEUTRAL: String = "NEUTRAL"
    const val ARM_CONTROL_POST: String = "CONTROL_POST"

    fun run(
        config: RealRunConfig,
        profiles: List<ProbeTargetProfile>,
        fetcher: ProbeFetcher,
        urlFactory: (ProbeTargetProfile) -> String = ProbeUrls::https,
        clock: () -> Long = System::currentTimeMillis,
        engineProbe: () -> EngineListenerProbe.Result = { EngineListenerProbe.Result(true, "synthetic: probe not run") },
    ): RealRunResult {
        require(config.rounds >= 1) { "rounds must be >= 1" }
        require(profiles.isNotEmpty()) { "catalog must not be empty" }
        val controls = profiles.filter { it.groupId == ProbeCatalog.CONTROL_GROUP }
        val targets = profiles.filter { it.groupId != ProbeCatalog.CONTROL_GROUP }
        require(controls.isNotEmpty() && targets.isNotEmpty()) { "need control and target probes" }

        // Engine-arm preflight (2026-12-22 calibration lesson): a dead listener
        // makes every CANDIDATE attempt a silent void. STRATEGY runs (whose only
        // purpose is engine measurement) fail fast; NEUTRAL_FLAG calibration runs
        // still collect direct-arm evidence but must banner the dead arm.
        val engineProbeResult = engineProbe()
        val engineAlive = engineProbeResult.listenerOpen
        if (!engineAlive && config.mode == RealRunMode.STRATEGY) {
            return RealRunResult(
                config = config,
                catalogRevision = profiles.first().catalogRevision,
                rounds = emptyList(),
                ranked = emptyList(),
                calibration = emptyList(),
                reportText = RealProbeReport.render(
                    config,
                    profiles,
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    "ENGINE_LISTENER_UNREACHABLE",
                    engineAlive = false,
                    engineProbeDetail = engineProbeResult.detail,
                ),
                abortedReason = "ENGINE_LISTENER_UNREACHABLE",
                abortedDetail = engineProbeResult.detail,
            )
        }

        val rounds = ArrayList<RealProbeRound>(config.rounds)
        var seq = 0
        for (round in 1..config.rounds) {
            val attempts = ArrayList<RealProbeAttempt>(4 * targets.size)
            for (profile in controls) {
                attempts.add(attempt(++seq, round, ARM_CONTROL_PRE, profile, viaEngine = false, fetcher, urlFactory, clock))
            }
            for (profile in targets) {
                attempts.add(attempt(++seq, round, ARM_CANDIDATE, profile, viaEngine = true, fetcher, urlFactory, clock))
            }
            for (profile in targets) {
                attempts.add(attempt(++seq, round, ARM_NEUTRAL, profile, viaEngine = false, fetcher, urlFactory, clock))
            }
            for (profile in controls) {
                attempts.add(attempt(++seq, round, ARM_CONTROL_POST, profile, viaEngine = false, fetcher, urlFactory, clock))
            }
            val controlsOk = attempts.filter { it.arm == ARM_CONTROL_PRE || it.arm == ARM_CONTROL_POST }
                .all { it.classification is ProbeClassification.Matched }
            rounds.add(
                RealProbeRound(
                    round = round,
                    valid = controlsOk,
                    invalidReason = if (controlsOk) null else "CONTROL_FAILED",
                    attempts = attempts,
                ),
            )
            // Incremental abort checks (WS-R-ADV-1, run-budget bound): identical
            // predicates as the former post-hoc checks, evaluated per completed
            // round so a dead network cannot burn the whole 300 s FGS budget
            // before the run declares itself unusable.
            if (ProbeOutcomeClassifier.suspectCaptivePortal(attempts.map { it.classification })) {
                return finish(config, profiles, rounds, emptyList(), "CAPTIVE_PORTAL_SUSPECT", engineAlive, engineProbeResult.detail)
            }
            val degradedControls = rounds.sumOf { r ->
                r.attempts.count {
                    (it.arm == ARM_CONTROL_PRE || it.arm == ARM_CONTROL_POST) &&
                        it.classification !is ProbeClassification.Matched
                }
            }
            if (degradedControls > 2) {
                return finish(config, profiles, rounds, emptyList(), "CONTROL_CATALOG_UNSTABLE", engineAlive, engineProbeResult.detail)
            }
        }

        val allAttempts = rounds.flatMap { it.attempts }
        val projected = targets.map { projectRun(it, rounds) }

        val ranked = if (config.mode == RealRunMode.STRATEGY) {
            RankingScorer.rank(projected)
        } else {
            emptyList()
        }
        return RealRunResult(
            config = config,
            catalogRevision = profiles.first().catalogRevision,
            rounds = rounds,
            ranked = ranked,
            calibration = RealProbeReport.observations(allAttempts),
            reportText = RealProbeReport.render(config, profiles, rounds, projected, ranked, null, engineAlive, engineProbeResult.detail),
            abortedReason = null,
        )
    }

    private fun finish(
        config: RealRunConfig,
        profiles: List<ProbeTargetProfile>,
        rounds: List<RealProbeRound>,
        projected: List<StrategyRun>,
        abortedReason: String,
        engineAlive: Boolean,
        engineProbeDetail: String,
    ): RealRunResult {
        val allAttempts = rounds.flatMap { it.attempts }
        return RealRunResult(
            config = config,
            catalogRevision = profiles.first().catalogRevision,
            rounds = rounds,
            ranked = emptyList(),
            calibration = RealProbeReport.observations(allAttempts),
            reportText = RealProbeReport.render(config, profiles, rounds, projected, emptyList(), abortedReason, engineAlive, engineProbeDetail),
            abortedReason = abortedReason,
            abortedDetail = engineProbeDetail,
        )
    }

    /** Per-target projection onto the layer-1 paired-round model (scoring seam). */
    private fun projectRun(profile: ProbeTargetProfile, rounds: List<RealProbeRound>): StrategyRun {
        val projected = rounds.map { round ->
            val candidate = round.attempts.firstOrNull { it.arm == ARM_CANDIDATE && it.profile.probeId == profile.probeId }
            val neutral = round.attempts.firstOrNull { it.arm == ARM_NEUTRAL && it.profile.probeId == profile.probeId }
            val candidateEnv = candidate != null && isEnvironment(candidate.classification)
            val neutralEnv = neutral != null && isEnvironment(neutral.classification)
            val valid = round.valid && candidate != null && neutral != null && !candidateEnv && !neutralEnv
            val reason = when {
                !round.valid -> round.invalidReason
                candidate == null || neutral == null -> "ARM_MISSING"
                candidateEnv -> "CANDIDATE_ENVIRONMENT"
                neutralEnv -> "NEUTRAL_ENVIRONMENT"
                else -> null
            }
            PairedRoundResult(
                round = round.round,
                valid = valid,
                invalidReason = reason,
                candidatePass = candidate?.classification is ProbeClassification.Matched,
                neutralPass = neutral?.classification is ProbeClassification.Matched,
                attempts = emptyList(),
            )
        }
        val entry = StrategyPoolEntry(profile.probeId, "${profile.host}${profile.path}", "catalog:${profile.catalogRevision}", "probe-catalog")
        return StrategyRun(entry, projected)
    }

    private fun isEnvironment(classification: ProbeClassification): Boolean =
        classification is ProbeClassification.UnexpectedRedirect ||
            classification is ProbeClassification.CatalogMismatch

    private fun attempt(
        seq: Int,
        round: Int,
        arm: String,
        profile: ProbeTargetProfile,
        viaEngine: Boolean,
        fetcher: ProbeFetcher,
        urlFactory: (ProbeTargetProfile) -> String,
        clock: () -> Long,
    ): RealProbeAttempt {
        val started = clock()
        val observed = fetcher.fetch(urlFactory(profile), viaEngine)
        val elapsed = (clock() - started).coerceAtLeast(0L)
        return RealProbeAttempt(
            seq = seq,
            round = round,
            arm = arm,
            profile = profile,
            viaEngine = viaEngine,
            status = observed.status,
            locations = observed.locations,
            bodyBytes = observed.bodyBytes,
            truncated = observed.truncated,
            elapsedMs = elapsed,
            classification = ProbeOutcomeClassifier.classify(profile, observed),
        )
    }
}

/** Engine configuration under test, tagged for the log (WSR_PROVENANCE). */
internal enum class RealRunMode {
    /** Engine started with the neutral flag (empty strategy line): no bypass. */
    NEUTRAL_FLAG,

    /** Engine runs one real strategy. */
    STRATEGY,
}

/** Network the operator ran on (calibration requires both). */
internal enum class ProbeNetwork {
    WIFI,
    LTE,
}

internal data class RealRunConfig(
    val mode: RealRunMode,
    val network: ProbeNetwork,
    val strategyId: String,
    val strategyLine: String,
    val rounds: Int,
    /**
     * The strategy REALLY loaded in the engine at run start (owner correction
     * 2026-12-22, WS-R-ADV-2): read from the orchestrator active-strategy triple
     * (display-only read, INV5). `null` = no source line (neutral/default argv).
     */
    val engineStrategyLine: String? = null,
    /** The argv the engine process actually runs (activeStrategy.arguments). */
    val engineStrategyArgv: String = "",
    /** Transport measured via ConnectivityManager at run start (WS-R-ADV-3). */
    val transport: String = "UNKNOWN",
)

/** One real probe attempt, post-classification (full evidence, no redaction). */
internal data class RealProbeAttempt(
    val seq: Int,
    val round: Int,
    val arm: String,
    val profile: ProbeTargetProfile,
    val viaEngine: Boolean,
    val status: Int,
    val locations: List<String>,
    val bodyBytes: Int,
    val truncated: Boolean,
    val elapsedMs: Long,
    val classification: ProbeClassification,
)

internal data class RealProbeRound(
    val round: Int,
    val valid: Boolean,
    val invalidReason: String?,
    val attempts: List<RealProbeAttempt>,
)

/**
 * One observed outcome bucket for calibration records (acceptedOutcomes
 * candidates). [viaEngine] separates engine-arm evidence from the direct
 * baseline: a broken engine must not contaminate acceptedOutcomes records
 * (calibration log analysis 2026-12-22).
 */
internal data class CalibrationObservation(
    val probeId: String,
    val viaEngine: Boolean,
    val status: Int,
    val locations: List<String>,
    val truncated: Boolean,
    val count: Int,
    val classification: String,
)

internal data class RealRunResult(
    val config: RealRunConfig,
    val catalogRevision: String,
    val rounds: List<RealProbeRound>,
    val ranked: List<RankedStrategy>,
    val calibration: List<CalibrationObservation>,
    val reportText: String,
    val abortedReason: String?,
    /** The probe's verbatim detail when aborted; null otherwise (WS-R-ADV-9). */
    val abortedDetail: String? = null,
)
