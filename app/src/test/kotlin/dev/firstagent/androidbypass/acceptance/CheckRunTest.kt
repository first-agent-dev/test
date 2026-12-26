package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.CheckProgress
import io.github.firstagentdev.byezapret.CheckResult
import io.github.firstagentdev.byezapret.CheckRun
import io.github.firstagentdev.byezapret.CheckService
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.LabSettings
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Probe
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Verdict
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-3.2 and 3.5 (INV11): the check goes through the list by itself and blames a strategy only for its own failures. */
class CheckRunTest {
    private val video = listOf("rr1---sn-a.googlevideo.com", "rr2---sn-a.googlevideo.com")
    private val youtube = CheckService("youtube", listOf(video, listOf(API)))
    private var clock = 0L
    private var net = "cellular/1"
    private val controls = ArrayDeque<Probe>()
    private val directAnswers = ArrayDeque<Boolean>()
    private var directCalls = 0
    private val directFlags = LinkedHashMap<String, Boolean>()
    private val asked = ArrayList<Triple<Long, String, String>>() // time, strategy, host
    private val results = LinkedHashMap<String, List<CheckResult>>()
    private val progress = ArrayList<CheckProgress>()
    private var stopAfter = Int.MAX_VALUE
    private var find: (String) -> List<String> = { emptyList() }

    /** What each strategy gets: null is an engine that did not start. */
    private var answer: (strategy: String, host: String) -> Outcome? = { _, _ -> Outcome.OK }
    private var ms: (String) -> Long = { 40 }
    private var pairAttempts = 2

    private fun run(count: Int, vararg services: CheckService): CheckState = CheckRun(
        strategies = (1..count).map { StrategyPoolEntry("s$it", "S$it", "-s$it", "test") },
        services = services.toList(),
        attempt = { strategy, _, host ->
            asked += Triple(clock, strategy.id, host)
            val outcome = answer(strategy.id, host)
            val took = if (outcome == Outcome.OK) ms(strategy.id) else 4_000
            clock += took
            outcome?.let { Attempt(strategy.id, "192.0.2.1", it, took) }
        },
        find = { strategy, _ ->
            asked += Triple(clock, strategy.id, CheckService.FINDER)
            find(strategy.id)
        },
        control = { controls.removeFirstOrNull() ?: Probe.ONLINE },
        direct = { directCalls++; directAnswers.removeFirstOrNull() ?: false },
        network = { net },
        clock = { clock },
        sleep = { clock += it },
        stopped = { asked.size >= stopAfter },
        onProgress = progress::add,
        onResults = { service, found, directOk -> results[service] = found; directFlags[service] = directOk },
        random = Random(1),
        pairAttempts = pairAttempts,
    ).run()

    private fun verdicts(service: String = "youtube") = results.getValue(service).associate { it.strategy.id to it.verdict }
    private fun only(vararg good: String): (String, String) -> Outcome? = { strategy, _ -> if (strategy in good) Outcome.OK else Outcome.HELLO_LOST }

    @Test
    fun failedControlVoidsTheRunAndTwoOfThreeRoundsConfirm() {
        // CT-I07-20.2 (INV11.22, A1-1): INCONCLUSIVE before anything was measured stops the run
        // as INCONCLUSIVE — the control no longer claims a "no internet" it cannot prove.
        controls += Probe.INCONCLUSIVE
        assertEquals(CheckState.INCONCLUSIVE, run(3, youtube))
        assertEquals("without a proven network nobody is asked", 0, asked.size)

        // CT-I07-20.2 (INV11.22, A1-1): after a measured service an INCONCLUSIVE control does
        // not stop the run (OR-rule); the measured service stays either way (CT-I07-16.1/CZ-15).
        controls += listOf(Probe.ONLINE, Probe.INCONCLUSIVE)
        assertEquals(CheckState.DONE, run(3, youtube))
        assertEquals("measured before the lost control stays", setOf("youtube"), results.keys)

        controls += listOf(Probe.ONLINE, Probe.ONLINE, Probe.INCONCLUSIVE)
        assertEquals(CheckState.DONE, run(3, youtube, CheckService("instagram", listOf(listOf("www.instagram.com")))))
        // CT-I07-16.1 (CZ-15): both services were measured before their after-controls — both stay.
        assertEquals("measured services stay when a later control goes inconclusive", setOf("youtube", "instagram"), results.keys)

        // s1 always comes through, s2 only the first time, s3 never.
        var second = 0
        answer = { strategy, host ->
            when {
                strategy == "s1" || strategy == "s2" && host != API && second++ == 0 || strategy == "s2" && host == API -> Outcome.OK
                else -> Outcome.RESET
            }
        }
        assertEquals(CheckState.DONE, run(3, youtube))
        assertEquals(mapOf("s1" to Verdict.WORKS, "s2" to Verdict.FAILS, "s3" to Verdict.FAILS), verdicts())
        assertEquals("a verdict without time has none", listOf(40L, null, null), results.getValue("youtube").map { it.ms })
    }

