package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.LiveReport
import io.github.firstagentdev.byezapret.LiveResult
import io.github.firstagentdev.byezapret.LiveTraffic
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.NextFacts
import io.github.firstagentdev.byezapret.NextShortlist
import io.github.firstagentdev.byezapret.PoolLadderPort
import io.github.firstagentdev.byezapret.Proposal
import io.github.firstagentdev.byezapret.RunJournal
import io.github.firstagentdev.byezapret.RuntimeScope
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.StrategyCheck
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.Verdict
import io.github.firstagentdev.byezapret.strategyHashOf
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-3.4 (INV13): the shade offers, "Next" goes there, and nothing happens by itself. */
class ProposalTest {
    private val now = 100L * NextShortlist.VOTE_TTL_MS
    private val entries = (1..5).map { StrategyPoolEntry("s$it", "S$it", "-s$it", "test") }

    private fun check(line: String, verdict: Verdict, service: String = "youtube", ms: Long = 50, time: Long = now - 60_000) =
        StrategyCheck("cellular", service, "id", strategyHashOf(line), verdict, ms, time)

    private fun live(line: String, works: Boolean, service: String = "youtube", network: String = "cellular", time: Long = now) =
        LiveResult(network, service, strategyHashOf(line), works, if (works) 0 else 6, 8, 40, time)

    private fun facts(
        checks: List<StrategyCheck> = this.checks,
        troubles: List<LiveResult> = listOf(live("-s1", works = false)),
        network: NetworkType = NetworkType.CELLULAR,
        rejected: String? = "-s5",
    ) = NextFacts(
        votes = listOfNotNull(rejected).map { FeedbackRecord(1L, now, "youtube", FeedbackVote.REJECTED, "id", strategyHashOf(it), network, "scope", "rev") },
        network = network, nowMs = now, checks = checks, live = LiveReport(troubles, troubles),
    )

    /** s2 opens YouTube but breaks Instagram, s3 has only passed, s4 works, s5 works faster but the user has refused it. */
    private val checks = listOf(
        check("-s2", Verdict.WORKS, ms = 10), check("-s2", Verdict.FAILS, "instagram"),
        check("-s3", Verdict.PASSED, ms = 10),
        check("-s4", Verdict.WORKS, ms = 300),
        check("-s5", Verdict.WORKS, ms = 10),
    )

    private class Session(line: String) : SessionStatePort {
        val saved = mutableListOf<SessionState>()
        private var state: SessionState? = SessionState(line, emptyList())
        override fun current(): SessionState? = state
        override fun persist(state: SessionState): Boolean {
            saved += state
            this.state = state
            return true
        }
    }

    @Test
    fun proposesOnlyWhenTheServiceIsBadAndNeverSwitchesByItself() {
        assertNull("everything works", Proposal.of("-s1", entries, facts(troubles = emptyList())))
        assertNull("the trouble of the last strategy", Proposal.of("-s4", entries, facts()))
        assertNull("the trouble of the last network", Proposal.of("-s1", entries, facts(network = NetworkType.WIFI)))

        val proposal = Proposal.of("-s1", entries, facts())!!
        assertEquals("s4", proposal.strategy?.id)
        assertEquals("youtube", proposal.trouble.service)

        val session = Session("-s1")
        var said: Proposal? = proposal
        val ladder = PoolLadderPort(
            sessionState = session,
            scopeProvider = { RuntimeScope((ByedpiHostlist.parse("") as HostlistResult.Accepted).hostlist, "scope", emptyList(), emptyList()) },
            networkProvider = { NetworkType.CELLULAR },
            journal = RunJournal(object : JsonPayloadPersistence {
                override fun read(): String? = null
                override fun write(rawJson: String) = true
            }),
            neutralArguments = listOf("--conn-ip", "0.0.0.0"),
            engineRevision = "rev",
            entriesProvider = { entries },
            proposed = { said?.strategy },
        )
        assertTrue("an offer changes nothing", session.saved.isEmpty())
        assertEquals("Next goes where the shade says", "-s4", ladder.nextTarget(emptyList())!!.state.strategyLine)
        assertEquals("it did not start: on as usual", "-s2", ladder.nextTarget(listOf("-s4"))!!.state.strategyLine)
        said = null
        assertEquals("-s2", ladder.nextTarget(emptyList())!!.state.strategyLine)
        assertTrue("only the owner of the engine saves a switch", session.saved.isEmpty())
    }

    @Test
    fun withoutAProvenStrategyItOnlyTellsTheTrouble() {
        val none = Proposal.of("-s1", entries, facts(checks = listOf(check("-s3", Verdict.PASSED), check("-s2", Verdict.FAILS))))!!
        assertNull(none.strategy)
        val left = Proposal.of("-s1", entries, facts(checks = checks.filter { it.line != strategyHashOf("-s4") }))!!
        assertNull("one breaks Instagram, the user has refused the other", left.strategy)
        assertTrue(none.checked)
        assertEquals("nobody has looked yet", false, Proposal.of("-s1", entries, facts(checks = emptyList()))!!.checked)
        val both = listOf(live("-s1", works = false, service = "discord"), live("-s1", works = false))
        assertEquals("the trouble that can be helped", "youtube", Proposal.of("-s1", entries, facts(troubles = both))!!.trouble.service)
    }

