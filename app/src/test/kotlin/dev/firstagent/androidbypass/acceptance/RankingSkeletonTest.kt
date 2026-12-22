package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.GroundTruthProfile
import io.github.firstagentdev.byezapret.NeutralMode
import io.github.firstagentdev.byezapret.RankingGroundTruthServer
import io.github.firstagentdev.byezapret.RankingReport
import io.github.firstagentdev.byezapret.RankingScorer
import io.github.firstagentdev.byezapret.RankingTrialRunner
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyRun
import io.github.firstagentdev.byezapret.Workability
import io.github.firstagentdev.byezapret.RankedStrategy
import io.github.firstagentdev.byezapret.WSR_PROVENANCE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WS-R acceptance (owner-authorized form 2026-12-21):
 * `worklogs/android-dpi-tg-bypass/notes/ws-r-ranking-walking-skeleton.md`.
 *
 * Proves the lab concept is viable end to end: the pool is measured with paired
 * rounds against ground truth, ranked by conservative score, marked honestly,
 * and exported as a full log without redaction.
 */
class RankingSkeletonTest {

    private fun entry(id: String): StrategyPoolEntry =
        StrategyPoolEntry(id, "strategy-$id", "-x", "ws-r-fixture")

    private class FixtureResult(
        val runs: List<StrategyRun>,
        val ranked: List<RankedStrategy>,
        val report: String,
    )

    private fun runFixture(
        neutralMode: NeutralMode,
        profiles: Map<String, GroundTruthProfile>,
        roundsPerStrategy: Int,
        brokenControlRounds: Set<Int> = emptySet(),
        entriesOverride: List<StrategyPoolEntry>? = null,
    ): FixtureResult {
        val entries = entriesOverride ?: profiles.keys.sorted().map { entry(it) }
        RankingGroundTruthServer(neutralMode, profiles, brokenControlRounds).use { server ->
            val runs = RankingTrialRunner(server.baseUrl, roundsPerStrategy).run(entries)
            val ranked = RankingScorer.rank(runs)
            val header = listOf("neutralMode=$neutralMode", "roundsPerStrategy=$roundsPerStrategy") +
                profiles.entries.sortedBy { it.key }.map { "profile ${it.key}=${it.value}" }
            return FixtureResult(runs, ranked, RankingReport.render(header, runs, ranked))
        }
    }

    @Test
    fun blockedNetworkRankingRecoversGroundTruthOrder() {
        val profiles = mapOf(
            "ws-a" to GroundTruthProfile.WORKS,
            "ws-b" to GroundTruthProfile.WORKS,
            "ws-c" to GroundTruthProfile.NOISY_HALF,
            "ws-d" to GroundTruthProfile.BROKEN,
            "ws-e" to GroundTruthProfile.TRUNCATED_BODY,
            "ws-f" to GroundTruthProfile.NEUTRAL_LIKE,
        )
        val result = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 6)
        val byId = result.ranked.associateBy { it.entry.id }

        assertEquals(
            listOf("ws-a", "ws-b", "ws-c", "ws-d", "ws-e", "ws-f"),
            result.ranked.map { it.entry.id },
        )
        assertEquals(0, byId.getValue("ws-a").tier)
        assertEquals(0, byId.getValue("ws-b").tier)
        assertEquals(1, byId.getValue("ws-c").tier)
        assertEquals(2, byId.getValue("ws-d").tier)
        assertEquals(2, byId.getValue("ws-e").tier)
        assertEquals(2, byId.getValue("ws-f").tier)

        assertEquals(Workability.WORKING, byId.getValue("ws-a").workability)
        assertEquals(Workability.WORKING, byId.getValue("ws-b").workability)
        assertEquals(Workability.UNCONFIRMED, byId.getValue("ws-c").workability)
        assertEquals(Workability.NOT_WORKING, byId.getValue("ws-d").workability)
        assertEquals(Workability.NOT_WORKING, byId.getValue("ws-e").workability)
        assertEquals(Workability.NOT_WORKING, byId.getValue("ws-f").workability)

