package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.HevTelemetryDelta
import io.github.firstagentdev.byezapret.RxZeroPhase
import io.github.firstagentdev.byezapret.RxZeroWindowDetector
import io.github.firstagentdev.byezapret.SilenceClass
import org.junit.Assert.assertEquals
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
        gapDetector.onGap()
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 20_000L))
        assertNull(gapDetector.onSample(delta(0, 0, 0, 0), nowMs = 25_000L))
    }
}
