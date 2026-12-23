package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.RankedStrategy
import io.github.firstagentdev.byezapret.RankingRunController
import io.github.firstagentdev.byezapret.RankingRunOutput
import io.github.firstagentdev.byezapret.RankingRunState
import io.github.firstagentdev.byezapret.RankingSnapshotStore
import io.github.firstagentdev.byezapret.RankingStartResult
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyScore
import io.github.firstagentdev.byezapret.Workability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * TEST-WSR-L2-03 (WS-R L2 step 3; contracts 5-6): the run owner is single-flight
 * with generation-guarded terminals — Busy never queues, cancel rejects the late
 * terminal by generation, storage failure is a run failure (never Done), and no
 * path commits a snapshot from a failed or invalidated run.
 */
class RankingRunControllerTest {

    private fun tempDir(): File =
        Files.createTempDirectory("wsr-controller-test").toFile()

    private fun ranked(id: String, score: Double): RankedStrategy {
        val entry = StrategyPoolEntry(id, "name-$id", "-line-$id", "ws-r-fixture")
        return RankedStrategy(
            entry = entry,
            score = StrategyScore(
                strategyId = id,
                name = entry.name,
                validRounds = 3,
                candidatePasses = 3,
                neutralPasses = 0,
                passRate = 1.0,
                uplift = 1.0,
                passRateLower = 0.83,
                upliftLower = 0.83,
                score = score,
            ),
            workability = Workability.WORKING,
            tier = 0,
        )
    }

    private fun output(): RankingRunOutput = RankingRunOutput(
        entries = listOf(ranked("c-a", 91.7), ranked("c-b", 0.0)),
        reportText = "FULL LOG line",
    )

    private fun controller(
        store: RankingSnapshotStore,
        runTask: () -> RankingRunOutput,
        onState: (RankingRunState) -> Unit = {},
    ): RankingRunController = RankingRunController(
        executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "wsr-test-executor").apply { isDaemon = true }
        },
        callbackExecutor = Executor { it.run() },
        store = store,
        runTask = runTask,
        clock = { 42L },
        onState = onState,
    )

    private fun awaitCondition(timeoutMs: Long = 5000, what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(5)
        }
        assertTrue("not met within ${timeoutMs}ms: $what", false)
    }

    @Test
    fun secondStartWhileRunningIsBusyWithoutQueueingASecondRun() {
        val store = RankingSnapshotStore(MemoryPayloadPersistence(), tempDir(), maxRunLogs = 3)
        val release = CountDownLatch(1)
        val invocations = AtomicInteger(0)
        val controller = controller(store, {
            invocations.incrementAndGet()
            release.await()
            output()
        })

        val first = controller.start()
        assertTrue("first start must be accepted", first is RankingStartResult.Accepted)
        awaitCondition(what = "run task started") { invocations.get() == 1 }

        val second = controller.start()
        assertEquals("second start must be Busy, never queued", RankingStartResult.Busy, second)
        assertEquals(1, invocations.get())

        release.countDown()
        awaitCondition(what = "run reaches Done") { controller.state is RankingRunState.Done }
        assertEquals("Busy must never have launched a second run", 1, invocations.get())
    }

    @Test
    fun terminalCommitHappensOnlyOnSuccessAndSurfacesTheLogSequence() {
        val persistence = MemoryPayloadPersistence()
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir, maxRunLogs = 3)
        val controller = controller(store, { output() })

        controller.start()

        awaitCondition(what = "run reaches Done") { controller.state is RankingRunState.Done }
        val done = controller.state as RankingRunState.Done
        assertEquals(1, done.logSeq)
        assertEquals(2, done.entryCount)
        assertEquals(2, store.load()!!.entries.size)
        assertTrue(File(dir, "ws-r-run-1.log").isFile)
    }

    @Test
    fun runExceptionFailsClosedWithNoSnapshotCommitted() {
        val store = RankingSnapshotStore(MemoryPayloadPersistence(), tempDir(), maxRunLogs = 3)
        val controller = controller(store, { throw IllegalStateException("boom") })

        controller.start()

        awaitCondition(what = "run reaches Failed") { controller.state is RankingRunState.Failed }
        val failed = controller.state as RankingRunState.Failed
        assertTrue("reason must name the failure: ${failed.reason}", failed.reason.contains("boom"))
        assertEquals("a failed run must not commit a snapshot", null, store.load())
    }

    @Test
    fun cancelRejectsTheLateTerminalResultByGeneration() {
        val store = RankingSnapshotStore(MemoryPayloadPersistence(), tempDir(), maxRunLogs = 3)
        val release = CountDownLatch(1)
        val controller = controller(store, {
            release.await()
            output()
        })

        controller.start()
        controller.cancel()
        release.countDown()

        awaitCondition(what = "cancelled run settles at Idle") { controller.state is RankingRunState.Idle }
        assertEquals("a cancelled generation must not commit", null, store.load())

        val restart = controller.start()
        assertTrue("the gate must be free after the cancelled run settles", restart is RankingStartResult.Accepted)
        awaitCondition(what = "restarted run reaches Done") { controller.state is RankingRunState.Done }
        assertEquals(2, store.load()!!.entries.size)
    }

    @Test
    fun storageFailureIsSurfacedAsRunFailureNotDone() {
        val persistence = MemoryPayloadPersistence()
        persistence.failWrites = true
        val store = RankingSnapshotStore(persistence, tempDir(), maxRunLogs = 3)
        val controller = controller(store, { output() })

        controller.start()

        awaitCondition(what = "run reaches Failed") { controller.state is RankingRunState.Failed }
        val failed = controller.state as RankingRunState.Failed
        assertTrue("reason must name the commit failure: ${failed.reason}", failed.reason.contains("commit failed"))
        assertEquals(null, store.load())
    }

    /**
     * TEST-WSR-L2-03 (WS-R-ADV-7, owner report 2026-12-22 «падает в готово»):
     * an aborted run surfaces its abort reason on the terminal state — the UI
     * must never render a policy abort as a plain done — and never commits a
     * ranking snapshot.
     */
    @Test
    fun abortedRunCarriesTheReasonAndNeverCommitsASnapshot() {
        val store = RankingSnapshotStore(MemoryPayloadPersistence(), tempDir(), maxRunLogs = 3)
        val states = java.util.Collections.synchronizedList(mutableListOf<RankingRunState>())
        val controller = controller(store, {
            RankingRunOutput(
                entries = emptyList(),
                reportText = "ABORT LOG line",
                commitSnapshot = false,
                abortedReason = "ENGINE_LISTENER_UNREACHABLE",
                abortedDetail = "127.0.0.1:9 Connection refused (test)",
            )
        }) { states.add(it) }

        assertTrue(controller.start() is RankingStartResult.Accepted)
        awaitCondition(what = "run reaches Done") { states.any { it is RankingRunState.Done } }

        val done = states.filterIsInstance<RankingRunState.Done>().single()
        assertEquals("ENGINE_LISTENER_UNREACHABLE", done.abortedReason)
        assertEquals("127.0.0.1:9 Connection refused (test)", done.abortedDetail)
        assertEquals(0, done.entryCount)
        assertEquals(null, store.load())
    }
}
