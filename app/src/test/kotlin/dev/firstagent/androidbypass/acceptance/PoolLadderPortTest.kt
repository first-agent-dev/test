package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.NextFacts
import io.github.firstagentdev.byezapret.NextShortlist
import io.github.firstagentdev.byezapret.PoolLadderPort
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RunJournal
import io.github.firstagentdev.byezapret.RunResult
import io.github.firstagentdev.byezapret.RuntimeScope
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.strategyHashOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RED-first oracles for the production LadderPort (CT-I05-3.2/6.4, STEP-I05-3.2/6.3):
 * pool-order stepping with wrap, step-time skip of excluded/conflicting/
 * unmaterializable candidates (bounded by the pool), and the Phase C stepping
 * position derived from the RunJournal's last READY catalog line per profile
 * (line-keyed, reorder-safe; no derivation → pool[0]).
 */
class PoolLadderPortTest {

    private class FakeJournalPersistence : JsonPayloadPersistence {
        var raw: String? = null
        override fun read(): String? = raw
        override fun write(rawJson: String): Boolean {
            raw = rawJson
            return true
        }
    }

    private class FakeSessionState : SessionStatePort {
        var current: SessionState? = null
        override fun current(): SessionState? = current
        override fun persist(state: SessionState): Boolean = true
    }

    private val neutral = listOf("--ip", "127.0.0.1", "--port", "1080")

    private val profile = PoolProfileKey(
        networkType = NetworkType.WIFI,
        activeDomainSetHash = "scope-hash",
        engineRevision = "rev-test",
    )

    private fun scopeWith(vararg domains: String): RuntimeScope {
        val hostlist = when (val result = ByedpiHostlist.parse(domains.joinToString("\n"))) {
            is HostlistResult.Accepted -> result.hostlist
            is HostlistResult.Rejected -> throw AssertionError("bad scope fixture: ${result.reason}")
        }
        return RuntimeScope(
            hostlist = hostlist,
            activeDomainSetHash = "scope-hash",
            effectiveDomains = domains.toList(),
            excludesApplied = emptyList(),
        )
    }

    private val baseEntries = listOf(
        StrategyPoolEntry(
            id = "pool-01",
            name = "Base split",
            sourceLine = "-d1 -s1+s",
            provenance = "test",
        ),
        StrategyPoolEntry(
            id = "pool-02",
            name = "Second split",
            sourceLine = "-d3 -s3+s",
            provenance = "test",
        ),
        StrategyPoolEntry(
            id = "pool-03",
            name = "Third split",
            sourceLine = "-d6 -s6+s",
            provenance = "test",
        ),
    )

    private fun seedReady(journal: RunJournal, line: String) {
        assertTrue(
            journal.record(
                runId = 9L,
                line = line,
                profileKey = profile,
                startedAt = 1L,
                result = RunResult.READY,
            ),
        )
    }

    private fun fixture(
        entries: List<StrategyPoolEntry> = baseEntries,
        activeLine: String = baseEntries[0].sourceLine,
        excluded: List<String> = emptyList(),
        scope: RuntimeScope = scopeWith("blocked.example"),
        network: NetworkType = NetworkType.WIFI,
        journal: RunJournal = RunJournal(FakeJournalPersistence()),
    ): Pair<PoolLadderPort, RunJournal> {
        val session = FakeSessionState().also {
            it.current = SessionState(activeLine, listOf("keep.example"))
        }
        val port = PoolLadderPort(
            sessionState = session,
            scopeProvider = { scope },
            networkProvider = { network },
            journal = journal,
            neutralArguments = neutral,
            engineRevision = "rev-test",
            entriesProvider = { entries },
        )
        return port to journal
    }

