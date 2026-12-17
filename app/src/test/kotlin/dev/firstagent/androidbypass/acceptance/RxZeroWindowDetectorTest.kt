package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.DpiTelemetryJournal
import io.github.firstagentdev.byezapret.HevTelemetryDelta
import io.github.firstagentdev.byezapret.JsonPayloadPersistence
import io.github.firstagentdev.byezapret.RxZeroPhase
import io.github.firstagentdev.byezapret.RxZeroVoidReason
import io.github.firstagentdev.byezapret.RxZeroWindowDetector
import io.github.firstagentdev.byezapret.SilenceClass
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.TelemetryOfferResult
import io.github.firstagentdev.byezapret.TelemetryPersistScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.6 / TEST-I06-1.6: rx-zero requires 3 consecutive zero-rx intervals after the
 * baseline and emits edge-only silence events. Idle (no traffic) is separated from
 * TX_WITHOUT_RX; neither is a proven stall and neither triggers any action.
 *
 * Also owns the pairing/identity half of the same contract (CT-I06-1.6 + the
 * idempotency-key clause of CT-I06-1.7): a voided close (gap/rebase/reset) emits exactly
 * one ENDED edge so the journal never keeps a dangling STARTED, and rx rows are keyed by
 * window identity — every silence window inside one segment is recorded, while a
 * re-offer of the same window edge still coalesces.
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

        // F6 (CT-I06-1.6): a gap voids an OPEN window with exactly one voided ENDED
        // edge — the journal/export can never keep a dangling STARTED.
        val voidDetector = RxZeroWindowDetector()
        assertNull(voidDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(voidDetector.onSample(delta(0, 0, 0, 0), nowMs = 5_000L))
        assertNull(voidDetector.onSample(delta(0, 0, 0, 0), nowMs = 10_000L))
        val voidStarted = voidDetector.onSample(delta(0, 0, 0, 0), nowMs = 15_000L)
        assertEquals(RxZeroPhase.STARTED, voidStarted!!.phase)
        val gapEnded = voidDetector.onGap(nowMs = 18_000L)
        assertEquals(RxZeroPhase.ENDED, gapEnded!!.phase)
        assertEquals(RxZeroVoidReason.GAP, gapEnded.voided)
        assertEquals(18_000L, gapEnded.endedAtMs)
        assertNull("a closed window yields no second edge", voidDetector.onGap(nowMs = 19_000L))

        // Rebase (fini / engine-only switch) voids an open window with REBASE.
        val rebaseDetector = RxZeroWindowDetector()
        assertNull(rebaseDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(rebaseDetector.onSample(delta(0, 0, 0, 0), nowMs = 5_000L))
        assertNull(rebaseDetector.onSample(delta(0, 0, 0, 0), nowMs = 10_000L))
        assertEquals(RxZeroPhase.STARTED, rebaseDetector.onSample(delta(0, 0, 0, 0), nowMs = 15_000L)!!.phase)
        val rebaseEnded = rebaseDetector.onSample(
            HevTelemetryDelta(
                txPackets = 0L,
                txBytes = 0L,
                rxPackets = 0L,
                rxBytes = 0L,
                intervalMs = 5_000L,
                rebasedFields = setOf("rxBytes"),
            ),
            nowMs = 18_000L,
        )
        assertEquals(RxZeroPhase.ENDED, rebaseEnded!!.phase)
        assertEquals(RxZeroVoidReason.REBASE, rebaseEnded.voided)

        // reset() (stop/start lifecycle path) also voids an open window instead of
        // silently dropping the pair.
        val resetDetector = RxZeroWindowDetector()
        assertNull(resetDetector.onSample(delta(5, 500, 5, 500), nowMs = 0L))
        assertNull(resetDetector.onSample(delta(0, 0, 0, 0), nowMs = 5_000L))
        assertNull(resetDetector.onSample(delta(0, 0, 0, 0), nowMs = 10_000L))
        assertEquals(RxZeroPhase.STARTED, resetDetector.onSample(delta(0, 0, 0, 0), nowMs = 15_000L)!!.phase)
        val resetEnded = resetDetector.reset(nowMs = 18_000L)
        assertEquals(RxZeroPhase.ENDED, resetEnded!!.phase)
        assertEquals(RxZeroVoidReason.GAP, resetEnded.voided)
        assertEquals(18_000L, resetEnded.endedAtMs)

        // RX window identity (CT-I06-1.6 + CT-I06-1.7 idempotency clause): rx rows are
        // keyed by the window id, not by the segment — every silence window inside one
        // segment is recorded, and a re-offer of the SAME window edge still coalesces.
        val rxJournal = DpiTelemetryJournal(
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
        fun rxWindow(phase: RxZeroPhase, startedAtMs: Long) = TelemetryEvent(
            type = if (phase == RxZeroPhase.STARTED) {
                TelemetryEventType.RX_ZERO_WINDOW_STARTED
            } else {
                TelemetryEventType.RX_ZERO_WINDOW_ENDED
            },
            timestampMs = startedAtMs,
            runId = 7L,
            txId = "rxz-$startedAtMs",
            segmentId = 42L,
            phase = phase.name,
            payload = mapOf("silenceClass" to "NO_TRAFFIC", "intervalCount" to "3"),
        )
        assertEquals(TelemetryOfferResult.ACCEPTED, rxJournal.offer(rxWindow(RxZeroPhase.STARTED, 1_000L)))
        assertEquals(TelemetryOfferResult.ACCEPTED, rxJournal.offer(rxWindow(RxZeroPhase.ENDED, 1_000L)))
        assertEquals(
            "second silence window in the same segment must be recorded",
            TelemetryOfferResult.ACCEPTED,
            rxJournal.offer(rxWindow(RxZeroPhase.STARTED, 9_000L)),
        )
        assertEquals(TelemetryOfferResult.ACCEPTED, rxJournal.offer(rxWindow(RxZeroPhase.ENDED, 9_000L)))
        assertEquals(
            "re-offer of the same window edge still coalesces",
            TelemetryOfferResult.COALESCED,
            rxJournal.offer(rxWindow(RxZeroPhase.STARTED, 1_000L)),
        )
        assertTrue(rxJournal.flush())
        assertEquals(4, rxJournal.events().size)
    }
}
