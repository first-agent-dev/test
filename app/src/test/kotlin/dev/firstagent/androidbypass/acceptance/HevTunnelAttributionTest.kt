package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.HevTunnelSupervisor
import io.github.firstagentdev.byezapret.TunnelEpoch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.2 / TEST-I06-1.2: callback admission validates
 * `(serviceInstanceId, tunnelGeneration, gapEpoch, runId)` on the owner.
 * Stale callbacks across stop/revoke/gap/failed start/recreate/PID restart are rejected.
 */
class HevTunnelAttributionTest {

    @Test
    fun rejectsStaleGapCallbacksAcrossTunnelAndProcessGenerations() {
        val supervisor = HevTunnelSupervisor()
        val epoch = supervisor.onNativeReady(serviceInstanceId = "svc-1", tunnelGeneration = 7L)
        assertEquals(TunnelEpoch("svc-1", 7L), epoch)
        assertEquals(0L, supervisor.gapEpoch)

        // Current epoch + current gap is admitted.
        assertTrue(supervisor.acceptCallback(epoch, gapEpoch = 0L, runId = 42L, expectedRunId = 42L))

        // Foreign tunnel generation is rejected even with the same service instance.
        assertFalse(supervisor.acceptCallback(TunnelEpoch("svc-1", 6L), 0L, 42L, 42L))
        // Foreign process/service instance is rejected.
        assertFalse(supervisor.acceptCallback(TunnelEpoch("svc-2", 7L), 0L, 42L, 42L))
        // Foreign run is rejected.
        assertFalse(supervisor.acceptCallback(epoch, 0L, runId = 41L, expectedRunId = 42L))

        // Opening a switch gap advances the gap epoch; the pre-gap stamp is now stale.
        val gap = supervisor.onGapOpened()
        assertEquals(1L, gap)
        assertFalse("pre-gap callback must be rejected after the gap opened", supervisor.acceptCallback(epoch, 0L, 42L, 42L))
        assertTrue(supervisor.acceptCallback(epoch, gap, 42L, 42L))

        // Closing the gap does not resurrect the old stamp.
        supervisor.onGapClosed()
        assertFalse(supervisor.acceptCallback(epoch, gap, 42L, 42L))
        assertTrue(supervisor.acceptCallback(epoch, supervisor.gapEpoch, 42L, 42L))

        // Stop/revoke/failed start invalidates the tunnel: every old callback is stale.
        supervisor.invalidate()
        assertFalse(supervisor.acceptCallback(epoch, supervisor.gapEpoch, 42L, 42L))

        // A recreated service process gets a new instance id; the old epoch stays stale.
        val recreated = supervisor.onNativeReady(serviceInstanceId = "svc-3", tunnelGeneration = 1L)
        assertFalse(supervisor.acceptCallback(epoch, supervisor.gapEpoch, 42L, 42L))
        assertTrue(supervisor.acceptCallback(recreated, supervisor.gapEpoch, 43L, 43L))
    }
}
