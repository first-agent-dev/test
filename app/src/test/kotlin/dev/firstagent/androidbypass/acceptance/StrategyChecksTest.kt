package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CheckProgress
import io.github.firstagentdev.byezapret.CheckReport
import io.github.firstagentdev.byezapret.CheckResult
import io.github.firstagentdev.byezapret.CheckStart
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.CheckStatus
import io.github.firstagentdev.byezapret.CheckedService
import io.github.firstagentdev.byezapret.StrategyChecks
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Verdict
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-3.9 (INV11.8): a result holds for its network, service, exact line and engine, and not for long. */
class StrategyChecksTest {
    private val file = File(Files.createTempDirectory("checks").toFile(), StrategyChecks.FILE)
    private var now = 1_000_000L
    private val checks = StrategyChecks(file, "engine-1") { now }
    private val a = StrategyPoolEntry("a", "A", "-s1", "test")
    private val b = StrategyPoolEntry("b", "B", "-s2", "test")
    private val status = CheckStatus("cellular", CheckState.RUNNING, now, CheckProgress("youtube", 3, 26, false), "a")

    private fun known() = checks.read().checks.map { Triple("${it.network}/${it.service}", it.strategyId, it.verdict) }

    @Test
    fun newResultsReplaceOnlyTheirNetworkAndServiceAndUnclearOnesEraseNothing() {
        assertEquals("no file yet", CheckReport(null, emptyList()), checks.read())
        checks.write(status, "youtube", listOf(CheckResult(a, "youtube", Verdict.WORKS, 40), CheckResult(b, "youtube", Verdict.FAILS, null)))
        checks.write(status, "instagram", listOf(CheckResult(a, "instagram", Verdict.PASSED, 90)))
        checks.write(status.copy(network = "wifi"), "youtube", listOf(CheckResult(a, "youtube", Verdict.FAILS, null)))
        assertEquals("progress alone changes no results", 4, checks.apply { write(status) }.read().checks.size)
        assertEquals(status, checks.read().status)
        assertEquals(listOf(40L, null, 90L, null), checks.read().checks.map { it.ms })

        checks.write(status, "youtube", listOf(CheckResult(a, "youtube", Verdict.UNCLEAR, null), CheckResult(b, "youtube", Verdict.WORKS, 70)))
        assertEquals(
            setOf(
                Triple("cellular/youtube", "a", Verdict.WORKS), Triple("cellular/youtube", "b", Verdict.WORKS),
                Triple("cellular/instagram", "a", Verdict.PASSED), Triple("wifi/youtube", "a", Verdict.FAILS),
            ),
            known().toSet(),
        )
        // The user edited the line and kept the id: nothing is known about the new one.
        checks.write(status, "youtube", listOf(CheckResult(a.copy(sourceLine = "-s9"), "youtube", Verdict.UNCLEAR, null)))
        assertEquals(Verdict.UNCLEAR, checks.read().checks.single { it.network == "cellular" && it.service == "youtube" }.verdict)
    }

    /**
     * CT-I07-12.1a (INV14.1, B16/P13): intermediate status writes are throttled - a status write is a
     * full read-modify-write of the file, and a run makes hundreds of them. The final word never waits.
     */
    @Test
    fun statusWritesAreThrottledButTheFinalOneIsForced() {
        checks.write(status.copy(updated = now, trying = "a"))
        now += 100
        checks.write(status.copy(updated = now, trying = "a", progress = CheckProgress("youtube", 9, 26, false)))
        assertEquals("inside the interval the file still says the first word", 3, checks.read().status?.progress?.done)
        checks.write(status.copy(updated = now, trying = "b"))
        assertEquals("a new strategy being tried is written at once: crash recovery reads trying", "b", checks.read().status?.trying)
        now += 500
        checks.write(status.copy(updated = now, trying = "b", progress = CheckProgress("youtube", 9, 26, false)))
        assertEquals("after the interval the status is written again", 9, checks.read().status?.progress?.done)
        now += 10
        checks.write(status.copy(state = CheckState.DONE, updated = now, trying = null), force = true)
        assertEquals("the final word never waits", CheckState.DONE, checks.read().status?.state)
    }

    /** CT-I07-3.1: the pause is counted from the start, and only a run that found something out earns the long one. */
    @Test
    fun theStartOfARunIsKeptPerNetworkAndKnowsWhetherItWasOfUse() {
        checks.begin(status)
        now += 500
        checks.write(status, "youtube", listOf(CheckResult(a, "youtube", Verdict.UNCLEAR, null)))
        assertEquals(mapOf("cellular" to CheckStart(1_000_000, useful = false)), checks.read().starts)
        checks.write(status, "instagram", listOf(CheckResult(a, "instagram", Verdict.UNCLEAR, null), CheckResult(b, "instagram", Verdict.FAILS, null)))
        checks.begin(status.copy(network = "wifi"))
        checks.write(status.copy(state = CheckState.DONE))
        assertEquals(
            mapOf("cellular" to CheckStart(1_000_000, useful = true), "wifi" to CheckStart(1_000_500, useful = false)),
            checks.read().starts,
        )
        assertEquals("a new engine is worth a new check", emptyMap<String, CheckStart>(), StrategyChecks(file, "engine-2") { now }.read().starts)
    }