        // NOISY_HALF passes exactly attempts 1/3/5 of 6 — visible in the score.
        assertEquals(3, byId.getValue("ws-c").score.candidatePasses)
    }

    @Test
    fun identicalStrategiesShareTieBandAndReportsAreDeterministic() {
        val profiles = mapOf(
            "t-x1" to GroundTruthProfile.WORKS,
            "t-x2" to GroundTruthProfile.WORKS,
            "t-y" to GroundTruthProfile.BROKEN,
        )
        val first = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 3)
        val second = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 3)
        val byId = first.ranked.associateBy { it.entry.id }

        assertEquals("full reports must be deterministic", second.report, first.report)
        assertEquals(byId.getValue("t-x1").tier, byId.getValue("t-x2").tier)
        assertTrue(
            "identical strategies must score identically",
            kotlin.math.abs(byId.getValue("t-x1").score.score - byId.getValue("t-x2").score.score) < 0.001,
        )
        assertEquals(0, byId.getValue("t-x1").tier)
        assertEquals(1, byId.getValue("t-y").tier)
    }

    @Test
    fun brokenControlRoundsAreExcludedFromScoringAndVisibleInLog() {
        val profiles = mapOf("c-a" to GroundTruthProfile.WORKS)
        val result = runFixture(
            NeutralMode.BLOCKED,
            profiles,
            roundsPerStrategy = 6,
            brokenControlRounds = setOf(2, 4),
        )
        val run = result.runs.single()
        val byRound = run.rounds.associateBy { it.round }

        assertEquals(true, byRound.getValue(1).valid)
        assertEquals(false, byRound.getValue(2).valid)
        assertEquals("CONTROL_FAILED", byRound.getValue(2).invalidReason)
        assertEquals(false, byRound.getValue(4).valid)
        assertEquals(true, byRound.getValue(6).valid)

        val score = result.ranked.single().score
        assertEquals(4, score.validRounds)
        assertEquals(4, score.candidatePasses)
        assertEquals(Workability.WORKING, result.ranked.single().workability)

        assertTrue(
            "invalid rounds must stay visible in the full log with their reason",
            result.report.contains("round=2 valid=false reason=CONTROL_FAILED"),
        )
    }

    @Test
    fun openNetworkNeverMarksStrategiesWorkingAgainstNeutral() {
        val profiles = mapOf(
            "o-a" to GroundTruthProfile.WORKS,
            "o-b" to GroundTruthProfile.NEUTRAL_LIKE,
            "o-c" to GroundTruthProfile.NOISY_HALF,
        )
        val result = runFixture(NeutralMode.OPEN, profiles, roundsPerStrategy = 6)

        assertTrue(
            "when neutral passes nobody beats it — satisficing must not invent a winner",
            result.ranked.none { it.workability == Workability.WORKING },
        )
        val byId = result.ranked.associateBy { it.entry.id }
        assertEquals(Workability.UNCONFIRMED, byId.getValue("o-a").workability)
        assertTrue(
            "o-a uplift over neutral must be zero",
            kotlin.math.abs(byId.getValue("o-a").score.uplift) < 0.001,
        )
    }

    @Test
    fun truncatedBodyIsNotAPassEvenWithHttp200() {
        val profiles = mapOf("tr" to GroundTruthProfile.TRUNCATED_BODY)
        val result = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 3)
        val ranked = result.ranked.single()

        assertEquals(0, ranked.score.candidatePasses)
        assertEquals(Workability.NOT_WORKING, ranked.workability)
        assertTrue(
            "200 + short body must be visible as a non-pass in the log",
            result.report.contains("arm=CANDIDATE status=200 bytes=32") &&
                result.report.contains("candidate=FAIL"),
        )
    }

    @Test
    fun fullLogExportsEveryAttemptWithoutRedaction() {
        val profiles = mapOf(
            "l-a" to GroundTruthProfile.WORKS,
            "l-b" to GroundTruthProfile.BROKEN,
        )
        val result = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 3)

        val attemptLines = result.report.lineSequence().count { it.startsWith("ATTEMPT ") }
        assertEquals(2 * 3 * 4, attemptLines)
        assertTrue(result.report.contains("FULL LOG, NO REDACTION"))
        assertFalse(
            "WS-R policy: everything is logged — no redaction markers allowed",
            result.report.contains("REDACTED"),
        )
        assertTrue(result.report.contains("strategy=l-a"))
        assertTrue(result.report.contains("strategy=l-b"))
    }

    @Test
    fun realPoolEntriesRankThroughTheSameContour() {
        val entries = StrategyPool.entries.take(4)
        val profiles = mapOf(
            entries[0].id to GroundTruthProfile.WORKS,
            entries[1].id to GroundTruthProfile.BROKEN,
            entries[2].id to GroundTruthProfile.NOISY_HALF,
            entries[3].id to GroundTruthProfile.TRUNCATED_BODY,
        )
        val result = runFixture(
            NeutralMode.BLOCKED,
            profiles,
            roundsPerStrategy = 3,
            entriesOverride = entries,
        )

        assertEquals(4, result.ranked.size)
        assertEquals(entries[0].id, result.ranked.first().entry.id)
        assertEquals(Workability.WORKING, result.ranked.first().workability)
        val byId = result.ranked.associateBy { it.entry.id }
        // 2/3 noisy passes stay below the 0.75 confirmation threshold.
        assertEquals(Workability.UNCONFIRMED, byId.getValue(entries[2].id).workability)
        assertEquals(Workability.NOT_WORKING, byId.getValue(entries[1].id).workability)
    }

    @Test
    fun rankingRowsAndHeaderCarryTheSyntheticProvenance() {
        val profiles = mapOf("pr-a" to GroundTruthProfile.WORKS, "pr-b" to GroundTruthProfile.BROKEN)
        val result = runFixture(NeutralMode.BLOCKED, profiles, roundsPerStrategy = 3)

        assertTrue(result.report.contains("provenance=$WSR_PROVENANCE"))
        val rankedLines = result.report.lineSequence().filter { it.startsWith("[tier ") }.toList()
        assertEquals(2, rankedLines.size)
        assertTrue(
            "каждая строка рейтинга несёт синтетический провенанс (DoD-7)",
            rankedLines.all { it.endsWith(WSR_PROVENANCE) },
        )
    }
}
