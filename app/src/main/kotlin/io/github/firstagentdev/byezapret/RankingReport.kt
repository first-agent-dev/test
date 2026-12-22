package io.github.firstagentdev.byezapret

import java.util.Locale

/**
 * WS-R full-log report. Product decision (2026-12-21): at the walking-skeleton
 * stage everything is allowed to be logged, recorded and exported — no
 * censoring/redaction/aliasing (INV3 censorship is paused for WS-R logs only).
 *
 * The rendering is deterministic: no timestamps, no ports, stable ordering.
 * Every attempt lands in the log; `200 + short body` is visibly NOT a pass.
 */
internal object RankingReport {

    fun render(
        fixtureHeader: List<String>,
        runs: List<StrategyRun>,
        ranked: List<RankedStrategy>,
    ): String {
        val out = StringBuilder()
        out.appendLine("=== WS-R RANKING REPORT (FULL LOG, NO REDACTION) ===")
        out.appendLine("# provenance=$WSR_PROVENANCE")
        for (line in fixtureHeader) {
            out.appendLine("# $line")
        }
        out.appendLine()

        out.appendLine("--- SCORED STRATEGY RUNS (full detail) ---")
        for (run in runs) {
            val s = RankingScorer.score(run.entry, run.rounds)
            out.appendLine(
                "STRATEGY ${s.strategyId} name=${s.name} validRounds=${s.validRounds} " +
                    "passes=${s.candidatePasses} neutralPasses=${s.neutralPasses} " +
                    "passRate=${fmt3(s.passRate)} uplift=${fmt3(s.uplift)} score=${fmt1(s.score)}",
            )
            for (round in run.rounds) {
                val reason = round.invalidReason ?: "-"
                out.appendLine(
                    "ROUND strategy=${run.entry.id} round=${round.round} valid=${round.valid} " +
                        "reason=$reason candidate=${passOrFail(round.candidatePass)} " +
                        "neutral=${passOrFail(round.neutralPass)}",
                )
                for (attempt in round.attempts) {
                    out.appendLine(
                        "ATTEMPT strategy=${attempt.strategyId} round=${attempt.round} " +
                            "arm=${attempt.arm} status=${attempt.status} bytes=${attempt.bodyBytes}",
                    )
                }
            }
        }
        out.appendLine()

        out.appendLine("--- RANKED MAIN LIST (descending score; display-only ordering) ---")
        for (r in ranked) {
            out.appendLine(
                "[tier ${r.tier}] ${fmt1(r.score.score)} pts ${r.workability} " +
                    "${r.entry.id} ${r.entry.name} $WSR_PROVENANCE",
            )
        }
        val attempts = runs.sumOf { run -> run.rounds.sumOf { it.attempts.size } }
        out.appendLine("=== END (attempts=$attempts, strategies=${runs.size}) ===")
        return out.toString()
    }

    private fun passOrFail(pass: Boolean): String = if (pass) "PASS" else "FAIL"

    private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)

    private fun fmt3(value: Double): String = String.format(Locale.US, "%.3f", value)
}
