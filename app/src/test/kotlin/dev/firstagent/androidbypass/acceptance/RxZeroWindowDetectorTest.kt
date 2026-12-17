package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DpiTelemetryJournal
import io.github.firstagentdev.byezapret.HevTelemetryDelta
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RxZeroPhase
import io.github.firstagentdev.byezapret.RxZeroWindowDetector
import io.github.firstagentdev.byezapret.RxZeroWindowEvent
import io.github.firstagentdev.byezapret.RxZeroWindowVoidReason
import io.github.firstagentdev.byezapret.SilenceClass
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import io.github.firstagentdev.byezapret.TelemetryPersistScheduler
import io.github.firstagentdev.byezapret.rxZeroWindowTelemetryEvent
import io.github.firstagentdev.byezapret.rxZeroWindowTxId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CT-I06-1.6 / TEST-I06-1.6: rx-zero requires 3 consecutive zero-rx intervals after the
 * baseline and emits edge-only silence events. Idle (no traffic) is separated from
 * TX_WITHOUT_RX; neither is a proven stall and neither triggers any action.
 */
class RxZeroWindowDetectorTest {

    private fun delta(txPackets: Long, txBytes: Long, rxPackets: Long, rxBytes: Long) = HevTelemetryDelta(
        txPackets = txPackets,
        txBytes = txBytes,
        rxPackets = rxPackets,
        rxBytes = rxBytes,
        intervalMs = 5_000L,
        rebasedFields = emptySet(),
    )