    @Test
    fun nextPoolStepMovesForwardFromActiveLine() {
        val (port, _) = fixture()
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[1].sourceLine, target!!.state.strategyLine)
        assertEquals(neutral, target.arguments.takeLast(neutral.size))
        assertTrue(target.label.isNotBlank())
    }

    @Test
    fun poolStepWrapsPastLastEntry() {
        val (port, _) = fixture(activeLine = baseEntries[2].sourceLine)
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[0].sourceLine, target!!.state.strategyLine)
    }

    /** User model (Q67): «Следующая стратегия» cycles the ten-row pool — #10 wraps to #1. */
    @Test
    fun tenRowPoolStepsForwardAndWrapsFromTenthBackToFirst() {
        val pool = (1..10).map { n ->
            StrategyPoolEntry(
                id = "pool-%02d".format(n),
                name = "Pool $n",
                sourceLine = "-d$n -s$n+s",
                provenance = "test",
            )
        }
        val (fromNinth, _) = fixture(entries = pool, activeLine = pool[8].sourceLine)
        assertEquals(
            "the ninth row steps to the tenth",
            pool[9].sourceLine,
            fromNinth.nextTarget(excluded = emptyList())!!.state.strategyLine,
        )
        val (fromTenth, _) = fixture(entries = pool, activeLine = pool[9].sourceLine)
        assertEquals(
            "the tenth row wraps to the first",
            pool[0].sourceLine,
            fromTenth.nextTarget(excluded = emptyList())!!.state.strategyLine,
        )
    }

    @Test
    fun excludedCandidatesAreSkippedNotReturned() {
        val (port, _) = fixture(excluded = listOf(baseEntries[1].sourceLine))
        val target = port.nextTarget(excluded = listOf(baseEntries[1].sourceLine))
        assertNotNull(target)
        assertEquals(baseEntries[2].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun whiteSniConflictCandidateIsSkippedAtStepTime() {
        val conflicting = StrategyPoolEntry(
            id = "pool-02",
            name = "Literal white-SNI",
            sourceLine = "-n blocked.example.com",
            provenance = "test",
        )
        val entries = listOf(baseEntries[0], conflicting, baseEntries[2])
        val (port, _) = fixture(
            entries = entries,
            scope = scopeWith("blocked.example.com"),
        )
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        // The conflicted candidate is skipped; the next viable pool entry wins.
        assertEquals(baseEntries[2].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun customActiveStrategyStepsToLastReadyPosition() {
        // Phase C derivation: the last READY catalog line of THIS profile names
        // the position; next step = its index + 1 (the old promoted cursor).
        val (port, journal) = fixture(activeLine = "-custom -line -imported")
        seedReady(journal, baseEntries[0].sourceLine)
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[1].sourceLine, target!!.state.strategyLine)
    }

    /** CT-I06-6.2 (INV13): a 👎 pushes the running strategy out of the five; "Next" must still move on, never back to it. */
    @Test
    fun rejectingEachRunningStrategyWalksTheMainListInOrder() {
        val list = (1..7).map { StrategyPoolEntry("s$it", "S$it", "-s$it", "test") }
        val votes = mutableListOf<FeedbackRecord>()
        var running = list[0].sourceLine
        val visited = mutableListOf(running)
        repeat(6) {
            votes += FeedbackRecord(1L, 1_000L, "youtube", FeedbackVote.REJECTED, "id", strategyHashOf(running), NetworkType.WIFI, "scope", "rev")
            val five = NextShortlist.pick(list, NextFacts(votes, NetworkType.WIFI, nowMs = 2_000L))
            running = fixture(entries = five, activeLine = running).first.nextTarget(emptyList())!!.state.strategyLine
            visited += running
        }
        assertEquals(list.map { it.sourceLine }, visited)
    }

    @Test
    fun exhaustedPoolYieldsNull() {
        val allLines = baseEntries.map { entry -> entry.sourceLine }
        val (port, _) = fixture(activeLine = baseEntries[0].sourceLine, excluded = allLines)
        assertNull(port.nextTarget(excluded = allLines))
    }

    @Test
    fun entriesProviderIsReadLiveOnEachStep() {
        // Q61 contract: the ladder steps over the COMBINED user list, re-read on
        // every switch — runtime edits (add/reorder) are visible to the next step.
        var current = baseEntries
        val session = FakeSessionState().also {
            it.current = SessionState("-custom -line -imported", listOf("keep.example"))
        }
        val port = PoolLadderPort(
            sessionState = session,
            scopeProvider = { scopeWith("blocked.example") },
            networkProvider = { NetworkType.WIFI },
            journal = RunJournal(FakeJournalPersistence()),
            neutralArguments = neutral,
            engineRevision = "rev-test",
            entriesProvider = { current },
        )
        assertEquals(
            baseEntries[0].sourceLine,
            port.nextTarget(excluded = emptyList())!!.state.strategyLine,
        )
        val replacement = listOf(
            StrategyPoolEntry(
                id = "user-01",
                name = "User first",
                sourceLine = "-d3 -s3+s",
                provenance = "test",
            ),
            StrategyPoolEntry(
                id = "user-02",
                name = "User second",
                sourceLine = "-d6 -s6+s",
                provenance = "test",
            ),
        )
        current = replacement
        assertEquals(
            replacement[0].sourceLine,
            port.nextTarget(excluded = emptyList())!!.state.strategyLine,
        )
    }

    @Test
    fun customLineStepResumesAtLastReadyLineAfterReorder() {
        // Line-keyed derivation: after the combined list is reordered, the next
        // position is recomputed from the READY line's NEW position — never a
        // stale Int index naming a foreign strategy.
        val reversed = baseEntries.reversed()
        val (port, journal) = fixture(entries = reversed, activeLine = "-custom -line -imported")
        seedReady(journal, baseEntries[0].sourceLine)
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        // base[0] sits at index 2 of the reversed list → next wraps to index 0 = base[2].
        assertEquals(baseEntries[2].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun deletedLastReadyLineFallsBackToPoolStart() {
        // A READY line the user deleted derives nothing → deterministic pool[0]
        // (Phase C: no legacy Int cursor survives; documented fresh fallback).
        val (port, journal) = fixture(activeLine = "-custom -line -imported")
        seedReady(journal, "-removed -strategy -line")
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[0].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun emptyEntriesProviderYieldsNullTarget() {
        // The user may delete every row: an empty combined list must yield a
        // clean null target (no modulo-by-zero, no index crash).
        val session = FakeSessionState().also {
            it.current = SessionState("-custom -line -imported", listOf("keep.example"))
        }
        val port = PoolLadderPort(
            sessionState = session,
            scopeProvider = { scopeWith("blocked.example") },
            networkProvider = { NetworkType.WIFI },
            journal = RunJournal(FakeJournalPersistence()),
            neutralArguments = neutral,
            engineRevision = "rev-test",
            entriesProvider = { emptyList() },
        )
        assertNull(port.nextTarget(excluded = emptyList()))
    }
    /**
     * CT-I07-16.6 (INV13.13, adversarial CZ-07): "Next" must never land back on the active line —
     * not even by walking the whole pool when everything else is excluded, and not in a one-line pool.
     */
    @Test
    fun nextNeverReturnsTheActiveLine() {
        val (port, _) = fixture(activeLine = baseEntries[2].sourceLine)
        assertNull(
            "full circle over excluded lines must not return the active line",
            port.nextTarget(excluded = listOf(baseEntries[0].sourceLine, baseEntries[1].sourceLine)),
        )
        val (single, _) = fixture(
            entries = listOf(baseEntries[0]),
            activeLine = baseEntries[0].sourceLine,
        )
        assertNull("a one-line pool has nowhere to switch to", single.nextTarget(emptyList()))
    }

}
