package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.EngineListenerProbe
import io.github.firstagentdev.byezapret.ExpectedHttpOutcome
import io.github.firstagentdev.byezapret.ObservedHttpOutcome
import io.github.firstagentdev.byezapret.ProbeBodyProfile
import io.github.firstagentdev.byezapret.ProbeCatalog
import io.github.firstagentdev.byezapret.ProbeFetcher
import io.github.firstagentdev.byezapret.ProbeNetwork
import io.github.firstagentdev.byezapret.ProbeTargetProfile
import io.github.firstagentdev.byezapret.RealProbeReport
import io.github.firstagentdev.byezapret.RealProbeRun
import io.github.firstagentdev.byezapret.RealRunConfig
import io.github.firstagentdev.byezapret.RealRunMode
import io.github.firstagentdev.byezapret.RealRunResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * TEST-WSR-L3-03 (WS-R L3; owner hybrid decision 2026-12-22): the real-run core
 * keeps the paired layout (CONTROL_PRE -> CANDIDATE -> NEUTRAL -> CONTROL_POST),
 * tags CANDIDATE as the engine arm, excludes CONTROL_FAILED and environment
 * rounds from scoring (ADR §5.4: environment is never a candidate penalty),
 * aborts on captive-portal suspects and CONTROL_CATALOG_UNSTABLE, scores
 * STRATEGY runs through the unchanged layer-1 model (INV5: transport failure is
 * never a fake pass) and emits calibration observations without scoring for
 * NEUTRAL_FLAG runs (V-05: no claims without calibration).
 */
class RealProbeRunTest {

    private class FakeFetcher(val handler: (String, Boolean) -> ObservedHttpOutcome) : ProbeFetcher {
        val calls = ArrayList<Pair<String, Boolean>>()

        override fun fetch(url: String, viaEngine: Boolean): ObservedHttpOutcome {
            calls.add(url to viaEngine)
            return handler(url, viaEngine)
        }
    }