    @Test
    fun requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx() {
        val detector = RxZeroWindowDetector()
        // Baseline sample: no interval yet.
        assertNull(detector.onSample(delta(10, 1_000, 10, 1_000), nowMs = 0L))
        // Two zero-rx intervals are not enough.
        assertNull(detector.onSample(delta(0, 0, 0, 0), nowMs = 5_000L))
        assertNull(detector.onSample(delta(0, 0, 0, 0), nowMs = 10_000L))
        // The third consecutive zero-rx interval opens an idle window (edge-only).
        val started = detector.onSample(delta(0, 0, 0, 0), nowMs = 15_000L)
        assertEquals(RxZeroPhase.STARTED, started!!.phase)
        assertEquals(SilenceClass.NO_TRAFFIC, started.silenceClass)
        assertEquals(3, started.zeroIntervals)
        // Still zero: no duplicate STARTED.
        assertNull(detector.onSample(delta(0, 0, 0, 0), nowMs = 20_000L))
        // Traffic resumes: one ENDED edge.
        val ended = detector.onSample(delta(1, 100, 1, 100), nowMs = 25_000L)
        assertEquals(RxZeroPhase.ENDED, ended!!.phase)
        assertEquals(SilenceClass.NO_TRAFFIC, ended.silenceClass)
        assertEquals(4, ended.zeroIntervals)

        // TX without RX is a different silence class.
        val txDetector = RxZeroWindowDetector()
        assertNull(txDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(txDetector.onSample(delta(2, 200, 0, 0), nowMs = 5_000L))
        assertNull(txDetector.onSample(delta(2, 200, 0, 0), nowMs = 10_000L))
        val txStarted = txDetector.onSample(delta(2, 200, 0, 0), nowMs = 15_000L)
        assertEquals(SilenceClass.TX_WITHOUT_RX, txStarted!!.silenceClass)

        // Packets without bytes are quiescent, not idle and not TX_WITHOUT_RX.
        val quietDetector = RxZeroWindowDetector()
        assertNull(quietDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(quietDetector.onSample(delta(1, 0, 0, 0), nowMs = 5_000L))
        assertNull(quietDetector.onSample(delta(1, 0, 0, 0), nowMs = 10_000L))
        val quietStarted = quietDetector.onSample(delta(1, 0, 0, 0), nowMs = 15_000L)
        assertEquals(SilenceClass.OTHER_QUIESCENT, quietStarted!!.silenceClass)

        // CT-I06-1.6 regression: packet counters do not defeat the zero-RX-BYTES trigger.
        // Packets with no byte payload remain honestly classified as OTHER_QUIESCENT.
        val packetOnlyDetector = RxZeroWindowDetector()
        assertNull(packetOnlyDetector.onSample(delta(1, 100, 1, 100), nowMs = 0L))
        assertNull(packetOnlyDetector.onSample(delta(0, 0, 2, 0), nowMs = 5_000L))
        assertNull(packetOnlyDetector.onSample(delta(0, 0, 1, 0), nowMs = 10_000L))
        val packetOnlyStarted = packetOnlyDetector.onSample(delta(0, 0, 1, 0), nowMs = 15_000L)
        assertEquals(RxZeroPhase.STARTED, packetOnlyStarted!!.phase)
        assertEquals(SilenceClass.OTHER_QUIESCENT, packetOnlyStarted.silenceClass)

        // A gap resets the streak: two intervals after the gap are not enough.
        val gapDetector = RxZeroWindowDetector()
        assertNull(gapDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 5_000L))
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 10_000L))
        gapDetector.onGap(nowMs = 15_000L)
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 20_000L))
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 25_000L))

        // F6: an open observation is closed explicitly when continuity is lost.
        val voidedByGap = RxZeroWindowDetector()
        assertNull(voidedByGap.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        repeat(3) { index ->
            voidedByGap.onSample(delta(0, 0, 0, 0), nowMs = 5_000L * (index + 1))
        }
        val gapEnd = voidedByGap.onGap(nowMs = 20_000L)
        assertEquals(RxZeroPhase.ENDED, gapEnd!!.phase)
        assertEquals(RxZeroWindowVoidReason.GAP, gapEnd.voided)
        assertEquals(15_000L, gapEnd.startedAtMs)
        assertEquals(20_000L, gapEnd.endedAtMs)
        assertEquals(3, gapEnd.zeroIntervals)
        assertNull("one gap closes an open window only once", voidedByGap.onGap(nowMs = 25_000L))

        // Rebase also terminates the prior window; it never fabricates a traffic recovery.
        val voidedByRebase = RxZeroWindowDetector()
        assertNull(voidedByRebase.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        repeat(3) { index ->
            voidedByRebase.onSample(delta(0, 0, 0, 0), nowMs = 5_000L * (index + 1))
        }
        val rebaseEnd = voidedByRebase.onSample(
            delta(0, 0, 0, 0).copy(rebasedFields = setOf("rxBytes")),
            nowMs = 20_000L,
        )
        assertEquals(RxZeroPhase.ENDED, rebaseEnd!!.phase)
        assertEquals(RxZeroWindowVoidReason.REBASE, rebaseEnd.voided)
        assertEquals(20_000L, rebaseEnd.endedAtMs)

        val voidedByReset = RxZeroWindowDetector()
        assertNull(voidedByReset.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        repeat(3) { index ->
            voidedByReset.onSample(delta(0, 0, 0, 0), nowMs = 5_000L * (index + 1))
        }
        assertEquals(RxZeroWindowVoidReason.RESET, voidedByReset.reset(nowMs = 20_000L)!!.voided)

        val voidedByBaseline = RxZeroWindowDetector()
        assertNull(voidedByBaseline.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        repeat(3) { index ->
            voidedByBaseline.onSample(delta(0, 0, 0, 0), nowMs = 5_000L * (index + 1))
        }
        assertEquals(
            RxZeroWindowVoidReason.RESET,
            voidedByBaseline.onBaseline(nowMs = 20_000L)!!.voided,
        )

        // Distinct windows in one clean segment need distinct idempotency identities.
        // Exercise the same producer mapping used by VpnModeService, not hand-built rows.
        val firstWindowId = rxZeroWindowTxId(runId = 42L, segmentId = 7L, startedAtMs = 15_000L)
        val secondWindowId = rxZeroWindowTxId(runId = 42L, segmentId = 7L, startedAtMs = 35_000L)
        val firstStart = rxZeroWindowTelemetryEvent(
            event = requireNotNull(started),
            runId = 42L,
            segmentId = 7L,
            txId = firstWindowId,
            timestampMs = 15_000L,
        )
        val firstEnd = rxZeroWindowTelemetryEvent(
            event = requireNotNull(gapEnd),
            runId = 42L,
            segmentId = 7L,
            txId = firstWindowId,
            timestampMs = 20_000L,
        )
        val secondStart = rxZeroWindowTelemetryEvent(
            event = RxZeroWindowEvent(
                phase = RxZeroPhase.STARTED,
                silenceClass = SilenceClass.NO_TRAFFIC,
                startedAtMs = 35_000L,
                zeroIntervals = 3,
            ),
            runId = 42L,
            segmentId = 7L,
            txId = secondWindowId,
            timestampMs = 35_000L,
        )
        assertEquals(TelemetryEventType.RX_ZERO_WINDOW_STARTED, firstStart.type)
        assertEquals(TelemetryEventType.RX_ZERO_WINDOW_ENDED, firstEnd.type)
        assertEquals("GAP", firstEnd.payload["voided"])
        assertEquals("replayed edge of one window coalesces", firstStart.idempotencyKey(), firstStart.copy(timestampMs = 16_000L).idempotencyKey())
        assertNotEquals("paired edge types do not collide", firstStart.idempotencyKey(), firstEnd.idempotencyKey())
        assertEquals("one start/end pair shares its opaque window id", firstStart.txId, firstEnd.txId)

        // Prove the actual journal coalescer records a second same-segment window and
        // still deduplicates a replay of the first edge.
        val secondEnd = firstEnd.copy(timestampMs = 45_000L, txId = secondWindowId)
        val journal = DpiTelemetryJournal(
            persistence = object : JsonPayloadPersistence {
                override fun read(): String? = null
                override fun write(rawJson: String): Boolean = true
            },
            clock = { 1_000L },
            scheduler = object : TelemetryPersistScheduler {
                override fun scheduleCoalesced(delayMs: Long, task: Runnable) = Unit
                override fun executePromptly(task: Runnable) = Unit
            },
        )
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(firstStart))
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(firstEnd))
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(secondStart))
        assertEquals(TelemetryOfferResult.ACCEPTED, journal.offer(secondEnd))
        assertEquals(
            "replay of one window edge coalesces in the journal",
            TelemetryOfferResult.COALESCED,
            journal.offer(firstStart.copy(timestampMs = 16_000L)),
        )
        assertTrue(journal.flush())
        assertNotEquals("a second window in the same segment remains observable", firstStart.idempotencyKey(), secondStart.idempotencyKey())
        assertEquals("two paired windows remain in the journal", 4, journal.events().size)
    }
}
