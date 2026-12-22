package io.github.firstagentdev.byezapret

/**
 * WS-R («Ранжирующий walking skeleton») — pure ranking core.
 *
 * Owner-authorized form: `worklogs/android-dpi-tg-bypass/notes/ws-r-ranking-walking-skeleton.md`.
 * The pool is measured with paired rounds against a neutral arm, scored with a
 * deterministic conservative score, ranked descending (display-only ordering),
 * and marked WORKING / UNCONFIRMED / NOT_WORKING. No production plan write,
 * no auto-selection, no Q50-B machinery — presentation and evidence only.
 */

/** A probe "passes" only with HTTP 200 AND the full body (200 alone proves nothing). */
internal const val FULL_BODY_BYTES = 1024

internal const val CONTROL_BODY_BYTES = 64

/** Short body of a [GroundTruthProfile.TRUNCATED_BODY] response: 200 status, not a pass. */
internal const val TRUNCATED_BODY_BYTES = 32

/**
 * Mandatory provenance marker (WS-R contract 4 / TEST-WSR-L2-05, V-05 honesty):
 * every ranked row in reports and UI badges carries it — synthetic fixture results
 * never claim official-app capability. Single producer for both renderers.
 */
internal const val WSR_PROVENANCE = "SYNTHETIC (WS-R fixture)"

internal const val NEUTRAL_STRATEGY_ID = "neutral"

/** Ground-truth schedule of one strategy inside the fake blocking/open network. */
internal enum class GroundTruthProfile {
    /** Always passes. */
    WORKS,

    /** Always blocked (502, zero body). */
    BROKEN,

    /** Deterministic half of the attempts pass (odd attempts). */
    NOISY_HALF,

    /** Always HTTP 200 but a short body — "200 is not success". */
    TRUNCATED_BODY,

    /** Exactly mimics the neutral arm (satisficing tie). */
    NEUTRAL_LIKE,
}

/** Behavior of undescynced/neutral traffic in the fixture network. */
internal enum class NeutralMode {
    /** Neutral traffic is blocked (we are searching for a bypass). */
    BLOCKED,

    /** No blocking at all (satisficing: nobody should beat neutral). */
    OPEN,
}

internal data class ProbeAttempt(
    val seq: Int,
    val round: Int,
    val arm: String,
    val strategyId: String,
    val status: Int,
    val bodyBytes: Int,
) {
    val isProbePass: Boolean
        get() = status == 200 && bodyBytes == FULL_BODY_BYTES

    val isControlOk: Boolean
        get() = status == 200
}

internal data class PairedRoundResult(
    val round: Int,
    val valid: Boolean,
    val invalidReason: String?,
    val candidatePass: Boolean,
    val neutralPass: Boolean,
    val attempts: List<ProbeAttempt>,
)

internal data class StrategyRun(
    val entry: StrategyPoolEntry,
    val rounds: List<PairedRoundResult>,
)

internal data class StrategyScore(
    val strategyId: String,
    val name: String,
    val validRounds: Int,
    val candidatePasses: Int,
    val neutralPasses: Int,
    val passRate: Double,
    val uplift: Double,
    val passRateLower: Double,
    val upliftLower: Double,
    val score: Double,
)

internal enum class Workability {
    WORKING,
    UNCONFIRMED,
    NOT_WORKING,
}

internal data class RankedStrategy(
    val entry: StrategyPoolEntry,
    val score: StrategyScore,
    val workability: Workability,
    val tier: Int,
)

/**
 * Deterministic, explainable scoring (WS-R note §Модель скоринга).
 *
 * On a strategy with n valid paired rounds, k candidate passes, m neutral passes:
 *  - passRate = k/n, uplift = (k - m)/n
 *  - lower bounds subtract a small-sample penalty 1/(2n)
 *  - score = 100 * (0.6*passRateLower + 0.4*upliftLower), points 0..100
 *  - scores within [TIE_BAND] share one tier; inside a tier the order is
 *    stable (by id) — there are no lucky winners.
 */
internal object RankingScorer {

    const val TIE_BAND = 5.0

    fun score(entry: StrategyPoolEntry, rounds: List<PairedRoundResult>): StrategyScore {
        val valid = rounds.filter { it.valid }
        val n = valid.size
        val k = valid.count { it.candidatePass }
        val m = valid.count { it.neutralPass }
        val passRate = if (n == 0) 0.0 else k.toDouble() / n
        val uplift = if (n == 0) 0.0 else (k - m).toDouble() / n
        val penalty = if (n == 0) 1.0 else 1.0 / (2.0 * n)
        val passRateLower = maxOf(0.0, passRate - penalty)
        val upliftLower = maxOf(0.0, uplift - penalty)
        val score = 100.0 * (0.6 * passRateLower + 0.4 * upliftLower)
        return StrategyScore(
            strategyId = entry.id,
            name = entry.name,
            validRounds = n,
            candidatePasses = k,
            neutralPasses = m,
            passRate = passRate,
            uplift = uplift,
            passRateLower = passRateLower,
            upliftLower = upliftLower,
            score = score,
        )
    }

    fun workability(s: StrategyScore): Workability = when {
        s.validRounds >= 3 && s.uplift >= 0.5 && s.passRate >= 0.75 -> Workability.WORKING
        s.validRounds >= 3 && s.uplift <= 0.0 && s.passRate <= 0.25 -> Workability.NOT_WORKING
        else -> Workability.UNCONFIRMED
    }

    fun rank(runs: List<StrategyRun>): List<RankedStrategy> {
        val scored = runs.map { it.entry to score(it.entry, it.rounds) }
        val sorted = scored.sortedWith(
            compareByDescending<Pair<StrategyPoolEntry, StrategyScore>> { it.second.score }
                .thenBy { it.first.id },
        )
        val result = ArrayList<RankedStrategy>(sorted.size)
        var tier = 0
        var bandTop = 0.0
        sorted.forEachIndexed { index, (entry, s) ->
            if (index == 0) {
                bandTop = s.score
            } else if (bandTop - s.score > TIE_BAND) {
                bandTop = s.score
                tier += 1
            }
            result.add(RankedStrategy(entry, s, workability(s), tier))
        }
        return result
    }
}
