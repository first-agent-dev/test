package io.github.firstagentdev.byezapret

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService

/** Output of one synthetic WS-R run: ranked entries plus the full unredacted log text. */
internal data class RankingRunOutput(
    val entries: List<RankedStrategy>,
    val reportText: String,
    /**
     * False for real probe runs (WS-R L3): only the bounded run log is written,
     * the ranking snapshot payload stays untouched (V-05: the ranking display
     * carries synthetic-run claims; INV5: measurement, not state).
     */
    val commitSnapshot: Boolean = true,
    /**
     * Non-null when the run ended by its own policy before/without scoring
     * (e.g. ENGINE_LISTENER_UNREACHABLE): the log is still committed, but the
     * terminal state must SAY the abort — never present it as a plain «Готово»
     * (WS-R-ADV-7, owner report 2026-12-22: «проверка запускается и падает в
     * готово»).
     */
    val abortedReason: String? = null,
    /** Verbatim probe detail for the abort (WS-R-ADV-9): shown as-is in the status. */
    val abortedDetail: String? = null,
)

internal sealed interface RankingStartResult {
    data class Accepted(val generation: Long) : RankingStartResult

    /** Single-flight rejection: a run is already active; no queueing, no supersession. */
    object Busy : RankingStartResult
}

internal sealed interface RankingRunState {
    object Idle : RankingRunState
    data class Running(val generation: Long) : RankingRunState
    data class Done(val logSeq: Int, val entryCount: Int, val abortedReason: String? = null, val abortedDetail: String? = null) : RankingRunState
    data class Failed(val reason: String) : RankingRunState
}

/**
 * WS-R run owner (TEST-WSR-L2-03; contracts 5-6): single-flight background
 * execution with generation-guarded terminals (engineering contract rule 4).
 *
 * - [start] while running → [RankingStartResult.Busy]; no queue, no parallel runs.
 * - [cancel] (or any stale terminal) rejects the late result by generation: the
 *   snapshot is never committed from an invalidated run, state returns to
 *   [RankingRunState.Idle].
 * - The terminal snapshot commit happens under the same lock as the
 *   staleness check and only on success; storage failure surfaces as
 *   [RankingRunState.Failed], never as [RankingRunState.Done] (rule 5).
 * - Process death before the terminal commit leaves no partial snapshot by
 *   construction (the store only ever sees the one atomic terminal write).
 *
 * Threading: [executor] runs the probe work; [onState] is delivered through
 * [callbackExecutor] (main-thread Handler in production, direct in tests). No
 * coroutines — callback-owner contract (appendix §4.1).
 */
internal class RankingRunController(
    private val executor: ExecutorService,
    private val callbackExecutor: Executor,
    private val store: RankingSnapshotStore,
    private val runTask: () -> RankingRunOutput,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onState: (RankingRunState) -> Unit = {},
) {

    private val lock = Object()
    private var activeGeneration = 0L
    private var generationCounter = 0L
    private var cancelRequested = false

    @Volatile
    var state: RankingRunState = RankingRunState.Idle
        private set

    fun start(): RankingStartResult {
        val generation: Long
        synchronized(lock) {
            if (activeGeneration != 0L) return RankingStartResult.Busy
            generationCounter += 1
            generation = generationCounter
            activeGeneration = generation
            cancelRequested = false
        }
        setState(RankingRunState.Running(generation))
        executor.execute { runGeneration(generation) }
        return RankingStartResult.Accepted(generation)
    }

    /** Marks the active generation cancelled; its late terminal is rejected. */
    fun cancel() {
        synchronized(lock) {
            if (activeGeneration != 0L) cancelRequested = true
        }
    }

    private fun runGeneration(generation: Long) {
        val output = try {
            runTask()
        } catch (t: Throwable) {
            complete(generation, RankingRunState.Failed("run failed: ${t.message ?: t.javaClass.simpleName}"))
            return
        }
        val snapshot = RankingSnapshot(clock(), output.entries)
        var commitResult: RankingCommitResult? = null
        synchronized(lock) {
            if (generation == activeGeneration && !cancelRequested) {
                commitResult = if (output.commitSnapshot) {
                    store.commit(snapshot, output.reportText)
                } else {
                    store.appendRunLog(output.reportText)
                }
            }
        }
        when (val result = commitResult) {
            null -> complete(generation, RankingRunState.Idle)
            is RankingCommitResult.Committed ->
                complete(generation, RankingRunState.Done(result.logSeq, output.entries.size, output.abortedReason, output.abortedDetail))
            is RankingCommitResult.Failed ->
                complete(generation, RankingRunState.Failed("commit failed: ${result.reason}"))
        }
    }

    private fun complete(generation: Long, next: RankingRunState) {
        synchronized(lock) {
            if (generation == activeGeneration) {
                activeGeneration = 0L
                cancelRequested = false
            }
        }
        setState(next)
    }

    private fun setState(next: RankingRunState) {
        state = next
        callbackExecutor.execute { onState(next) }
    }
}