    /** INV11, E499: on LTE there are minutes when nothing reaches the service, whatever the strategy is. */
    @Test
    fun aFailureCountsOnlyIfSomebodyComesThroughLater() {
        answer = only()
        run(4, youtube)
        assertEquals("nothing came through: no strategy is to blame", setOf(Verdict.UNCLEAR), verdicts().values.toSet())
        assertTrue("and its API was not asked", asked.none { it.third == API })

        // The service goes silent for everyone after s3. (CT-I07-13.2 pin: the budget counts distinct
        // strategies now - a blaming pair is re-asked by default, so raw ask counts grew.)
        asked.clear()
        answer = { strategy, _ -> if (asked.filter { it.third == video[0] }.map { it.second }.distinct().size <= 3 && strategy != "s2") Outcome.OK else Outcome.HELLO_LOST }
        run(20, youtube)
        val found = verdicts()
        assertEquals("s3 came through after it", Verdict.FAILS, found["s2"])
        assertEquals("the silence began: nobody after s3 is judged", setOf(Verdict.UNCLEAR), found.filterKeys { it.drop(1).toInt() > 3 }.values.toSet())
        assertEquals("the rest of the list was not wasted on it", 3 + 5, asked.filter { it.third == video[0] }.map { it.second }.distinct().size)
    }

    @Test
    fun theApiIsAskedTwiceAndOnlyForStrategiesThatOpenTheVideo() {
        var refused = 0
        answer = { strategy, host ->
            when {
                host != API -> if (strategy == "s3") Outcome.HELLO_LOST else Outcome.OK
                strategy == "s1" -> Outcome.HELLO_LOST
                strategy == "s2" && refused++ == 0 -> Outcome.HELLO_LOST // 6 of 100 good connections to the API fail
                else -> Outcome.OK
            }
        }
        run(4, youtube)
        assertEquals("video without API is not enough", mapOf("s1" to Verdict.FAILS, "s2" to Verdict.WORKS, "s3" to Verdict.FAILS, "s4" to Verdict.WORKS), verdicts())
        assertTrue(asked.none { it.second == "s3" && it.third == API })
    }

    @Test
    fun theFiveFastestAreCheckedAgainAndSmallDifferencesDoNotCount() {
        ms = { mapOf("s1" to 700L, "s2" to 90L, "s3" to 20L, "s4" to 350L)[it] ?: 60L }
        run(8, youtube)
        assertEquals(
            mapOf("s1" to Verdict.PASSED, "s2" to Verdict.WORKS, "s3" to Verdict.WORKS, "s4" to Verdict.PASSED, "s5" to Verdict.WORKS, "s6" to Verdict.WORKS, "s7" to Verdict.WORKS, "s8" to Verdict.PASSED),
            verdicts(),
        )
        assertEquals("three rounds at every target", 6, asked.count { it.second == "s2" })
        assertTrue("the other names of the video servers are used too", asked.any { it.third == video[1] })
        val last = progress.last()
        assertEquals("youtube" to (8 to 8), last.service to (last.done to last.total))
        assertEquals("the best ones are being checked again", true, last.confirming)
        assertEquals("какое имя проверялось последним", "youtubei.googleapis.com", last.name)
        assertEquals("чем кончилась прошлая попытка", "ok", last.outcome)
        assertEquals("сколько стратегий ответило", 8, last.answered)
        val first = progress.first()
        assertEquals("youtube" to (0 to 8), first.service to (first.done to first.total))
        assertEquals(false, first.confirming)
        assertEquals("до первой попытки имени ещё нет", null, first.name)
    }

