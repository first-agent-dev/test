package io.github.firstagentdev.byezapret

/**
 * Real probe run report (WS-R L3; contract 8: every attempt, no redaction —
 * the same full-log discipline as [RankingReport], with catalog/classification
 * evidence instead of fixture pass bits).
 *
 * Deterministic structure: stable ordering, no ports; `ms=` carries observed
 * latency because latency is calibration evidence the operator needs (the
 * no-timestamps rule served fixture snapshots; real runs record facts, V-05).
 */
internal object RealProbeReport {

    /**
     * Provenance of real probe logs (V-05 honesty). The synthetic ranking
     * reports keep [WSR_PROVENANCE]; real device runs must never claim fixture
     * provenance (observed bug in calibration logs 2026-12-22: real runs were
     * labeled `SYNTHETIC (WS-R fixture)` because both reports shared one const).
     */
    const val WSR_REAL_PROVENANCE: String = "REAL (device probe, owner-executed)"

    fun render(
        config: RealRunConfig,
        profiles: List<ProbeTargetProfile>,
        rounds: List<RealProbeRound>,
        projected: List<StrategyRun>,
        ranked: List<RankedStrategy>,
        abortedReason: String?,
        engineAlive: Boolean = true,
        engineProbeDetail: String = "(probe not run)",
    ): String {
        val out = StringBuilder()
        out.appendLine("=== WS-R REAL PROBE RUN (FULL LOG, NO REDACTION) ===")
        out.appendLine("# provenance=$WSR_REAL_PROVENANCE")
        out.appendLine("# catalogRevision=${profiles.first().catalogRevision}")
        out.appendLine("# mode=${config.mode}")
        out.appendLine("# network=${config.network}")
        out.appendLine("# transport=${config.transport} (measured at run start)")
        out.appendLine("# strategyId=${config.strategyId}")
        out.appendLine("# strategyLine=${config.strategyLine}")
        out.appendLine("# engineStrategy=${config.engineStrategyLine ?: "(none; neutral default)"}")
        out.appendLine("# engineArgv=${config.engineStrategyArgv}")
        out.appendLine("# rounds=${config.rounds}")
        if (engineAlive) {
            out.appendLine("# engineArm=OK (listener reachable at run start: $engineProbeDetail)")
        } else {
            // WS-R-ADV-9: show what the probe REALLY dialed and what REALLY
            // happened — never a hardcoded host/verdict that can disagree with
            // the socket's own endpoint and exception.
            out.appendLine("# engineArm=DEAD ($engineProbeDetail; CANDIDATE arm void)")
        }
        for (profile in profiles) {
            out.appendLine(
                "# probe ${profile.probeId} group=${profile.groupId} host=${profile.host} " +
                    "path=${profile.path} body=${profile.bodyProfile} " +
                    "accepted=${profile.acceptedOutcomes.joinToString(",") { it.outcomeId }}",
            )
        }
        out.appendLine()

        out.appendLine("--- ATTEMPTS (full detail) ---")
        for (round in rounds) {
            for (attempt in round.attempts) {
                val locations = if (attempt.locations.isEmpty()) "-" else attempt.locations.joinToString("|")
                out.appendLine(
                    "ATT seq=${attempt.seq} round=${attempt.round} arm=${attempt.arm} " +
                        "probe=${attempt.profile.probeId} via=${if (attempt.viaEngine) "engine" else "direct"} " +
                        "status=${attempt.status} loc=$locations bytes=${attempt.bodyBytes} " +
                        "trunc=${attempt.truncated} ms=${attempt.elapsedMs} " +
                        "class=${renderClassification(attempt.classification)}",
                )
            }
        }
        out.appendLine()

        out.appendLine("--- ROUNDS ---")
        for (round in rounds) {
            out.appendLine(
                "ROUND round=${round.round} valid=${round.valid} reason=${round.invalidReason ?: "-"}",
            )
        }
        out.appendLine()

        out.appendLine("--- SCORING EXCLUSIONS (per target probe; environment is never a penalty) ---")
        for (run in projected) {
            for (round in run.rounds) {
                if (round.invalidReason != null) {
                    out.appendLine("EXCL strategy=${run.entry.id} round=${round.round} reason=${round.invalidReason}")
                }
            }
        }
        out.appendLine()

        out.appendLine("--- CALIBRATION OBSERVATIONS (acceptedOutcomes candidates) ---")
        val observations = observations(rounds.flatMap { it.attempts })
        for (observation in observations) {
            val locations = if (observation.locations.isEmpty()) "-" else observation.locations.joinToString("|")
            out.appendLine(
                "CALIB probe=${observation.probeId} via=${if (observation.viaEngine) "engine" else "direct"} " +
                    "status=${observation.status} loc=$locations " +
                    "trunc=${observation.truncated} count=${observation.count} class=${observation.classification}",
            )
        }
        out.appendLine()

        if (abortedReason != null) {
            out.appendLine("--- ABORTED reason=$abortedReason (no scoring) ---")
            if (abortedReason == "ENGINE_LISTENER_UNREACHABLE") {
                out.appendLine(
                    "--- ACTION REQUIRED: start the engine and rerun / " +
                        "Запустите движок и повторите прогон: слушатель недоступен " +
                        "($engineProbeDetail) ---",
                )
            }
        } else if (ranked.isEmpty()) {
            out.appendLine("--- NO SCORING (calibration run) ---")
        } else {
            out.appendLine("--- SCORED PROBE RUNS (layer-1 model, per target probe) ---")
            for (row in ranked) {
                val s = row.score
                out.appendLine(
                    "STRATEGY ${s.strategyId} name=${s.name} validRounds=${s.validRounds} " +
                        "passes=${s.candidatePasses} neutralPasses=${s.neutralPasses} " +
                        "passRate=${fmt3(s.passRate)} uplift=${fmt3(s.uplift)} score=${fmt1(s.score)} " +
                        "tier=${row.tier} workability=${row.workability}",
                )
            }
        }
        out.appendLine()
        val totalAttempts = rounds.sumOf { it.attempts.size }
        out.appendLine("END attempts=$totalAttempts rounds=${rounds.size} mode=${config.mode}")
        return out.toString()
    }

