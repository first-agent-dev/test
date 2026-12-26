package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CheckReport
import io.github.firstagentdev.byezapret.CheckedService
import io.github.firstagentdev.byezapret.CheckStart
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.CheckStatus
import io.github.firstagentdev.byezapret.LabReport
import io.github.firstagentdev.byezapret.StrategyCheck
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Verdict
import io.github.firstagentdev.byezapret.strategyHashOf
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I09-3 / INV11: отчёт о проверке, который владелец может посмотреть и отправить. Владелец, 2026-12-25:
 * «сделать возможность экспорта отчёта о проверке, его просмотра».
 *
 * Проверяется не только наличие строк, но и то, чего в отчёте быть не должно: INV11.11 запрещает
 * приговаривать имя сервера, INV13.7 запрещает говорить «ни одна стратегия не прошла», когда ни одну
 * не пробовали.
 */
class LabReportTest {
    private val zone = ZoneId.of("UTC")
    private val start = 1_790_000_000_000L
    private val now = start + 165_000L
    private val youtube = StrategyPoolEntry("pool-33", "Тридцать три", "-r3 -s1", "test")

    private fun status(state: CheckState = CheckState.DONE) =
        CheckStatus("cellular", state, start + 160_000, progress = null, trying = null)

    private fun report(
        state: CheckState = CheckState.DONE,
        checks: List<StrategyCheck> = emptyList(),
        starts: Map<String, CheckStart> = mapOf("cellular" to CheckStart(start, useful = true)),
    ) = CheckReport(status(state), checks, starts)

    private fun journal(vararg records: String) = records.toList()

    /** Одна запись журнала лаборатории: [attempts] — пары «адрес, исход». */
    private fun record(host: String, at: Long, vararg attempts: Pair<String, String>): String {
        val tried = attempts.joinToString(",") { (ip, outcome) -> """{"strategy":"pool-33","ip":"$ip","outcome":"$outcome","ms":40}""" }
        val time = Instant.ofEpochMilli(at).atZone(zone).toInstant().toString()
        return """{"net":"cellular","service":"youtube","host":"$host","proto":"tcp","hello":1547,"attempts":[$tried],"origin":"lab","time":"$time"}"""
    }

    private fun text(
        report: CheckReport = report(),
        journal: List<String> = emptyList(),
        entries: List<StrategyPoolEntry> = listOf(youtube),
    ) = LabReport.of(report, entries, journal, now, zone)!!

    @Test
    fun beforeAnyCheckThereIsNoReport() {
        assertNull(LabReport.of(CheckReport(null, emptyList()), listOf(youtube), emptyList(), now, zone))
    }

    @Test
    fun theReportSaysWhenWhereHowLongAndHowItEnded() {
        val text = text()
        assertTrue(text, "Сеть: LTE" in text)
        assertTrue(text, "Начата: 2026-09-21 14:13:20" in text)
        assertTrue(text, "Длилась: 2 мин 40 с" in text)
        assertTrue(text, "Итог: проверка закончена" in text)
    }