    @Test
    fun keepsTheConfiguredClientHellosPerNameAndWindowAndTwentyMinutesPerRun() {
        run(30, youtube)
        val settings = LabSettings.DEFAULTS
        asked.groupBy { it.third }.forEach { (host, own) ->
            own.map { it.first }.windowed(settings.windowLimit + 1).forEach { times ->
                assertTrue("$host: ${times.last() - times.first()} ms", times.last() - times.first() >= settings.windowMs)
            }
        }
        assertTrue("$clock ms", clock < 10 * 60_000L)

        val many = (1..12).map { CheckService("service$it", listOf(listOf("host$it.example"))) }
        clock = 0
        answer = { strategy, _ -> if (strategy == "s1") Outcome.OK else Outcome.SILENT }
        assertEquals(CheckState.TIME, run(30, *many.toTypedArray()))
        assertTrue("$clock ms", clock <= CheckRun.MAX_RUN_MS + 5_000)
        assertTrue("finished services keep their results", results.keys.containsAll(listOf("service1", "service2")))
    }

    @Test
    fun deadServerNameIsNotAVerdictAndAnotherNameTakesOver() {
        answer = { strategy, host -> if (host == video[0]) Outcome.NO_TCP else if (strategy == "s2") Outcome.SILENT else Outcome.OK }
        run(3, youtube)
        assertEquals(mapOf("s1" to Verdict.WORKS, "s2" to Verdict.FAILS, "s3" to Verdict.WORKS), verdicts())
        assertEquals("B4 (INV11.20): every candidate asks the dead name once, confirm round 2 too", 5, asked.count { it.third == video[0] })

        answer = { _, _ -> Outcome.DNS }
        val state = run(3, youtube)
        assertEquals(setOf(Verdict.UNCLEAR), verdicts().values.toSet())
        assertEquals("nothing answered: the run must not call itself finished", CheckState.NO_ADDRESS, state)
    }

    /**
     * CT-I07-6.2 pin, superseded by CT-I07-7.1 (B4): an engine refusal no longer removes the name —
     * every candidate asks it once (cursor), the takeover to video[1] is per-strategy now.
     */
    @Test
    fun anEngineRefusalTakesOverToAnotherNameLikeNoTcpDoes() {
        answer = { strategy, host ->
            if (host == video[0]) Outcome.ENGINE_REFUSED else if (strategy == "s2") Outcome.SILENT else Outcome.OK
        }
        run(3, youtube)
        assertEquals(mapOf("s1" to Verdict.WORKS, "s2" to Verdict.FAILS, "s3" to Verdict.WORKS), verdicts())
        assertEquals("B4: the refused name is asked by every candidate, confirm round 2 too", 5, asked.count { it.third == video[0] })
    }

    /**
     * CT-I07-7.1 (INV11.20, B4/P6): the P6 pair in one run — s1's engine refuses video[0], s2 comes
     * through on the very same name. The refusal must not take the name away from the others.
     */
    @Test
    fun anEngineRefusalDoesNotTakeTheNameAwayFromTheNextStrategies() {
        answer = { strategy, host ->
            when {
                host == video[0] && strategy == "s1" -> Outcome.ENGINE_REFUSED
                host == API -> if (strategy == "s3") Outcome.HELLO_LOST else Outcome.OK
                else -> Outcome.OK
            }
        }
        run(3, youtube)
        assertTrue("s2 was asked at the refused name itself", asked.any { it.second == "s2" && it.third == video[0] })
        assertEquals(
            mapOf("s1" to Verdict.WORKS, "s2" to Verdict.WORKS, "s3" to Verdict.FAILS),
            verdicts(),
        )
    }

