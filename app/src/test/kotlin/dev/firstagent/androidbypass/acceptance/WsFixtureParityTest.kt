package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.GroundTruthProfile
import io.github.firstagentdev.byezapret.NeutralMode
import io.github.firstagentdev.byezapret.RankingGroundTruthServer
import io.github.firstagentdev.byezapret.RankingTrialRunner
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyRun
import io.github.firstagentdev.byezapret.WsFixtureServer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * TEST-WSR-L2-01 (WS-R L2 step 1; INV5 evidence classification): the raw-socket
 * fixture ([WsFixtureServer], device-capable) must be behavior-identical to the
 * JDK fixture ([RankingGroundTruthServer], JVM/CI-only) — same schedules, same
 * INVALID-round classification, same status/bytes per attempt. This is the SSOT
 * proof for `GroundTruthOracle`: a forked schedule on either transport fails here.
 */
class WsFixtureParityTest {

    private fun entry(id: String): StrategyPoolEntry =
        StrategyPoolEntry(id, "strategy-$id", "-x", "ws-r-fixture")

    private fun runAgainst(baseUrl: String, entries: List<StrategyPoolEntry>, rounds: Int): List<StrategyRun> =
        RankingTrialRunner(baseUrl, rounds).run(entries)

    @Test
    fun allGroundTruthProfilesAndInvalidRoundsMatchTheJdkFixture() {
        val profiles = mapOf(
            "p-a" to GroundTruthProfile.WORKS,
            "p-b" to GroundTruthProfile.BROKEN,
            "p-c" to GroundTruthProfile.NOISY_HALF,
            "p-d" to GroundTruthProfile.TRUNCATED_BODY,
            "p-e" to GroundTruthProfile.NEUTRAL_LIKE,
        )
        val brokenControlRounds = setOf(2, 4)
        val entries = profiles.keys.sorted().map { entry(it) }

        val jdkRuns = RankingGroundTruthServer(NeutralMode.BLOCKED, profiles, brokenControlRounds).use { server ->
            runAgainst(server.baseUrl, entries, 6)
        }
        val wsRuns = WsFixtureServer(NeutralMode.BLOCKED, profiles, brokenControlRounds).use { server ->
            runAgainst(server.baseUrl, entries, 6)
        }

        assertEquals(
            "raw-socket fixture must be byte-identical to the JDK fixture (BLOCKED + INVALID rounds)",
            jdkRuns,
            wsRuns,
        )
    }

    @Test
    fun openNeutralModeMatchesTheJdkFixture() {
        val profiles = mapOf(
            "o-a" to GroundTruthProfile.WORKS,
            "o-b" to GroundTruthProfile.NEUTRAL_LIKE,
            "o-c" to GroundTruthProfile.NOISY_HALF,
            "o-d" to GroundTruthProfile.BROKEN,
        )
        val entries = profiles.keys.sorted().map { entry(it) }

        val jdkRuns = RankingGroundTruthServer(NeutralMode.OPEN, profiles).use { server ->
            runAgainst(server.baseUrl, entries, 3)
        }
        val wsRuns = WsFixtureServer(NeutralMode.OPEN, profiles).use { server ->
            runAgainst(server.baseUrl, entries, 3)
        }

        assertEquals(
            "raw-socket fixture must be byte-identical to the JDK fixture (OPEN neutral mode)",
            jdkRuns,
            wsRuns,
        )
    }
}
