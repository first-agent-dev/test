package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.HevTelemetrySampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.3 / TEST-I06-1.3: per-field rebase across `fini()` reset and engine-only switch.
 * A decreased counter rebases only that field; an engine-only switch rebases all fields
 * without TUN recreation; negative rates are never published.
 */
class HevTelemetryDeltaTest {

    @Test
    fun rebasesEachAtomicCounterAcrossFiniResetAndEngineOnlySwitch() {
        val sampler = HevTelemetrySampler()
        // First sample is the baseline: no delta yet.
        assertNull(sampler.sample(longArrayOf(10, 100, 5, 50), elapsedMs = 1_000L))
        val first = sampler.sample(longArrayOf(12, 150, 7, 90), elapsedMs = 6_000L)
        assertNotNull(first)
        assertEquals(2L, first!!.txPackets)
        assertEquals(50L, first.txBytes)
        assertEquals(2L, first.rxPackets)
        assertEquals(40L, first.rxBytes)
        assertEquals(5_000L, first.intervalMs)
        assertTrue(first.rebasedFields.isEmpty())

        // fini() resets only some counters in this sample: each decreased field rebases
        // independently to zero delta, the others keep their cumulative delta.
        val afterFini = sampler.sample(longArrayOf(1, 160, 7, 0), elapsedMs = 11_000L)
        assertNotNull(afterFini)
        assertEquals(0L, afterFini!!.txPackets)
        assertEquals(10L, afterFini.txBytes)
        assertEquals(0L, afterFini.rxPackets)
        assertEquals(0L, afterFini.rxBytes)
        assertEquals(setOf("txPackets", "rxBytes"), afterFini.rebasedFields)
        assertTrue("negative rates are never published", afterFini.txPackets >= 0 && afterFini.rxBytes >= 0)

        // Engine-only switch without TUN recreation: the next sample is a fresh baseline
        // for every field even though the native counters kept counting.
        val switchBaseline = sampler.sample(longArrayOf(100, 1_000, 100, 1_000), elapsedMs = 16_000L, engineOnlySwitch = true)
        assertNotNull(switchBaseline)
        assertEquals(0L, switchBaseline!!.txPackets)
        assertEquals(0L, switchBaseline.txBytes)
        assertEquals(0L, switchBaseline.rxPackets)
        assertEquals(0L, switchBaseline.rxBytes)
        assertEquals(setOf("txPackets", "txBytes", "rxPackets", "rxBytes"), switchBaseline.rebasedFields)

        val afterSwitch = sampler.sample(longArrayOf(103, 1_100, 101, 1_050), elapsedMs = 21_000L)
        assertNotNull(afterSwitch)
        assertEquals(3L, afterSwitch!!.txPackets)
        assertEquals(100L, afterSwitch.txBytes)
        assertEquals(1L, afterSwitch.rxPackets)
        assertEquals(50L, afterSwitch.rxBytes)
    }
}