    /**
     * CT-I07-7.2 (INV11.15/11.20, B4): NO_TCP does not take the name away either — every candidate
     * asks it once and moves on; DNS still removes it for everybody. A run where nobody answered
     * anywhere is still NO_ADDRESS (INV11.19).
     */
    @Test
    fun noTcpDoesNotTakeTheNameAwayButDnsDoes() {
        answer = { strategy, host ->
            when {
                host == video[0] -> Outcome.NO_TCP
                strategy == "s2" -> Outcome.SILENT
                else -> Outcome.OK
            }
        }
        run(3, youtube)
        assertEquals(mapOf("s1" to Verdict.WORKS, "s2" to Verdict.FAILS, "s3" to Verdict.WORKS), verdicts())
        assertTrue("every candidate was asked at the dead name", asked.count { it.third == video[0] } >= 3)

        val video0Before = asked.count { it.third == video[0] }
        answer = { _, _ -> Outcome.DNS }
        assertEquals(CheckState.NO_ADDRESS, run(3, youtube))
        assertEquals("a DNS name is asked once, then removed for all", 1, asked.count { it.third == video[0] } - video0Before)
    }

    /**
     * The owner's own log of 2026-12-24 (connections (8).txt): three `no-tcp` in a row, the run ended
     * in 14 seconds with one strategy of 26 looked at, and the app said «Проверка закончена». He took
     * it for a defect and reinstalled the app. A run that has found out nothing must say so.
     */
    /**
     * CT-I07-5.1 (INV11.18, B2/P5): the primary target is dead (both names NO_TCP), the API is alive.
     * The funnel must go on to the API — but WORKS needs every target (INV11.6), so the ceiling is PASSED.
     * Owner's log, field case: all 26 «неясно» with 5 attempts while another service worked.
     */
    @Test
    fun deadPrimaryTargetStillAsksTheNextOnesButNoWorksWithoutIt() {
        answer = { strategy, host ->
            when {
                host == API -> if (strategy == "s2") Outcome.HELLO_LOST else Outcome.OK
                else -> Outcome.NO_TCP
            }
        }
        val state = run(3, youtube)
        assertEquals(CheckState.DONE, state)
        assertEquals(
            mapOf("s1" to Verdict.PASSED, "s2" to Verdict.FAILS, "s3" to Verdict.PASSED),
            verdicts(),
        )
        assertTrue("the live target was asked", asked.count { it.third == API } > 0)
    }

    /** CT-I07-5.2 (INV11.19): no target stayed alive — NO_ADDRESS; targets answered, nobody passed — NO_ANSWER. */
    @Test
    fun aRunWhereNoTargetStayedAliveIsNoAddressNotNoAnswer() {
        answer = { _, _ -> Outcome.NO_TCP }
        assertEquals(CheckState.NO_ADDRESS, run(3, youtube))
        assertTrue("nothing is invented", results.getValue("youtube").all { it.verdict == Verdict.UNCLEAR })

        answer = { _, _ -> Outcome.SILENT }
        assertEquals(CheckState.NO_ANSWER, run(3, youtube))
    }

    @Test
    fun aRunWhoseAddressesNeverAnsweredSaysNoAddress() {
        answer = { _, _ -> Outcome.NO_TCP }
        assertEquals(CheckState.NO_ADDRESS, run(3, youtube))
        assertTrue("and no verdict is invented for anybody", results.getValue("youtube").all { it.verdict == Verdict.UNCLEAR })
    }

    /** One real verdict is enough to call the run finished: it is not about how many, but about any. */
    @Test
    fun oneStrategyThatAnsweredIsAlreadySomethingLearned() {
        answer = { strategy, _ -> if (strategy == "s1") Outcome.OK else Outcome.HELLO_LOST }
        assertEquals(CheckState.DONE, run(3, youtube))
        assertEquals(Verdict.WORKS, verdicts().getValue("s1"))
    }

