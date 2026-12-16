package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DpiTelemetryJournal
import io.github.firstagentdev.byezapret.networkCoverageEvent
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.7 / TEST-I06-1.7: nonblocking offer, 64+8 bounded queue, per-event byte cap,
 * idempotent keys, 256-event/256-KiB/30-day ring, self-contained summaries, and honest
 * degraded writes (droppedCritical + historyComplete=false, never a false PERSISTED).
 */
class DpiTelemetryJournalTest {

    private class FakePersistence(var payload: String? = null, var failWrites: Boolean = false) : JsonPayloadPersistence {
        var writes = 0
        override fun read(): String? = payload
        override fun write(rawJson: String): Boolean {
            if (failWrites) return false
            writes += 1
            payload = rawJson
            return true
        }
    }

    private fun event(index: Int, type: TelemetryEventType = TelemetryEventType.ENGINE_RUN_READY, atMs: Long = 1_000L) =
        TelemetryEvent(
            type = type,
            timestampMs = atMs,
            runId = index.toLong(),
            segmentId = index.toLong(),
            phase = "READY",
            payload = mapOf("note" to "event-$index"),
        )

    /** CT-I06-1.7 / TEST-I06-1.7: Clear is a durable single-writer fence, not a best-effort side write. */
    private fun clearWaitsForInFlightWriterAndLeavesDurableJournalEmpty() {
        val writeStarted = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val clearEntered = CountDownLatch(1)
        val clearFinished = CountDownLatch(1)
        val queued = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val persistence = object : JsonPayloadPersistence {
            @Volatile var payload: String? = null
            override fun read(): String? = payload
            override fun write(rawJson: String): Boolean {
                if (rawJson.contains("event-901")) {
                    writeStarted.countDown()
                    check(releaseWrite.await(5, TimeUnit.SECONDS))
                }
                payload = rawJson
                return true
            }
        }
        val journal = DpiTelemetryJournal(
            persistence,
            clock = { 1_000L },
            executor = Executor { queued.add(it) },
        )
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(901)))
        val writer = Thread { queued.remove().run() }
        val clearer = Thread {
            clearEntered.countDown()
            journal.clear()
            clearFinished.countDown()
        }
        try {
            writer.start()
            assertTrue("writer entered persistence", writeStarted.await(5, TimeUnit.SECONDS))
            clearer.start()
            assertTrue("clear call entered", clearEntered.await(5, TimeUnit.SECONDS))
            assertFalse("clear must fence the in-flight older snapshot", clearFinished.await(100, TimeUnit.MILLISECONDS))
        } finally {
            releaseWrite.countDown()
        }
        writer.join(5_000)
        clearer.join(5_000)
        assertFalse("writer terminated", writer.isAlive)
        assertFalse("clear terminated", clearer.isAlive)
        assertTrue("durable payload decodes to no events", DpiTelemetryJournal(persistence, clock = { 1_000L }, executor = Executor {}).events().isEmpty())
        assertTrue("in-memory ring remains empty", journal.events().isEmpty())
    }

    @Test
    fun enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites() {
        clearWaitsForInFlightWriterAndLeavesDurableJournalEmpty()
        assertTrue(event(90, TelemetryEventType.SWITCH_TRANSITION).isCritical)
        assertTrue(event(91, TelemetryEventType.USER_VOTE).isCritical)
        val persistence = FakePersistence()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val journal = DpiTelemetryJournal(persistence, clock = { 1_000L }, executor = executor)
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(1)))
            assertTrue(journal.flush())
            assertEquals(1, journal.events().size)
            assertEquals("event-1", journal.events().single().payload["note"])

            // Idempotent duplicate terminal is coalesced, not appended twice.
            val terminal = event(2, TelemetryEventType.ENGINE_RUN_TERMINAL)
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(terminal))
            assertEquals(TelemetryOfferResult.COALESCED, journal.offer(terminal))
            assertTrue(journal.flush())
            assertEquals(2, journal.events().size)

            // F5 (CT-I06-1.7): coverage health rows carry the network-session identity —
            // a later session never coalesces into an earlier session's first row, while
            // a duplicate within the same session still coalesces.
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(networkCoverageEvent("NETWORK_ACTIVE", networkEpoch = 1L, nowMs = 2_000L)))
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(networkCoverageEvent("NETWORK_ACTIVE", networkEpoch = 2L, nowMs = 3_000L)))
            assertEquals(TelemetryOfferResult.COALESCED, journal.offer(networkCoverageEvent("NETWORK_ACTIVE", networkEpoch = 1L, nowMs = 4_000L)))
            assertTrue(journal.flush())

            // F9 (CT-I06-1.7): accepted offers coalesce into ONE scheduled persist —
            // queued offers never enqueue redundant disk ticks.
            val queuedTasks = ArrayDeque<Runnable>()
            val counting = FakePersistence()
            val coalesceJournal = DpiTelemetryJournal(counting, clock = { 1_000L }, executor = Executor { task -> queuedTasks.add(task) })
            coalesceJournal.offer(event(501))
            coalesceJournal.offer(event(502))
            assertEquals("one persist task covers both queued offers", 1, queuedTasks.size)
            queuedTasks.removeFirst().run()
            assertEquals("one disk tick for both accepted events", 1, counting.writes)
            assertEquals(2, coalesceJournal.events().size)

            // Per-event byte cap: an oversized event is rejected, never truncated mid-string.
            val oversized = TelemetryEvent(
                type = TelemetryEventType.TELEMETRY_HEALTH,
                timestampMs = 1_000L,
                payload = mapOf("blob" to "x".repeat(3_000)),
            )
            assertEquals(TelemetryOfferResult.REJECTED, journal.offer(oversized))

            // Ring bound: 300 events keep only the newest 256.
            repeat(5) { batch ->
                repeat(60) { offset ->
                    val index = batch * 60 + offset
                    assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(100 + index, atMs = 1_000L + index)))
                }
                assertTrue(journal.flush())
            }
            assertEquals(256, journal.events().size)
            assertEquals(399L, journal.events().last().runId)

            // Degraded write: persistence failure is reported, never claimed PERSISTED.
            persistence.failWrites = true
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(500)))
            assertFalse(journal.flush())
            val health = journal.health()
            assertFalse(health.historyComplete)
            assertTrue(health.memoryOnly > 0)
            assertFalse("failed Clear must not claim durable deletion", journal.clear())
            assertFalse("failed Clear exposes incomplete persistence truth", journal.health().historyComplete)
            persistence.failWrites = false
            assertTrue("successful Clear resets telemetry-derived rows and health", journal.clear())
            assertTrue(journal.health().historyComplete)
            assertEquals(0L, journal.health().memoryOnly)

            // Critical overflow: when all 72 slots hold critical events, a new critical
            // event is rejected with droppedCritical instead of a false delivery promise.
            val criticalPersistence = FakePersistence()
            val criticalJournal = DpiTelemetryJournal(criticalPersistence, clock = { 1_000L }, executor = java.util.concurrent.Executor { })
            repeat(72) { index ->
                assertEquals(
                    TelemetryOfferResult.ACCEPTED,
                    criticalJournal.offer(event(1_000 + index, TelemetryEventType.ENGINE_RUN_TERMINAL)),
                )
            }
            assertEquals(
                TelemetryOfferResult.REJECTED,
                criticalJournal.offer(event(2_000, TelemetryEventType.ENGINE_RUN_TERMINAL)),
            )
            assertTrue(criticalJournal.health().droppedCritical > 0)
            assertFalse(criticalJournal.health().historyComplete)

            // Corruption recovers to an empty ring and reports JOURNAL_RECOVERED truth.
            val corrupt = DpiTelemetryJournal(FakePersistence(payload = "{ broken"), clock = { 1_000L }, executor = executor)
            assertTrue(corrupt.events().isEmpty())
            assertTrue(corrupt.health().recovered)
            assertFalse(corrupt.health().historyComplete)
        } finally {
            executor.shutdownNow()
        }
    }
}
