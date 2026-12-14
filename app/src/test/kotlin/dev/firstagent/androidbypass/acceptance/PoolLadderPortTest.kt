package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiHostlist
import io.github.firstagentdev.byezapret.HostlistResult
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.PoolLadderPort
import io.github.firstagentdev.byezapret.PoolProfileKey
import io.github.firstagentdev.byezapret.RuntimeScope
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStatePort
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolPersistence
import io.github.firstagentdev.byezapret.StrategyPoolStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RED-first oracles for the production LadderPort (CT-I05-3.2, STEP-I05-3.2):
 * pool-order stepping with wrap, step-time skip of excluded/conflicting/
 * unmaterializable candidates (bounded by the pool), an active custom line
 * stepping to the persisted profile cursor, and last-good/cursor bookkeeping
 * on promotion (previous active becomes last-good — increment-05 (d) spec).
 */
class PoolLadderPortTest {

    private class FakePoolPersistence : StrategyPoolPersistence {
        var raw: String? = null
        var failWrites = false
        override fun read(): String? = raw
        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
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

    private fun fixture(
        entries: List<StrategyPoolEntry> = baseEntries,
        activeLine: String = baseEntries[0].sourceLine,
        excluded: List<String> = emptyList(),
        scope: RuntimeScope = scopeWith("blocked.example"),
        network: NetworkType = NetworkType.WIFI,
        persistence: FakePoolPersistence = FakePoolPersistence(),
    ): Pair<PoolLadderPort, FakePoolPersistence> {
        val session = FakeSessionState().also {
            it.current = SessionState(activeLine, listOf("keep.example"))
        }
        val port = PoolLadderPort(
            sessionState = session,
            scopeProvider = { scope },
            networkProvider = { network },
            stepping = StrategyPoolStore(persistence),
            neutralArguments = neutral,
            engineRevision = "rev-test",
            entriesProvider = { entries },
        )
        return port to persistence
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
    fun customActiveStrategyStepsToPersistedCursor() {
        val (port, persistence) = fixture(activeLine = "-custom -line -imported")
        // Seed the profile cursor at index 1 for this profile.
        val seeded = StrategyPoolStore(persistence)
        val profile = PoolProfileKey(
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "scope-hash",
            engineRevision = "rev-test",
        )
        assertTrue(seeded.write(profile, seeded.read(profile).copy(cursor = 1)))
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[1].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun exhaustedPoolYieldsNull() {
        val allLines = baseEntries.map { entry -> entry.sourceLine }
        val (port, _) = fixture(activeLine = baseEntries[0].sourceLine, excluded = allLines)
        assertNull(port.nextTarget(excluded = allLines))
    }

    @Test
    fun recordPromotionPersistsCursorAndPreviousAsLastGood() {
        val (port, persistence) = fixture(activeLine = baseEntries[0].sourceLine)
        val previous = SessionState(baseEntries[0].sourceLine, listOf("keep.example"))
        val target = port.nextTarget(excluded = emptyList())!!
        assertTrue(port.recordPromotion(previous, target))
        val profile = PoolProfileKey(
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "scope-hash",
            engineRevision = "rev-test",
        )
        val stored = StrategyPoolStore(persistence).read(profile)
        // Promoted to entries[1] → cursor advances to 2; previous active becomes last-good.
        assertEquals(2, stored.cursor)
        assertEquals("pool-01", stored.lastGoodId)
        assertEquals(baseEntries[0].sourceLine, stored.lastGoodLine)
    }

    @Test
    fun recordPromotionWriteFailureReturnsFalse() {
        val persistence = FakePoolPersistence().also { it.failWrites = true }
        val (port, _) = fixture(persistence = persistence)
        val previous = SessionState(baseEntries[0].sourceLine, listOf("keep.example"))
        val target = port.nextTarget(excluded = emptyList())!!
        assertFalse(port.recordPromotion(previous, target))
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
            stepping = StrategyPoolStore(FakePoolPersistence()),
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
    fun customLineStepResumesAtCursorLineAfterReorder() {
        // Line-keyed cursor: after the combined list is reordered, a custom-line
        // active strategy resumes at the CURSOR LINE's new position — not the
        // legacy Int index, which now names a foreign strategy.
        val reversed = baseEntries.reversed()
        val (port, persistence) = fixture(entries = reversed, activeLine = "-custom -line -imported")
        val seeded = StrategyPoolStore(persistence)
        val profile = PoolProfileKey(
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "scope-hash",
            engineRevision = "rev-test",
        )
        assertTrue(
            seeded.write(
                profile,
                seeded.read(profile).copy(cursor = 2, cursorLine = baseEntries[2].sourceLine),
            ),
        )
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        // base[2] sits at index 0 of the reversed list → line-based resume wins.
        assertEquals(baseEntries[2].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun deletedCursorLineFallsBackToPersistedIntCursor() {
        // A cursor line the user deleted falls back to the legacy Int cursor —
        // deterministic, never a crash and never an arbitrary jump to 0.
        val (port, persistence) = fixture(activeLine = "-custom -line -imported")
        val seeded = StrategyPoolStore(persistence)
        val profile = PoolProfileKey(
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "scope-hash",
            engineRevision = "rev-test",
        )
        assertTrue(
            seeded.write(
                profile,
                seeded.read(profile).copy(cursor = 1, cursorLine = "-removed -strategy -line"),
            ),
        )
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(baseEntries[1].sourceLine, target!!.state.strategyLine)
    }

    @Test
    fun promotionPersistsCursorLineForNextStep() {
        // Promotion advances BOTH cursors: the Int index (legacy) and the
        // line-keyed cursor naming the entry the next custom-line step must try.
        val (port, persistence) = fixture(activeLine = baseEntries[0].sourceLine)
        val previous = SessionState(baseEntries[0].sourceLine, listOf("keep.example"))
        val target = port.nextTarget(excluded = emptyList())!!
        assertTrue(port.recordPromotion(previous, target))
        val stored = StrategyPoolStore(persistence).read(
            PoolProfileKey(
                networkType = NetworkType.WIFI,
                activeDomainSetHash = "scope-hash",
                engineRevision = "rev-test",
            ),
        )
        assertEquals(2, stored.cursor)
        assertEquals(baseEntries[2].sourceLine, stored.cursorLine)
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
            stepping = StrategyPoolStore(FakePoolPersistence()),
            neutralArguments = neutral,
            engineRevision = "rev-test",
            entriesProvider = { emptyList() },
        )
        assertNull(port.nextTarget(excluded = emptyList()))
    }

    @Test
    fun cursorPastPoolSizeSurvivesReadForLinelessFallback() {
        // Review R2: the combined list can be LONGER than the pinned pool, so a
        // promoted position past the pool size must survive the store read —
        // the line-less fallback resumes THERE, not at a pool-clamped index.
        val poolSize = StrategyPool.entries.size
        val cursorPos = poolSize + 4
        val longList = (0..cursorPos).map { index ->
            StrategyPoolEntry(
                id = "extra-%02d".format(index),
                name = "Extra $index",
                sourceLine = if (index == cursorPos) "-d6 -s6+s" else "-d1 -s1+s",
                provenance = "test",
            )
        }
        val (port, persistence) = fixture(entries = longList, activeLine = "-custom -line -imported")
        val seeded = StrategyPoolStore(persistence)
        val profile = PoolProfileKey(
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "scope-hash",
            engineRevision = "rev-test",
        )
        assertTrue(
            seeded.write(
                profile,
                seeded.read(profile).copy(cursor = cursorPos, cursorLine = "-removed -strategy -line"),
            ),
        )
        val target = port.nextTarget(excluded = emptyList())
        assertNotNull(target)
        assertEquals(longList[cursorPos].sourceLine, target!!.state.strategyLine)
    }
}