    @Test
    fun withoutAJournalTheRunAsksWhereTheVideoIs() {
        find = { if (it == "s3") video else emptyList() }
        run(4, CheckService("youtube", listOf(emptyList(), listOf(API))))
        assertEquals("until the first strategy that opens the way", listOf("s1", "s2", "s3"), asked.filter { it.third == CheckService.FINDER }.map { it.second })
        assertEquals(setOf(Verdict.WORKS), verdicts().values.toSet())
    }

    /**
     * CT-I07-10.1 (INV11.21, B8/P7): every discovered name died in this run — FINDER is asked once
     * more, the fresh names take part in this same run, and the repeat happens at most once.
     */
    @Test
    fun foundIsAskedOnceMoreWhenEveryDiscoveredNameDies() {
        val stale = listOf("rr-stale-1.googlevideo.com", "rr-stale-2.googlevideo.com")
        val fresh = listOf("rr-fresh-1.googlevideo.com", "rr-fresh-2.googlevideo.com")
        var s1Calls = 0
        find = { strategy -> if (strategy == "s1") if (++s1Calls == 1) stale else fresh else emptyList() }
        answer = { strategy, host ->
            when {
                host in stale -> Outcome.NO_TCP
                host in fresh && strategy == "s1" -> Outcome.OK
                host in fresh -> Outcome.HELLO_LOST
                else -> Outcome.OK
            }
        }
        assertEquals(CheckState.DONE, run(3, CheckService("youtube", listOf(emptyList()))))
        assertEquals(
            "FINDER asked s1 once, then once more after the stale names died",
            2, asked.count { it.third == CheckService.FINDER && it.second == "s1" },
        )
        assertTrue("the fresh names took part in this run", asked.any { it.third in fresh })
        assertEquals(Verdict.WORKS, verdicts().getValue("s1"))
    }

    @Test
    fun foundIsNotRefreshedTwiceInOneRun() {
        val dead = listOf("rr-dead.googlevideo.com")
        find = { strategy -> if (strategy == "s1") dead else emptyList() }
        answer = { _, host -> if (host in dead) Outcome.NO_TCP else Outcome.OK }
        assertEquals(CheckState.NO_ADDRESS, run(3, CheckService("youtube", listOf(emptyList()))))
        assertEquals(
            "one initial ask and one refresh, never a second",
            2, asked.count { it.third == CheckService.FINDER && it.second == "s1" },
        )
        assertEquals(setOf(Verdict.UNCLEAR), verdicts().values.toSet())
    }

    /**
     * CT-I07-10.1 (INV11.21, B8, owner preset_too): preset googlevideo-shaped names — the journal
     * snapshot of the video target in production — are refreshed too when they all die.
     */
    @Test
    fun presetVideoNamesAreRefreshedWhenTheyAllDie() {
        val journal = listOf("rr1---sn-dead.googlevideo.com")
        val fresh = listOf("rr1---sn-fresh.googlevideo.com")
        find = { strategy -> if (strategy == "s1") fresh else emptyList() }
        answer = { strategy, host ->
            when {
                host in journal -> Outcome.NO_TCP
                host in fresh && strategy == "s1" -> Outcome.OK
                host in fresh -> Outcome.HELLO_LOST
                else -> Outcome.OK
            }
        }
        assertEquals(CheckState.DONE, run(3, CheckService("youtube", listOf(journal))))
        assertEquals(
            "FINDER asked once, for the refresh; the preset names were not asked for first",
            1, asked.count { it.third == CheckService.FINDER && it.second == "s1" },
        )
        assertEquals(Verdict.WORKS, verdicts().getValue("s1"))
    }

    @Test
    fun presetNamesOfAnotherKindAreNeverReplacedByFinderNames() {
        val site = listOf("www.instagram.com")
        find = { strategy -> if (strategy == "s1") listOf("rr1---sn-fresh.googlevideo.com") else emptyList() }
        answer = { _, host -> if (host in site) Outcome.NO_TCP else Outcome.OK }
        assertEquals(CheckState.NO_ADDRESS, run(3, CheckService("instagram", listOf(site))))
        assertTrue("FINDER was never asked for this target", asked.none { it.third == CheckService.FINDER })
    }