    /** What the user sees after a check. */
    @Test
    fun resultsAreShownByTheNumberInTheMainListTheFastestFirst() {
        fun result(line: String, verdict: Verdict, ms: Long? = null) = CheckResult(StrategyPoolEntry(line, line, line, "test"), "youtube", verdict, ms)
        val list = listOf("-s1", "-s2", "-s3", "-s4", "-s5", "-s6").map { StrategyPoolEntry(it, it, it, "test") }
        checks.write(
            status, "youtube",
            listOf(
                result("-s2", Verdict.WORKS, 180), result("-s4", Verdict.WORKS, 40), result("-s3", Verdict.PASSED, 60),
                result("-s1", Verdict.FAILS), result("-s6", Verdict.UNCLEAR), result("-s99", Verdict.WORKS, 1),
            ),
        )
        now += 10
        checks.write(status, "instagram", listOf(result("-s2", Verdict.WORKS, 20)))
        val shown = CheckedService.of(checks.read().checks, list)
        assertEquals("the last checked service first", listOf("instagram", "youtube"), shown.map { it.service })
        assertEquals("a line that was deleted from the list is not shown", listOf(4 to 40L, 2 to 180L), shown[1].works)
        assertEquals(listOf(3 to 60L), shown[1].passed)
        assertEquals(listOf(1, 1), listOf(shown[1].fails, shown[1].unclear))

        assertEquals("a slow DNS is not the end", true, status.isGoing(status.updated + 60_000))
        assertEquals("the process died", false, status.isGoing(status.updated + 60_001))
        assertEquals(false, status.copy(state = CheckState.DONE).isGoing(status.updated))
    }

    @Test
    fun oldForeignAndDamagedResultsAreNotThere() {
        checks.write(status, "youtube", listOf(CheckResult(a, "youtube", Verdict.WORKS, 40)))
        assertEquals("another engine is another strategy", 0, StrategyChecks(file, "engine-2") { now }.read().checks.size)
        now += 7L * 24 * 60 * 60 * 1000
        assertEquals(1, known().size)
        now += 1
        assertEquals("a week has passed", 0, known().size)
        now = 0
        assertEquals("the clock was moved back", 0, known().size)
        now = 1_000_000L
        file.writeText(file.readText().dropLast(20))
        assertEquals(CheckReport(null, emptyList()), checks.read())
        checks.write(status, "youtube", listOf(CheckResult(b, "youtube", Verdict.WORKS, 50)))
        assertEquals("and does not stop the next check", listOf("b"), checks.read().checks.map { it.strategyId })
    }

    /** CT-I09-2: то, что проверка знает о себе прямо сейчас, переживает запись в файл и чтение из него. */
    @Test
    fun whatTheRunIsDoingRightNowSurvivesTheFile() {
        val live = status.copy(
            progress = CheckProgress("youtube", 5, 26, false, "rr2---vimpelcom-vog2.googlevideo.com", "no-tcp", 2, 7),
            skipped = listOf("pool-11"),
        )
        checks.write(live)
        assertEquals(live, checks.read().status)
        assertEquals("rr2---vimpelcom-vog2.googlevideo.com", checks.read().status?.progress?.name)
        assertEquals("no-tcp", checks.read().status?.progress?.outcome)
        assertEquals(2, checks.read().status?.progress?.answered)
        assertEquals(7, checks.read().status?.progress?.noTcp)
    }

    /** A file written before these fields existed is still read: what it does not hold is simply not known. */
    @Test
    fun aFileWithoutTheNewerFieldsIsStillRead() {
        file.writeText(
            """{"engine":"engine-1","starts":{},"checks":[],"status":{"net":"cellular","state":"running","updated":1000000,"trying":null,"skipped":[],"progress":{"service":"youtube","done":3,"total":26,"confirming":false}}}""",
        )
        assertEquals(CheckProgress("youtube", 3, 26, false), checks.read().status?.progress)
    }

    /** An older app reading a file a newer one wrote must not lose the results with the state it does not know. */
    @Test
    fun aStateThisVersionDoesNotKnowCostsOnlyTheState() {
        checks.write(status, "youtube", listOf(CheckResult(a, "youtube", Verdict.WORKS, 40)))
        file.writeText(file.readText().replace("\"running\"", "\"a-state-from-a-newer-app\""))
        val report = checks.read()
        assertEquals("the state is unknown", null, report.status)
        assertEquals("the results are still there", listOf(Triple("cellular/youtube", "a", Verdict.WORKS)), known())
    }

    /** A run that has found out nothing says so; the state survives the file. */
    @Test
    fun aRunThatLearnedNothingIsWrittenDownAsSuch() {
        checks.begin(status)
        val nothing = status.copy(state = CheckState.NO_ANSWER, progress = null, trying = null)
        checks.write(nothing, "youtube", listOf(CheckResult(a, "youtube", Verdict.UNCLEAR, null)))
        assertEquals(CheckState.NO_ANSWER, checks.read().status?.state)
        assertEquals("and earns no long pause", mapOf("cellular" to CheckStart(1_000_000, useful = false)), checks.read().starts)
    }
}