    fun renderClassification(classification: ProbeClassification): String = when (classification) {
        is ProbeClassification.Matched -> "Matched(${classification.outcomeId})"
        is ProbeClassification.UnexpectedRedirect -> "UnexpectedRedirect(${classification.reason})"
        is ProbeClassification.CatalogMismatch -> "CatalogMismatch(${classification.reason})"
        ProbeClassification.InvalidProvider -> "InvalidProvider"
        is ProbeClassification.NotAccepted -> "NotAccepted(${classification.status})"
        ProbeClassification.BodyTruncated -> "BodyTruncated"
        ProbeClassification.TransportFailure -> "TransportFailure"
    }

    /** Calibration observations: distinct observed outcomes per probe with counts. */
    fun observations(attempts: List<RealProbeAttempt>): List<CalibrationObservation> {
        data class Key(
            val probeId: String,
            val viaEngine: Boolean,
            val status: Int,
            val locations: List<String>,
            val truncated: Boolean,
            val classification: String,
        )
        val counts = LinkedHashMap<Key, Int>()
        for (attempt in attempts) {
            val key = Key(
                attempt.profile.probeId,
                attempt.viaEngine,
                attempt.status,
                attempt.locations,
                attempt.truncated,
                renderClassification(attempt.classification),
            )
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts.map { (key, count) ->
            CalibrationObservation(key.probeId, key.viaEngine, key.status, key.locations, key.truncated, count, key.classification)
        }
    }

    private fun fmt3(value: Double): String = String.format(java.util.Locale.US, "%.3f", value)
    private fun fmt1(value: Double): String = String.format(java.util.Locale.US, "%.1f", value)
}