    /** INV13.7: пустой результат — это «проверить не удалось», а не «стратегии не помогли». */
    @Test
    fun anEmptyResultIsNeverCalledAFailureOfEveryStrategy() {
        val unclear = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.UNCLEAR, null, start)
        val text = text(report = report(checks = listOf(unclear)))
        assertTrue(text, "проверить не удалось: ни одна стратегия не дошла до сервиса. Это не приговор стратегиям." in text)
        assertTrue("отчёт не смеет обвинять стратегии: $text", "Ни одна стратегия не прошла" !in text)
    }

    @Test
    fun whatWasFoundIsToldByTheNumbersOfTheMainList() {
        val works = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 44, start)
        val text = text(report = report(checks = listOf(works)))
        assertTrue(text, "Результаты" in text)
        assertTrue(text, "YouTube, LTE" in text)
        assertTrue(text, "работают, с них начнёт «Следующая»: #1 (44 мс)" in text)
    }

    @Test
    fun theReportCountsWhatTheCheckSawAtEveryName() {
        val text = text(
            journal = journal(
                record("redirector.googlevideo.com", start + 1_000, "64.233.164.198" to "ok"),
                record("redirector.googlevideo.com", start + 5_000, "64.233.164.198" to "no-tcp"),
                record("redirector.googlevideo.com", start + 9_000, "64.233.164.198" to "no-tcp"),
            ),
        )
        assertTrue(text, "Что видела проверка" in text)
        assertTrue(text, "попыток 3, адресов 1: 64.233.164.198" in text)
        assertTrue(text, "соединение по TCP не установилось — 2" in text)
        assertTrue(text, "ответ получен — 1" in text)
    }

    /** INV11.11: имя, которое ни разу не ответило, остаётся в списке. Про него сказано «не ответило», а не «не работает». */
    @Test
    fun aNameThatNeverAnsweredIsAnObservationAndNeverASentence() {
        val text = text(
            journal = journal(
                record("rr1---vimpelcom-vog2.googlevideo.com", start + 1_000, "128.75.236.172" to "no-tcp"),
                record("rr1---vimpelcom-vog2.googlevideo.com", start + 40_000, "128.75.236.172" to "no-tcp"),
                record("rr1---vimpelcom-vog2.googlevideo.com", start + 80_000, "128.75.236.172" to "no-tcp"),
            ),
        )
        assertTrue(text, "Наблюдения" in text)
        assertTrue(text, "ни разу не ответил по TCP за 3 попытки" in text)
        assertTrue(text, "Имя остаётся в списке: это наблюдение, а не приговор." in text)
        for (verdict in listOf("не работает", "выключ", "удалить", "исключ")) {
            assertTrue("отчёт не смеет приговаривать имя («$verdict»): $text", verdict !in text.lowercase())
        }
    }

    /**
     * CT-I07-9.1 (INV11.5, B6/D4): lawful density inside the 10-per-5s window is not reported as an
     * accusation — the per-minute observation measured with different clocks and blamed lawful
     * behavior in every report. The attempts stay visible as facts.
     */
    @Test
    fun legalDensityIsNotReportedAsAnAccusation() {
        val dense = (0 until 9).map { record("youtubei.googleapis.com", start + it * 400L, "172.217.118.4" to "ok") }.toTypedArray()
        val text = text(journal = journal(*dense))
        assertTrue(text, "раз за 60 секунд" !in text)
        assertTrue(text, "попыток 9" in text)
    }

    /**
     * B13 (R5): the foreign field report shape (note P2) — status network cellular, Wi-Fi results
     * stored alongside, a run that learned nothing. Shown: only cellular, no invented verdicts,
     * the other network named in one line.
     */
    @Test
    fun aForeignFieldReportShapeIsShownWithoutMixingOrInventing() {
        val wifiWorks = StrategyCheck("wifi", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 44, start)
        val cellularUnclear = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.UNCLEAR, null, start)
        val text = text(report = report(state = CheckState.NO_ANSWER, checks = listOf(wifiWorks, cellularUnclear)))
        assertTrue(text, "Итог: проверить не удалось: ни один сервер не ответил" in text)
        assertTrue(text, "YouTube, Wi-Fi" !in text)
        assertTrue(text, "Есть результаты в других сетях: Wi-Fi" in text)
        assertTrue(text, "неясно: 1" in text)
    }

    @Test
    fun anotherNetworkAndAnEarlierRunAreNotMixedIn() {
        val other = """{"net":"wifi","service":"youtube","host":"redirector.googlevideo.com","attempts":[{"strategy":"pool-33","ip":"1.1.1.1","outcome":"no-tcp","ms":1}],"origin":"lab","time":"${Instant.ofEpochMilli(start + 1_000).atZone(zone)}"}"""
        val old = record("rr1---old.googlevideo.com", start - 5_000_000, "2.2.2.2" to "no-tcp")
        val text = text(journal = journal(other, old))
        assertTrue(text, "Что видела проверка" !in text)
    }

    /** CT-I07-11.1 (INV11.22, B7/P11): Google-silent is told apart from no internet in the report too. */
    @Test
    fun googleSilentIsToldApartFromNoInternet() {
        val text = text(report = report(state = CheckState.GOOGLE_SILENT))
        assertTrue(text, "Google не отвечает" in text)
        assertTrue(text, "не было интернета" !in text)
    }

    @Test
    fun aDamagedLineOfTheJournalIsSkippedAndNotFatal() {
        val text = text(journal = journal("не json вовсе", record("youtubei.googleapis.com", start + 2_000, "172.217.118.4" to "ok")))
        assertTrue(text, "попыток 1" in text)
    }

    /**
     * CT-I07-5.3 (INV13.9, владелец 2026-12-25): вывод по группам. Универсальная — только WORKS во всех
     * сервисах ЭТОЙ сети; WORKS чужой сети универсальную не создаёт и не отменяет.
     */
    @Test
    fun theConclusionNamesAUniversalStrategyOnlyWhenItWorksForEveryServiceOfThisNetwork() {
        val other = StrategyPoolEntry("pool-34", "Тридцать четыре", "-r4 -s1", "test")
        fun check(network: String, service: String, line: String, verdict: Verdict) = StrategyCheck(
            network, service, if (line == "-r3 -s1") "pool-33" else "pool-34", strategyHashOf(line), verdict, 40, start,
        )
        val checks = listOf(
            check("cellular", "youtube", "-r3 -s1", Verdict.WORKS),
            check("cellular", "youtube", "-r4 -s1", Verdict.FAILS),
            check("cellular", "instagram", "-r3 -s1", Verdict.WORKS),
            check("cellular", "instagram", "-r4 -s1", Verdict.WORKS),
            check("wifi", "youtube", "-r4 -s1", Verdict.WORKS),
        )
        val text = text(report = report(checks = checks), entries = listOf(youtube, other))
        assertTrue(text, "Вывод" in text)
        assertTrue(text, "Универсальная стратегия: #1" in text)
        assertTrue(text, "Универсальная стратегия: #2" !in text)

        val noUniversal = listOf(
            check("cellular", "youtube", "-r3 -s1", Verdict.WORKS),
            check("cellular", "instagram", "-r4 -s1", Verdict.WORKS),
        )
        assertTrue(
            "Универсальной стратегии нет" in
                text(report = report(checks = noUniversal), entries = listOf(youtube, other)),
        )

        val nothingWorks = listOf(check("cellular", "youtube", "-r3 -s1", Verdict.UNCLEAR))
        val silent = text(report = report(checks = nothingWorks), entries = listOf(youtube, other))
        assertTrue(silent, "Универсальная" !in silent && "Универсальной" !in silent)
    }

    /**
     * CT-I07-14.2 (INV13.12, review F2): no universal conclusion is drawn from results whose headline
     * already calls them unreliable - even when an earlier service was kept with a real WORKS.
     */
    @Test
    fun conclusionIsNotDrawnFromUnreliableResults() {
        val works = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 40, start)
        for (state in listOf(CheckState.NO_CONTROL, CheckState.GOOGLE_SILENT, CheckState.OTHER_VPN, CheckState.INCONCLUSIVE)) {
            val text = text(report = report(state = state, checks = listOf(works)), entries = listOf(youtube))
            assertTrue("$state must not claim a universal strategy", "Универсальная" !in text && "Универсальной" !in text)
        }
        val done = text(report = report(state = CheckState.DONE, checks = listOf(works)), entries = listOf(youtube))
        assertTrue(done, "Универсальная стратегия: #1" in done)
    }

    /** CT-I07-5.2 (INV11.19): мёртвые адреса названы её исходом, а не «ни один сервер не ответил». */
    @Test
    fun aRunWhoseAddressesNeverAnsweredSaysExactlyThat() {
        val text = text(report = report(state = CheckState.NO_ADDRESS))
        assertTrue(text, "Итог: проверить не удалось: адреса не отвечают" in text)
    }

    /**
     * CT-I07-6.3 (INV10.11, B3/P4): «движок отказал (код N)» — отдельно от «TCP не установилось»;
     * старые записи `no-tcp` рендерятся прежними словами. Имя с одними отказами движка —
     * наблюдение, не приговор.
     */
    @Test
    fun engineRefusalsAreShownApartFromNoTcpWithTheirCode() {
        fun refused(host: String, code: Int, at: Long): String {
            val time = Instant.ofEpochMilli(at).atZone(zone).toInstant().toString()
            return """{"net":"cellular","service":"youtube","host":"$host","proto":"tcp","hello":1547,"attempts":[{"strategy":"pool-33","ip":"128.75.236.172","outcome":"engine-refused","engine_code":$code,"ms":40}],"origin":"lab","time":"$time"}"""
        }
        val text = text(
            journal = journal(
                record("rr1---sn-a.googlevideo.com", start + 1_000, "128.75.236.172" to "no-tcp"),
                refused("rr1---sn-a.googlevideo.com", 5, start + 2_000),
                refused("rr1---sn-a.googlevideo.com", 5, start + 3_000),
                refused("rr1---sn-a.googlevideo.com", 3, start + 4_000),
                refused("rr9---sn-z.googlevideo.com", 5, start + 5_000),
                refused("rr9---sn-z.googlevideo.com", 5, start + 6_000),
            ),
        )
        assertTrue(text, "движок отказал (код 5) — 2" in text)
        assertTrue(text, "движок отказал (код 3) — 1" in text)
        assertTrue(text, "соединение по TCP не установилось — 1" in text)
        assertTrue(text, "rr9---sn-z.googlevideo.com: все попытки закончились отказом движка" in text)
    }

    /**
     * CT-I07-8.1 (INV13.10, B5/P2): «Результаты» — только сеть статуса; чужие сети не подмешиваются
     * под шапку одной, но одной строкой называются. Без статуса показывается всё.
     */
    @Test
    fun resultsOfOtherNetworksAreNotMixedInButAreNamed() {
        val other = StrategyPoolEntry("pool-34", "Тридцать четыре", "-r4 -s1", "test")
        fun check(network: String, service: String, line: String, id: String) =
            StrategyCheck(network, service, id, strategyHashOf(line), Verdict.WORKS, 40, start)
        val checks = listOf(
            check("cellular", "youtube", "-r3 -s1", "pool-33"),
            check("wifi", "youtube", "-r3 -s1", "pool-33"),
            check("wifi", "instagram", "-r4 -s1", "pool-34"),
        )
        val entries = listOf(youtube, other)
        val text = text(report = report(checks = checks), entries = entries)
        assertTrue(text, "YouTube, LTE" in text)
        assertTrue(text, "YouTube, Wi-Fi" !in text && "Instagram, Wi-Fi" !in text)
        assertTrue(text, "Есть результаты в других сетях: Wi-Fi" in text)

        // Only other-network results exist: no results block, but the pointer line stays honest.
        val wifiOnly = text(report = report(checks = checks.drop(1)), entries = entries)
        assertTrue(wifiOnly, "работают, с них начнёт" !in wifiOnly)
        assertTrue(wifiOnly, "Есть результаты в других сетях: Wi-Fi" in wifiOnly)

        // No status — nothing was promised about one network, so everything is shown.
        val noStatus = LabReport.of(CheckReport(null, checks), entries, emptyList(), now, zone)!!
        assertTrue(noStatus, "YouTube, Wi-Fi" in noStatus)
        assertTrue(noStatus, "Есть результаты в других сетях" !in noStatus)
    }

    /** E509: отчёт тоже не смеет говорить «серверы не ответили», когда вопросов не было. */
    @Test
    fun aReportOfARunThatHadNothingToAskSaysExactlyThat() {
        val text = text(report = report(state = CheckState.NOTHING_TO_CHECK, checks = emptyList()))
        assertTrue(text, "Итог: проверять было нечего" in text)
        assertTrue(text, "ни один сервер не ответил" !in text)

        val broken = text(report = report(state = CheckState.BROKEN, checks = emptyList()))
        assertTrue(broken, "Итог: проверка сорвалась" in broken)
    }

    @Test
    fun theReportIsAFileTheUserCanSend() {
        assertEquals("check-report.txt", LabReport.SHARE_FILE_NAME)
    }
    /**
     * CT-I07-16.2 (INV13.14, adversarial CZ-15): with services measured before the internet died,
     * the headline says what was measured and what was not checked — it must not declare every
     * kept result unreliable. With nothing measured the old blunt headline stays.
     */
    @Test
    fun noControlHeadlineKeepsMeasuredServicesHonest() {
        val works = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 40, start)
        val measured = text(report = report(state = CheckState.NO_CONTROL, checks = listOf(works)), entries = listOf(youtube))
        assertTrue(measured, "измеренные" in measured)
        assertTrue(measured, "не проверены" in measured)
        assertTrue(measured, "недостоверны" !in measured)

        val empty = text(report = report(state = CheckState.NO_CONTROL), entries = listOf(youtube))
        assertTrue(empty, "не было интернета, результаты недостоверны" in empty)
    }

    /**
     * CT-I07-17.2 (INV13.15, adversarial CZ-16): when every shown service predates this run, the
     * tables are a previous run's — the report must say so instead of wearing this run's header.
     */
    @Test
    fun previousRunTablesAreNamedAsPrevious() {
        val old = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 40, start - 60_000)
        val previous = text(report = report(state = CheckState.NO_CONTROL, checks = listOf(old)), entries = listOf(youtube))
        assertTrue(previous, "предыдущих запусков" in previous)
        assertTrue(previous, "текущий запуск ничего не измерил" in previous)

        val fresh = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 40, start)
        val current = text(report = report(state = CheckState.NO_CONTROL, checks = listOf(fresh)), entries = listOf(youtube))
        assertTrue(current, "предыдущих запусков" !in current)
    }

    /**
     * CT-I07-18.1 (INV13.9, CZ-13-A): the word "universal" needs every shown service measured
     * in this network's latest run; a service measured only by an earlier run downgrades the
     * conclusion to "works in all checked services".
     */
    @Test
    fun universalWordOnlyWhenEveryShownServiceWasMeasuredInThisRun() {
        val other = StrategyPoolEntry("pool-34", "Тридцать четыре", "-r4 -s1", "test")
        fun check(service: String, line: String, verdict: Verdict, at: Long) = StrategyCheck(
            "cellular", service, if (line == "-r3 -s1") "pool-33" else "pool-34", strategyHashOf(line), verdict, 40, at,
        )
        val entries = listOf(youtube, other)

        // instagram was measured only by the previous run: coverage is partial.
        val staleInstagram = text(
            report = report(checks = listOf(
                check("youtube", "-r3 -s1", Verdict.WORKS, start),
                check("instagram", "-r3 -s1", Verdict.WORKS, start - 60_000),
            )),
            entries = entries,
        )
        assertTrue(staleInstagram, "во всех проверенных сервисах: #1" in staleInstagram)
        assertTrue(staleInstagram, "Универсальная стратегия:" !in staleInstagram)

        // Every shown service measured in this run: the word is earned.
        val freshBoth = text(
            report = report(checks = listOf(
                check("youtube", "-r3 -s1", Verdict.WORKS, start),
                check("instagram", "-r3 -s1", Verdict.WORKS, start),
            )),
            entries = entries,
        )
        assertTrue(freshBoth, "Универсальная стратегия: #1" in freshBoth)

        // Partial coverage and no common strategy: the strong "нет" is not earned either.
        val staleNoCommon = text(
            report = report(checks = listOf(
                check("youtube", "-r3 -s1", Verdict.WORKS, start),
                check("instagram", "-r4 -s1", Verdict.WORKS, start - 60_000),
            )),
            entries = entries,
        )
        assertTrue(staleNoCommon, "Во всех проверенных сервисах общей стратегии нет" in staleNoCommon)
        assertTrue(staleNoCommon, "Универсальной стратегии нет" !in staleNoCommon)
    }

    /**
     * CT-I07-19.1 (INV13.15, CZ-16): the previous-run pointer is one pure predicate shared by the
     * report and the diagnostics screen — it appears only when every shown service predates this
     * network's latest run under an unreliable-result state.
     */
    @Test
    fun previousRunNoteOnlyWhenEveryShownServicePredatesThisRun() {
        fun shown(service: String, at: Long) = CheckedService(
            network = "cellular", service = service, time = at,
            works = listOf(33 to 40L), passed = emptyList(), fails = 0, unclear = 0,
        )
        val stale = listOf(shown("youtube", start - 60_000), shown("instagram", start - 30_000))
        assertEquals(
            "Ниже — результаты предыдущих запусков в этой сети: текущий запуск ничего не измерил",
            LabReport.previousRunNote(stale, CheckState.NO_CONTROL, start),
        )
        assertEquals(
            "Ниже — результаты предыдущих запусков в этой сети: текущий запуск ничего не измерил",
            LabReport.previousRunNote(stale, CheckState.INCONCLUSIVE, start),
        )
        assertNull(LabReport.previousRunNote(stale + shown("tiktok", start), CheckState.NO_CONTROL, start))
        assertNull("a good state never carries the pointer", LabReport.previousRunNote(stale, CheckState.DONE, start))
        assertNull("no run start — no claim", LabReport.previousRunNote(stale, CheckState.NO_CONTROL, 0L))
        assertNull(LabReport.previousRunNote(emptyList(), CheckState.NO_CONTROL, start))
        assertNull(LabReport.previousRunNote(stale, null, start))
    }


    /**
     * CT-I07-21.3 (INV13.9/11.27, A1-2): a service that answered directly is annotated as such,
     * its UNCLEARs are not shown as "неясно", and it neither claims nor breaks the universal.
     */
    @Test
    fun directOkServicesAreAnnotatedAndNeverBreakTheUniversal() {
        val direct = StrategyCheck("cellular", "instagram", "pool-33", strategyHashOf("-r3 -s1"), Verdict.UNCLEAR, null, start, directOk = true)
        val works = StrategyCheck("cellular", "youtube", "pool-33", strategyHashOf("-r3 -s1"), Verdict.WORKS, 40, start)
        val text = text(report = report(state = CheckState.DONE, checks = listOf(direct, works)))
        assertTrue(text, "работает без обхода" in text)
        assertTrue(text, "неясно" !in text)
        assertTrue(text, "Универсальная стратегия: #1" in text)
    }

}
