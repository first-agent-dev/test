package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DpiTelemetryJournal
import io.github.firstagentdev.byezapret.FileTelemetryPersistence
import io.github.firstagentdev.byezapret.networkCoverageEvent
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import java.io.File
import java.nio.file.Files
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import io.github.firstagentdev.byezapret.TelemetryPersistScheduler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.7 / TEST-I06-1.7: nonblocking offer, 64+8 bounded queue, per-event byte cap,
 * idempotent keys, 1000-event/2-MiB/30-day ring and payload, self-contained summaries,
 * honest degraded writes (droppedCritical + historyComplete=false, never a false PERSISTED),
 * and F4 (CT-I06-1.7): ≤2 s coalesce window with a prompt terminal lane.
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

    /** Deterministic CT-I06-1.7 persist lanes: records delays, runs only when told. */
    private class ManualScheduler : TelemetryPersistScheduler {
        val coalesced = ArrayDeque<Pair<Long, Runnable>>()
        val prompt = ArrayDeque<Runnable>()
        override fun scheduleCoalesced(delayMs: Long, task: Runnable) {
            coalesced.addLast(delayMs to task)
        }
        override fun executePromptly(task: Runnable) {
            prompt.addLast(task)
        }
        fun runPrompt() {
            while (prompt.isNotEmpty()) prompt.removeFirst().run()
        }
        fun runCoalesced() {
            while (coalesced.isNotEmpty()) coalesced.removeFirst().second.run()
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
        val scheduler = ManualScheduler()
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
            scheduler = scheduler,
        )
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(901)))
        val windowTask = scheduler.coalesced.removeFirst().second
        val writer = Thread { windowTask.run() }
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
        assertTrue("durable payload decodes to no events", DpiTelemetryJournal(persistence, clock = { 1_000L }, scheduler = ManualScheduler()).events().isEmpty())
        assertTrue("in-memory ring remains empty", journal.events().isEmpty())
    }

    @Test
    fun enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites() {
        clearWaitsForInFlightWriterAndLeavesDurableJournalEmpty()
        verifyFileBackedPersistenceBehavior()
        assertTrue(event(90, TelemetryEventType.SWITCH_TRANSITION).isCritical)
        assertTrue(event(91, TelemetryEventType.USER_VOTE).isCritical)
        val persistence = FakePersistence()
        run {
            val journal = DpiTelemetryJournal(persistence, clock = { 1_000L })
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
            val counting = FakePersistence()
            val f9Scheduler = ManualScheduler()
            val coalesceJournal = DpiTelemetryJournal(counting, clock = { 1_000L }, scheduler = f9Scheduler)
            coalesceJournal.offer(event(501))
            coalesceJournal.offer(event(502))
            assertEquals("one persist task covers both queued offers", 1, f9Scheduler.coalesced.size)
            f9Scheduler.runCoalesced()
            assertEquals("one disk tick for both accepted events", 1, counting.writes)
            assertEquals(2, coalesceJournal.events().size)

            // Per-event byte cap: an oversized event is rejected, never truncated mid-string.
            val oversized = TelemetryEvent(
                type = TelemetryEventType.TELEMETRY_HEALTH,
                timestampMs = 1_000L,
                payload = mapOf("blob" to "x".repeat(3_000)),
            )
            assertEquals(TelemetryOfferResult.REJECTED, journal.offer(oversized))
            assertFalse("a rejected event makes diagnostic history incomplete", journal.health().historyComplete)

            val boundedQueue = DpiTelemetryJournal(
                FakePersistence(),
                clock = { 1_000L },
                scheduler = ManualScheduler(),
            )
            repeat(DpiTelemetryJournal.ORDINARY_QUEUE_SLOTS) { index ->
                assertEquals(TelemetryOfferResult.ACCEPTED, boundedQueue.offer(event(800 + index)))
            }
            assertEquals(TelemetryOfferResult.REJECTED, boundedQueue.offer(event(900)))
            assertFalse("ordinary queue overflow is disclosed as incomplete history", boundedQueue.health().historyComplete)

            // Q65 age bound: expiry is exact at the advertised retention floor.
            val ageFloorMs = 10_000L
            val ageJournal = DpiTelemetryJournal(
                FakePersistence(),
                clock = { ageFloorMs + DpiTelemetryJournal.MAX_AGE_MS },
                scheduler = ManualScheduler(),
            )
            assertEquals(TelemetryOfferResult.ACCEPTED, ageJournal.offer(event(11, atMs = ageFloorMs - 1L)))
            assertEquals(TelemetryOfferResult.ACCEPTED, ageJournal.offer(event(12, atMs = ageFloorMs)))
            assertEquals(TelemetryOfferResult.ACCEPTED, ageJournal.offer(event(13, atMs = ageFloorMs + 1L)))
            assertTrue(ageJournal.flush())
            assertEquals(listOf(12L, 13L), ageJournal.events().mapNotNull(TelemetryEvent::runId))

            // Q65 count+byte contract: >1000 near-2-KiB rows retain the newest 1000,
            // and the complete versioned payload (including its JSON envelope) stays ≤2 MiB.
            assertEquals(1_000, DpiTelemetryJournal.MAX_EVENTS)
            assertEquals(2 * 1024 * 1024, DpiTelemetryJournal.MAX_RING_BYTES)
            assertEquals(2 * 1024 * 1024, DpiTelemetryJournal.MAX_PAYLOAD_BYTES)
            val capacityPersistence = FakePersistence()
            val capacityScheduler = ManualScheduler()
            val capacityJournal = DpiTelemetryJournal(
                capacityPersistence,
                clock = { 1_000L },
                scheduler = capacityScheduler,
            )
            repeat(1_100) { index ->
                val candidate = TelemetryEvent(
                    type = TelemetryEventType.TELEMETRY_HEALTH,
                    timestampMs = 1_000L + index,
                    runId = index.toLong() + 1L,
                    payload = mapOf("note" to "x".repeat(1_800)),
                )
                val eventBytes = candidate.serializedBytes()
                assertTrue("near-cap fixture exercises the row byte budget", eventBytes in 1_800..DpiTelemetryJournal.MAX_EVENT_BYTES)
                assertEquals(TelemetryOfferResult.ACCEPTED, capacityJournal.offer(candidate))
                if ((index + 1) % DpiTelemetryJournal.ORDINARY_QUEUE_SLOTS == 0 || index == 1_099) {
                    assertTrue("bounded retained payload persists", capacityJournal.flush())
                }
            }
            assertEquals("ring keeps exactly the newest 1000 rows", 1_000, capacityJournal.events().size)
            assertEquals(101L, capacityJournal.events().first().runId)
            assertEquals(1_100L, capacityJournal.events().last().runId)
            val retainedRingBytes = capacityJournal.events().sumOf(TelemetryEvent::serializedBytes)
            assertTrue("retained near-cap rows exercise the ring byte budget", retainedRingBytes > 1_700_000)
            assertTrue("serialized ring rows stay within 2 MiB", retainedRingBytes <= DpiTelemetryJournal.MAX_RING_BYTES)
            val encodedCapacityPayload = requireNotNull(capacityPersistence.payload)
            val encodedCapacityBytes = encodedCapacityPayload.toByteArray(Charsets.UTF_8).size
            assertTrue("near-cap fixture proves a large retained payload", encodedCapacityBytes > 1_700_000)
            assertTrue("payload including JSON envelope remains within 2 MiB", encodedCapacityBytes <= DpiTelemetryJournal.MAX_PAYLOAD_BYTES)
            val capacityReopened = DpiTelemetryJournal(
                FakePersistence(payload = encodedCapacityPayload),
                clock = { 1_000L },
                scheduler = ManualScheduler(),
            )
            assertEquals("reopen restores all retained near-cap rows", 1_000, capacityReopened.events().size)
            assertEquals(1_100L, capacityReopened.events().last().runId)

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
            val criticalJournal = DpiTelemetryJournal(criticalPersistence, clock = { 1_000L }, scheduler = ManualScheduler())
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
            val corrupt = DpiTelemetryJournal(FakePersistence(payload = "{ broken"), clock = { 1_000L })
            assertTrue(corrupt.events().isEmpty())
            assertTrue(corrupt.health().recovered)
            assertFalse(corrupt.health().historyComplete)
        }
    }

    /** CT-I06-1.7: the production file adapter is bounded, atomic and fail-closed. */
    private fun verifyFileBackedPersistenceBehavior() {
        val root = Files.createTempDirectory("dpi-telemetry-journal").toFile()
        try {
            val journalFile = File(root, "journal.json")
            val persistence = FileTelemetryPersistence(journalFile)
            val journal = DpiTelemetryJournal(persistence, clock = { 1_000L }, scheduler = ManualScheduler())
            assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(700, atMs = 1_000L)))
            assertTrue("file-backed flush must report durable success", journal.flush())
            assertTrue("journal is written under the supplied private directory", journalFile.isFile)
            assertTrue(journalFile.length() <= DpiTelemetryJournal.MAX_PAYLOAD_BYTES)
            assertEquals(
                "unique temporary files are removed after atomic replacement",
                listOf("journal.json"),
                root.listFiles()?.map(File::getName)?.sorted(),
            )

            val reopened = DpiTelemetryJournal(
                FileTelemetryPersistence(journalFile),
                clock = { 1_000L },
                scheduler = ManualScheduler(),
            )
            assertEquals("a fresh journal instance re-observes the durable event", 1, reopened.events().size)
            assertEquals("event-700", reopened.events().single().payload["note"])
            assertTrue("Clear atomically replaces the existing file with an empty journal", reopened.clear())
            assertTrue(
                "the empty journal remains empty after reopening",
                DpiTelemetryJournal(
                    FileTelemetryPersistence(journalFile),
                    clock = { 1_000L },
                    scheduler = ManualScheduler(),
                ).events().isEmpty(),
            )

            journalFile.writeText("{broken", Charsets.UTF_8)
            val corrupt = DpiTelemetryJournal(
                FileTelemetryPersistence(journalFile),
                clock = { 1_000L },
                scheduler = ManualScheduler(),
            )
            assertTrue("corrupt on-disk data is not treated as an empty healthy journal", corrupt.health().recovered)
            assertFalse(corrupt.health().historyComplete)

            journalFile.writeText("x".repeat(DpiTelemetryJournal.MAX_PAYLOAD_BYTES + 1), Charsets.UTF_8)
            val oversized = DpiTelemetryJournal(
                FileTelemetryPersistence(journalFile),
                clock = { 1_000L },
                scheduler = ManualScheduler(),
            )
            assertTrue("oversized disk input recovers fail-closed", oversized.health().recovered)
            assertTrue("oversized disk input yields no partial rows", oversized.events().isEmpty())

            val blocker = File(root, "not-a-directory")
            blocker.writeText("occupied", Charsets.UTF_8)
            val unwritable = FileTelemetryPersistence(File(blocker, "journal.json"))
            assertFalse("failed file creation must be reported, never claimed persisted", unwritable.write("{}"))
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * F4 (CT-I06-1.7): accepted offers coalesce into ONE disk tick inside the ≤2 s
     * window (no per-offer fsync); ENGINE_RUN_TERMINAL takes the prompt lane.
     */
    @Test
    fun coalescesPersistsIntoTheWindowAndFlushesTerminalRowsPromptly() {
        val persistence = FakePersistence()
        val scheduler = ManualScheduler()
        val journal = DpiTelemetryJournal(persistence, clock = { 1_000L }, scheduler = scheduler)

        // Burst: many accepted offers, ONE queued tick, none before the window closes.
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(1)))
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(2)))
        assertEquals("one coalesced persist task for the burst", 1, scheduler.coalesced.size)
        val (delayMs, _) = scheduler.coalesced.first()
        assertTrue("CT-I06-1.7 coalesce window must stay ≤2 s", delayMs in 1..2_000L)
        assertEquals("no disk tick before the window closes", 0, persistence.writes)
        scheduler.runCoalesced()
        assertEquals("one disk tick for the whole burst", 1, persistence.writes)

        // Spaced offer: its own window, still no immediate per-offer tick.
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(3)))
        assertEquals("spaced offer waits for its window", 1, scheduler.coalesced.size)
        assertEquals("still no per-offer disk tick", 1, persistence.writes)
        scheduler.runCoalesced()
        assertEquals(2, persistence.writes)

        // Terminal row: prompt lane persists without waiting for the window.
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(4)))
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(event(5, TelemetryEventType.ENGINE_RUN_TERMINAL)))
        scheduler.runPrompt()
        assertEquals("terminal row persisted promptly", 3, persistence.writes)
        scheduler.runCoalesced()
        assertEquals("superseded window task is a no-op, not a second tick", 3, persistence.writes)
        assertEquals("every accepted row reached the durable ring", 5, journal.events().size)
    }
}