    /**
     * The owner could not get the shade to say anything on 2026-12-24 while the log proved the trouble
     * was there (42 of 42 no answer). The app must be able to say in the shared log WHY it proposed what
     * it proposed, so a silent shade can be explained without guessing.
     */
    @Test
    fun theReasonForASilentShadeIsWrittenDown() {
        val good = Proposal.trace("-s1", entries, facts())
        assertEquals("it did propose", "s4", good.proposed)
        assertEquals("the shade had something to say", true, good.shown)
        assertTrue(good.why, "предложена" in good.why)

        val noTrouble = Proposal.trace("-s1", entries, facts(troubles = emptyList()))
        assertEquals(false, noTrouble.shown)
        assertTrue(noTrouble.why, "нет беды" in noTrouble.why)

        // The trouble belongs to another line: the engine and the app disagree about what is running.
        val otherLine = Proposal.trace("-s4", entries, facts())
        assertEquals(false, otherLine.shown)
        assertTrue(otherLine.why, "другой стратегии" in otherLine.why)

        val otherNetwork = Proposal.trace("-s1", entries, facts(network = NetworkType.WIFI))
        assertEquals(false, otherNetwork.shown)
        assertTrue(otherNetwork.why, "другой сети" in otherNetwork.why)

        val noSession = Proposal.trace(null, entries, facts())
        assertEquals(false, noSession.shown)
        assertTrue(noSession.why, "не знает" in noSession.why)
    }

    /** The proposed strategy has turned out bad as well: the shade must not send the user back and forth. */
    @Test
    fun whatTheUserHasSeenFailIsNotOfferedUntilALaterCheck() {
        fun offered(checkedAt: Long) = Proposal.of(
            "-s1", entries.take(4),
            NextFacts(
                emptyList(), NetworkType.CELLULAR, now, listOf(check("-s4", Verdict.WORKS, time = checkedAt)),
                LiveReport(listOf(live("-s1", works = false)), listOf(live("-s1", works = false), live("-s4", works = false, time = now - 1_000))),
            ),
        )!!.strategy?.id
        assertNull(offered(now - 2_000))
        assertEquals("s4", offered(now - 500))
    }

    @Test
    fun resultsLiveInAFileForAWeekPerNetworkServiceAndLine() {
        var clock = now
        val file = File(Files.createTempDirectory("live").toFile(), LiveTraffic.FILE)
        val store = LiveTraffic(file) { clock }
        assertEquals("no file yet", LiveReport(), store.read())
        val good = live("-s1", works = true)
        val bad = live("-s1", works = false, service = "instagram").copy(ms = null)
        store.write(listOf(good, bad))
        assertEquals(LiveReport(listOf(bad), listOf(good, bad)), store.read())

        store.write(emptyList())
        assertEquals("a new strategy: the trouble is over, the results stay", LiveReport(emptyList(), listOf(good, bad)), store.read())
        val better = bad.copy(works = true, time = now + 5)
        val wifi = good.copy(network = "wifi", works = false)
        val next = live("-s2", works = false)
        store.write(listOf(better, wifi, next))
        // CT-I07-16.8 (CZ-08): better is stamped now+5 — inert until the clock reaches it.
        assertEquals(setOf(good, wifi, next), store.read().results.toSet())

        clock += NextShortlist.VOTE_TTL_MS + 1
        assertEquals("like a vote it does not hold for ever", listOf(better), store.read().results)
        file.writeText("{")
        assertEquals("a damaged file", LiveReport(), store.read())
    }
    /**
     * CT-I07-16.5 (INV13.13, adversarial CZ-06): the shade must never propose the line that is
     * already on — even when a fresher check calls that very line the best for the troubled service.
     */
    @Test
    fun proposalNeverProposesTheActiveLine() {
        val proposal = Proposal.of(
            "-s1",
            entries,
            facts(checks = checks + check("-s1", Verdict.WORKS, ms = 5, time = now + 60_000)),
        )
        assertEquals("-s4", proposal?.strategy?.sourceLine)
    }

    /**
     * CT-I07-16.7 (INV13.13, hardening H-08): `checked` speaks about the proposed line. A check
     * of some other line for the same service does not make the proposal checked.
     */
    @Test
    fun checkedSpeaksAboutTheProposedLine() {
        val proposal = Proposal.of(
            "-s1",
            entries,
            facts(
                checks = listOf(check("-s2", Verdict.WORKS, ms = 900)),
                troubles = listOf(live("-s1", works = false), live("-s5", works = true)),
                rejected = null,
            ),
        )
        assertEquals("-s5", proposal?.strategy?.sourceLine)
        assertFalse("s5 itself was never checked in this network", proposal!!.checked)
    }

    /** CT-I07-16.8 (INV13.4, adversarial CZ-08): a live result stamped in the future is not read as current yet. */
    @Test
    fun resultsFromTheFutureAreNotReadYet() {
        var clock = now
        val file = File(Files.createTempDirectory("live").toFile(), LiveTraffic.FILE)
        val store = LiveTraffic(file) { clock }
        val future = live("-s2", works = true).copy(time = now + 60_000)
        store.write(listOf(future))
        assertEquals("a future stamp does not act yet", LiveReport(), store.read())
        clock = now + 60_000
        assertEquals("once its time comes it counts", listOf(future), store.read().results)
    }

}