    /**
     * CT-I07-11.1 as superseded by CT-I07-20.2 (INV11.22, A1-1): GOOGLE_SILENT/strikes are retired.
     * An INCONCLUSIVE control before anything was measured stops the run as INCONCLUSIVE — the
     * control cannot prove "no internet" (or "Google is silent") and must not claim either.
     * This is the TEST-I07-20.2 selector; the TEST-I07-11.1 row now points here (same site).
     */
    @Test
    fun inconclusiveControlStopsRunOnlyBeforeAnythingWasMeasured() {
        controls += Probe.INCONCLUSIVE
        assertEquals(CheckState.INCONCLUSIVE, run(3, youtube))
        assertEquals("nothing was asked without a proven network", 0, asked.size)
        assertTrue(results.isEmpty())
    }

    @Test
    fun inconclusiveAfterMeasuredServiceDoesNotStopTheRun() {
        // CT-I07-20.2 (INV11.22, A1-1): ONLINE, INCONCLUSIVE after youtube was measured, ONLINE —
        // the run finishes and both services keep their verdicts.
        controls += listOf(Probe.ONLINE, Probe.INCONCLUSIVE, Probe.ONLINE)
        val insta = CheckService("instagram", listOf(listOf("www.instagram.com")))
        assertEquals(CheckState.DONE, run(3, youtube, insta))
        assertEquals(setOf("youtube", "instagram"), results.keys)
    }

    /**
     * CT-I07-13.2 (INV11.23, B14): a pair that keeps answering with blame is asked up to the
     * configured attempts - the last answer counts - on every target, not only after the first.
     */
    @Test
    fun aPairIsAskedUpToTheConfiguredAttempts() {
        answer = { _, _ -> Outcome.HELLO_LOST }
        pairAttempts = 1
        run(1, youtube)
        assertEquals("one ask of the pair", 1, asked.count { it.third == video[0] })
        asked.clear()
        pairAttempts = 3
        run(1, youtube)
        assertEquals("three asks of a pair that keeps blaming", 3, asked.count { it.third == video[0] })
    }

    @Test
    fun anotherNetworkOrTheStopButtonEndsTheRunWithoutVerdicts() {
        answer = { strategy, _ ->
            if (strategy == "s2") net = "wifi/2"
            Outcome.OK
        }
        assertEquals(CheckState.NETWORK, run(5, youtube))
        assertEquals(2, asked.size)
        net = "cellular/1"
        answer = { _, _ -> Outcome.OK }
        stopAfter = 5
        assertEquals(CheckState.STOPPED, run(5, youtube))
        assertEquals(5, asked.size)
        assertEquals(emptyMap<String, List<CheckResult>>(), results)
    }

    @Test
    fun anEngineThatDoesNotStartIsNotAVerdictOnTheStrategy() {
        answer = { strategy, _ -> if (strategy == "s1") null else Outcome.OK }
        run(3, youtube)
        assertEquals(mapOf("s1" to Verdict.UNCLEAR, "s2" to Verdict.WORKS, "s3" to Verdict.WORKS), verdicts())
    }

    /**
     * CT-I09-2 / INV11: на каждом шаге прогон говорит, к какому имени он обратился, чем это кончилось и
     * сколько раз подряд имя не ответило. INV11.11: счётчик отказов — наблюдение, он ни на что не влияет.
     */
    private val threeNames = CheckService("youtube", listOf(listOf("rr1---sn-a.googlevideo.com", "rr2---sn-a.googlevideo.com", "rr3---sn-a.googlevideo.com")))

    @Test
    fun everyStepSaysWhichNameWasAskedAndHowItEnded() {
        answer = { _, _ -> Outcome.NO_TCP }
        run(3, threeNames)
        val named = progress.last { it.name != null }
        assertEquals("no-tcp", named.outcome)
        assertTrue("имя названо: ${named.name}", named.name.orEmpty().startsWith("rr"))
        assertEquals("B4: отказы подряд посчитаны по курсору каждого кандидата (3×3)", 9, named.noTcp)
        assertEquals("никто не ответил", 0, named.answered)
    }