    private fun target(id: String = "t1"): ProbeTargetProfile = ProbeTargetProfile(
        probeId = id,
        groupId = ProbeCatalog.TARGET_GROUP,
        host = "$id.example",
        path = "/",
        bodyProfile = ProbeBodyProfile.READ_TO_CAP,
        acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "$id-200")),
        catalogRevision = ProbeCatalog.CATALOG_REVISION,
    )

    private fun control(id: String = "c1"): ProbeTargetProfile = ProbeTargetProfile(
        probeId = id,
        groupId = ProbeCatalog.CONTROL_GROUP,
        host = "$id.example",
        path = "/",
        bodyProfile = ProbeBodyProfile.COMPLETE_SMALL_BODY,
        acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "$id-200")),
        catalogRevision = ProbeCatalog.CATALOG_REVISION,
    )

    private fun config(
        mode: RealRunMode = RealRunMode.STRATEGY,
        rounds: Int = 3,
        engineStrategyLine: String? = null,
        engineStrategyArgv: String = "",
        transport: String = "UNKNOWN",
    ): RealRunConfig = RealRunConfig(
        mode = mode,
        network = ProbeNetwork.WIFI,
        strategyId = "pool-01",
        strategyLine = "--split-pos 1 --fake",
        rounds = rounds,
        engineStrategyLine = engineStrategyLine,
        engineStrategyArgv = engineStrategyArgv,
        transport = transport,
    )

    private fun ok(): ObservedHttpOutcome = ObservedHttpOutcome(200, emptyList(), 1200, false)

    private fun run(
        mode: RealRunMode = RealRunMode.STRATEGY,
        rounds: Int = 3,
        profiles: List<ProbeTargetProfile> = listOf(control(), target()),
        handler: (String, Boolean) -> ObservedHttpOutcome = { _, _ -> ok() },
    ): RealRunResult {
        val fetcher = FakeFetcher(handler)
        return RealProbeRun.run(
            config = config(mode, rounds),
            profiles = profiles,
            fetcher = fetcher,
            urlFactory = { "fake://${it.probeId}" },
            clock = { 0L },
        )
    }

    @Test
    fun pairedRoundLayoutMarksOnlyCandidateAsEngineArm() {
        val result = run(profiles = listOf(control("c1"), target("t1"), target("t2")))
        assertEquals(3L, result.rounds.size.toLong())
        val first = result.rounds[0]
        assertEquals(
            listOf("CONTROL_PRE", "CANDIDATE", "CANDIDATE", "NEUTRAL", "NEUTRAL", "CONTROL_POST"),
            first.attempts.map { it.arm },
        )
        assertEquals(listOf(true, true, false, false), first.attempts.drop(1).dropLast(1).map { it.viaEngine })
        assertEquals((1L..6L).toList(), first.attempts.map { it.seq.toLong() })
        assertEquals(7L, result.rounds[1].attempts[0].seq.toLong())
    }

    @Test
    fun controlFailureKeepsRoundInLogButExcludesItFromScoring() {
        var controlCalls = 0
        val result = run { url, _ ->
            if (url == "fake://c1") {
                controlCalls += 1
                if (controlCalls == 3) ObservedHttpOutcome(503, emptyList(), 0, false) else ok()
            } else {
                ok()
            }
        }
        assertEquals(true, result.rounds[0].valid)
        assertEquals(false, result.rounds[1].valid)
        assertEquals("CONTROL_FAILED", result.rounds[1].invalidReason)
        assertEquals(4L, result.rounds[1].attempts.size.toLong()) // kept in the log (contract 8)
        val row = result.ranked.single()
        assertEquals(2L, row.score.validRounds.toLong())
    }

    @Test
    fun strategyModeScoresThroughLayerOneModel() {
        // Candidate always passes through the engine; neutral direct is blocked (INV5: -1 stays a fail).
        val result = run { url, via ->
            if (url == "fake://t1" && !via) ObservedHttpOutcome(-1, emptyList(), 0, false) else ok()
        }
        val row = result.ranked.single()
        assertEquals(3L, row.score.validRounds.toLong())
        assertEquals(3L, row.score.candidatePasses.toLong())
        assertEquals(0L, row.score.neutralPasses.toLong())
        assertTrue("passRate=1.0", abs(row.score.passRate - 1.0) < 1e-9)
        assertTrue("uplift=1.0", abs(row.score.uplift - 1.0) < 1e-9)
        // score = 100 * (0.6 + 0.4) * (1 - 1/(2*3)) = 83.333...
        assertTrue("score=${row.score.score}", abs(row.score.score - 83.3333333) < 1e-3)
        assertTrue(result.reportText.contains("mode=STRATEGY"))
        assertTrue(result.reportText.contains("strategyLine=--split-pos 1 --fake"))
        assertEquals(null, result.abortedReason)
    }

    @Test
    fun neutralFlagModeEmitsCalibrationObservationsWithoutScoring() {
        val result = run(mode = RealRunMode.NEUTRAL_FLAG)
        assertEquals(emptyList<io.github.firstagentdev.byezapret.RankedStrategy>(), result.ranked)
        assertTrue(result.reportText.contains("--- NO SCORING (calibration run) ---"))
        assertTrue(result.reportText.contains("CALIB probe=t1 via=engine status=200"))
        assertTrue(result.reportText.contains("CALIB probe=t1 via=direct status=200"))
        assertTrue(result.calibration.isNotEmpty())
        val total = result.calibration.sumOf { it.count }
        assertEquals(12L, total.toLong()) // 3 rounds * 4 attempts
    }

    @Test
    fun transportFailureIsNeverAFakePass() {
        val result = run { url, _ ->
            if (url == "fake://t1") ObservedHttpOutcome(-1, emptyList(), 0, false) else ok()
        }
        val row = result.ranked.single()
        assertEquals(0L, row.score.candidatePasses.toLong())
        assertEquals(0L, row.score.neutralPasses.toLong())
        assertTrue(result.reportText.contains("class=TransportFailure"))
    }

    @Test
    fun environmentRoundIsExcludedNotFailed() {
        // Only the engine arm sees the foreign redirect (environment); the direct
        // neutral arm answers fine. The candidate must not be failed for it (V-05).
        val result = run { url, via ->
            if (url == "fake://t1" && via) {
                ObservedHttpOutcome(302, listOf("https://captive.portal.example/login"), 0, false)
            } else {
                ok()
            }
        }
        assertEquals(null, result.abortedReason) // mixed attempts: not captive
        val row = result.ranked.single()
        assertEquals(0L, row.score.validRounds.toLong()) // every round excluded as environment
        assertTrue(result.reportText.contains("reason=CANDIDATE_ENVIRONMENT"))
        assertTrue(result.reportText.contains("class=CatalogMismatch(FOREIGN_HOST)"))
    }

    @Test
    fun captivePortalSuspectAbortsTheRun() {
        val redirect = ObservedHttpOutcome(302, listOf("https://captive.portal.example/login"), 0, false)
        val result = run(rounds = 2) { _, _ -> redirect }
        assertEquals("CAPTIVE_PORTAL_SUSPECT", result.abortedReason)
        assertEquals(emptyList<io.github.firstagentdev.byezapret.RankedStrategy>(), result.ranked)
        assertTrue(result.reportText.contains("--- ABORTED reason=CAPTIVE_PORTAL_SUSPECT (no scoring) ---"))
    }

    @Test
    fun moreThanTwoDegradedControlsTerminateAsCatalogUnstable() {
        val result = run(rounds = 2) { url, _ ->
            if (url == "fake://c1") ObservedHttpOutcome(500, emptyList(), 0, false) else ok()
        }
        assertEquals("CONTROL_CATALOG_UNSTABLE", result.abortedReason)
        assertTrue(result.reportText.contains("--- ABORTED reason=CONTROL_CATALOG_UNSTABLE (no scoring) ---"))
    }

    @Test
    fun reportCarriesFullProvenanceAndEveryAttempt() {
        val result = run(rounds = 1)
        val text = result.reportText
        assertTrue(text.contains("# provenance=${RealProbeReport.WSR_REAL_PROVENANCE}"))
        assertTrue(text.contains("provenance=REAL (device probe, owner-executed)"))
        assertFalse("real runs must not claim fixture provenance", text.contains("SYNTHETIC"))
        assertTrue(text.contains("# catalogRevision=${ProbeCatalog.CATALOG_REVISION}"))
        assertTrue(text.contains("# network=WIFI"))
        assertTrue(text.contains("# probe t1 group=${ProbeCatalog.TARGET_GROUP}"))
        assertTrue(text.contains("--- ATTEMPTS (full detail) ---"))
        assertTrue(text.contains("ATT seq=1 round=1 arm=CONTROL_PRE probe=c1 via=direct"))
        assertTrue(text.contains("ATT seq=2 round=1 arm=CANDIDATE probe=t1 via=engine"))
        assertTrue(text.contains("END attempts=4 rounds=1 mode=STRATEGY"))
    }

    /**
     * TEST-WSR-L3-03 engine preflight (calibration lesson 2026-12-22: two device
     * batches were silently void with a dead listener): a STRATEGY run must fail
     * fast before any attempt.
     */
    @Test
    fun strategyRunAbortsWhenEngineListenerIsUnreachable() {
        var fetched = 0
        val result = RealProbeRun.run(
            config = config(),
            profiles = listOf(control(), target()),
            fetcher = FakeFetcher({ _, _ -> fetched += 1; ok() }),
            urlFactory = { "fake://${it.probeId}" },
            clock = { 0L },
            engineProbe = { EngineListenerProbe.Result(false, "127.0.0.1:9 Connection refused (test)") },
        )
        assertEquals("ENGINE_LISTENER_UNREACHABLE", result.abortedReason)
        assertEquals(0L, fetched.toLong())
        assertEquals(emptyList<io.github.firstagentdev.byezapret.RealProbeRound>(), result.rounds)
        assertTrue(result.reportText.contains("--- ABORTED reason=ENGINE_LISTENER_UNREACHABLE"))
        assertTrue(result.reportText.contains("engineArm=DEAD"))
        // WS-R-ADV-9: the DEAD caption itself must echo the probe's REAL detail
        // verbatim (its dialled endpoints and the exception text) — a hardcoded
        // host/verdict on this line is exactly the lie the owner found.
        assertTrue(
            result.reportText.contains(
                "# engineArm=DEAD (127.0.0.1:9 Connection refused (test); CANDIDATE arm void)",
            ),
        )
        assertTrue(result.reportText.contains("ACTION REQUIRED"))
    }

    /**
     * TEST-WSR-L3-03: a NEUTRAL_FLAG calibration run still collects direct-arm
     * evidence with a dead engine, but the report banners the dead arm.
     */
    @Test
    fun neutralFlagRunSurvivesDeadEngineWithLoudBanner() {
        val result = RealProbeRun.run(
            config = config(mode = RealRunMode.NEUTRAL_FLAG),
            profiles = listOf(control(), target()),
            fetcher = FakeFetcher({ _, _ -> ok() }),
            urlFactory = { "fake://${it.probeId}" },
            clock = { 0L },
            engineProbe = { EngineListenerProbe.Result(false, "127.0.0.1:9 Connection refused (test)") },
        )
        assertEquals(null, result.abortedReason)
        assertEquals(12L, result.calibration.sumOf { it.count }.toLong())
        assertTrue(result.reportText.contains("engineArm=DEAD"))
    }

    /**
     * TEST-WSR-L3-03: a reachable listener keeps the run alive and reports the
     * healthy arm (default preflight is wired by the production controller).
     */
    @Test
    fun reachableEngineIsBannerAsOk() {
        val result = run()
        assertEquals(null, result.abortedReason)
        assertTrue(result.reportText.contains("engineArm=OK"))
    }

    /**
     * TEST-WSR-L3-03 run-budget bound (WS-R-ADV-1, adversarial review
     * 2026-12-22): a dead network must not burn every round before the run
     * declares itself unusable — aborts stop after the failing round.
     */
    @Test
    fun unstableControlsAbortEarlyInsteadOfBurningAllRounds() {
        val result = run(rounds = 3) { url, _ ->
            if (url == "fake://c1") ObservedHttpOutcome(500, emptyList(), 0, false) else ok()
        }
        assertEquals("CONTROL_CATALOG_UNSTABLE", result.abortedReason)
        assertTrue("early stop expected, got rounds=${result.rounds.size}", result.rounds.size < 3)
    }

    @Test
    fun captivePortalAbortsAfterTheFirstPoisonedRound() {
        val redirect = ObservedHttpOutcome(302, listOf("https://captive.portal.example/login"), 0, false)
        val result = run(rounds = 3) { _, _ -> redirect }
        assertEquals("CAPTIVE_PORTAL_SUSPECT", result.abortedReason)
        assertEquals(1L, result.rounds.size.toLong())
    }

    /**
     * TEST-WSR-L3-03 provenance honesty (WS-R-ADV-2/3, owner correction
     * 2026-12-22): the log states the REAL engine strategy and the MEASURED
     * transport — facts, not disclaimers.
     */
    @Test
    fun reportCarriesRealEngineStrategyAndMeasuredTransport() {
        val text = run().reportText
        assertTrue(text.contains("# engineStrategy=(none; neutral default)"))
        assertTrue(text.contains("# engineArgv="))
        assertTrue(text.contains("# transport=UNKNOWN (measured at run start)"))
        assertFalse("no disclaimer lines", text.contains("NOT_VERIFIED"))
    }

    @Test
    fun reportShowsTheEngineStrategyActuallyLoaded() {
        val result = RealProbeRun.run(
            config = config(
                engineStrategyLine = "-f-1 -Qr -r1+s -d8+s",
                engineStrategyArgv = "-f-1 -Qr -r1+s -d8+s --ip 127.0.0.1 --port 1080",
                transport = "CELLULAR",
            ),
            profiles = listOf(control(), target()),
            fetcher = FakeFetcher({ _, _ -> ok() }),
            urlFactory = { "fake://${it.probeId}" },
            clock = { 0L },
        )
        assertTrue(result.reportText.contains("# engineStrategy=-f-1 -Qr -r1+s -d8+s"))
        assertTrue(result.reportText.contains("# engineArgv=-f-1 -Qr -r1+s -d8+s --ip 127.0.0.1 --port 1080"))
        assertTrue(result.reportText.contains("# transport=CELLULAR (measured at run start)"))
    }
}