    @Test
    fun oneAnswerClearsTheCountOfRefusalsInARow() {
        var count = 0
        answer = { _, _ -> if (count++ == 0) Outcome.NO_TCP else Outcome.OK }
        run(3, threeNames)
        assertTrue("после отказа счётчик вырос: $progress", progress.any { it.noTcp == 1 })
        assertTrue("после ответа счётчик обнулился: $progress", progress.any { it.outcome == "ok" && it.noTcp == 0 })
    }

    /**
     * INV10 и INV13.7 (E509): если проверять было нечего, прогон не смеет говорить «ни один сервер не
     * ответил». Владелец видел именно эту надпись и решил, что сломалась сеть, хотя не было задано
     * ни одного вопроса.
     */
    @Test
    fun aRunThatHadNothingToAskDoesNotBlameTheNetwork() {
        val oneService = CheckService("youtube", listOf(listOf("rr1---sn-a.googlevideo.com")))
        assertEquals(
            "движок не принял ни одной строки списка",
            CheckState.NOTHING_TO_CHECK,
            run(0, oneService),
        )
        assertEquals("не было задано ни одного вопроса", 0, asked.size)

        assertEquals(
            "ни одного сервиса для проверки",
            CheckState.NOTHING_TO_CHECK,
            run(2),
        )
        assertEquals(0, asked.size)
    }

    /** Настоящий молчащий сервер — это NO_ADDRESS (адреса не отвечают, INV11.19), а не «нечего проверять». */
    @Test
    fun aServerThatReallySaysNothingIsNoAddressNotNothingToCheck() {
        answer = { _, _ -> Outcome.NO_TCP }
        assertEquals(CheckState.NO_ADDRESS, run(2, threeNames))
        assertTrue("вопросы задавались", asked.isNotEmpty())
    }

    private companion object {
        const val API = "youtubei.googleapis.com"
    }
    /**
     * CT-I07-16.1 (INV11.3, adversarial CZ-15), extended by CT-I07-20.2 (INV11.22, A1-1): the
     * service measured while the before-control passed is kept — and since A1-1 a dead
     * after-control does not stop the run at all (INCONCLUSIVE with learned=true continues).
     */
    @Test
    fun measuredServiceSurvivesTheControlThatStopsTheRun() {
        controls += listOf(Probe.ONLINE, Probe.INCONCLUSIVE)
        assertEquals(CheckState.DONE, run(3, youtube))
        assertEquals(
            mapOf("s1" to Verdict.WORKS, "s2" to Verdict.WORKS, "s3" to Verdict.WORKS),
            verdicts(),
        )
    }


    /**
     * CT-I07-21.1 (INV11.27, A1-2): a direct answer at the primary name skips the funnel — no
     * strategy is asked, the service is recorded UNCLEAR with the direct fact, and the run
     * counts it as measured (DONE, not NO_ANSWER).
     */
    @Test
    fun directOkSkipsTheFunnelAndRecordsTheDirectFact() {
        directAnswers += true
        assertEquals(CheckState.DONE, run(3, youtube))
        assertEquals("the funnel was not asked", 0, asked.size)
        assertEquals(1, directCalls)
        assertEquals(
            mapOf("s1" to Verdict.UNCLEAR, "s2" to Verdict.UNCLEAR, "s3" to Verdict.UNCLEAR),
            verdicts(),
        )
        assertEquals(true, directFlags["youtube"])
    }

    @Test
    fun directFailureRunsTheFunnelAsBefore() {
        directAnswers += false
        assertEquals(CheckState.DONE, run(3, youtube))
        assertTrue("the funnel was asked", asked.isNotEmpty())
        assertEquals(false, directFlags["youtube"])
        assertEquals(Verdict.WORKS, verdicts().getValue("s1"))
    }

    @Test
    fun noPrimaryNameMeansNoDirectProbe() {
        val nameless = CheckService("nameless", listOf(emptyList()))
        assertEquals(CheckState.NO_ADDRESS, run(2, nameless))
        assertEquals(0, directCalls)
        assertEquals(false, directFlags["nameless"])
    }

}
