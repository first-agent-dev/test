package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.BasicNetworkContext
import io.github.firstagentdev.byezapret.NetworkCoverage
import io.github.firstagentdev.byezapret.NetworkSessionTracker
import io.github.firstagentdev.byezapret.NetworkTransition
import io.github.firstagentdev.byezapret.NetworkTransportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I06-1.1 / TEST-I06-1.1: BASIC_V1 tracker is telemetry-only — it stores the ordered
 * callback arguments of an own-UID default-network callback (never synchronous getters),
 * exposes a process-scoped epoch, discloses PENDING/UNKNOWN coverage until the initial
 * callback sequence completes, and treats loss/change as segment close/rebase boundaries.
 */
class NetworkSessionTrackerTest {

    @Test
    fun publishesCallbackOrderedBasicEpochAndClosesSegmentsOnNetworkChange() {
        val tracker = NetworkSessionTracker()
        assertEquals("BASIC_V1", NetworkSessionTracker.SCHEMA)
        assertEquals(0L, tracker.epoch)
        assertEquals(NetworkCoverage.PENDING, tracker.coverage)
        assertNull("no context before the first callback", tracker.context)
        assertFalse("initial callbacks cannot be complete before onAvailable", tracker.initialCallbacksComplete())

        // onAvailable opens the session epoch but coverage stays PENDING until the ordered
        // capabilities + link callbacks arrive (no synchronous getters are used as truth).
        val available = tracker.onAvailable("net-a", elapsedMs = 1_000L)
        assertEquals(1L, available.epoch)
        assertEquals(NetworkTransition.AWAITING_INITIAL, available.transition)
        assertEquals(NetworkCoverage.PENDING, available.coverage)
        val afterAvailable = available.context
        assertTrue(afterAvailable != null)
        assertEquals("BASIC_V1", afterAvailable!!.schema)
        assertEquals("net-a", afterAvailable.networkKey)
        assertFalse("capabilities not observed yet", afterAvailable.capabilitiesObserved)
        assertFalse("link not observed yet", afterAvailable.linkObserved)
        assertFalse(afterAvailable.isComplete)

        // Capabilities callback carries the typed transport flags — epoch does NOT move.
        val capabilities = tracker.onCapabilitiesChanged(
            networkKey = "net-a",
            transports = setOf(NetworkTransportKind.WIFI),
            validated = true,
            captivePortal = false,
            metered = false,
        )
        assertEquals(1L, capabilities.epoch)
        assertEquals(NetworkTransition.CAPABILITIES_UPDATED, capabilities.transition)
        assertEquals(NetworkCoverage.PENDING, capabilities.coverage)
        val withCaps = capabilities.context!!
        assertTrue(withCaps.capabilitiesObserved)
        assertEquals(setOf(NetworkTransportKind.WIFI), withCaps.transports)
        assertEquals(true, withCaps.validated)
        assertEquals(false, withCaps.metered)
        assertEquals(true, withCaps.hasPhysicalUnderlay)

        // Link callback completes the initial sequence → ACTIVE coverage at the same epoch.
        val link = tracker.onLinkPropertiesChanged("net-a", elapsedMs = 1_200L)
        assertEquals(1L, link.epoch)
        assertEquals(NetworkTransition.INITIAL_CALLBACKS_COMPLETE, link.transition)
        assertEquals(NetworkCoverage.ACTIVE, link.coverage)
        assertTrue(link.context!!.isComplete)
        assertTrue(tracker.initialCallbacksComplete())
        assertEquals(listOf("AVAILABLE", "CAPABILITIES", "LINK"), tracker.callbackOrder.take(3))

        // Blocked status is recorded, never bumps the epoch and never closes the session.
        val blocked = tracker.onBlockedStatusChanged("net-a", blocked = true)
        assertEquals(1L, blocked.epoch)
        assertEquals(NetworkTransition.BLOCKED_STATUS, blocked.transition)
        assertEquals(NetworkCoverage.ACTIVE, blocked.coverage)
        assertEquals(true, blocked.context!!.blocked)

        // Foreign-network callbacks are stale and ignored.
        val foreign = tracker.onCapabilitiesChanged(
            networkKey = "net-foreign",
            transports = setOf(NetworkTransportKind.CELLULAR),
            validated = true,
            captivePortal = false,
            metered = true,
        )
        assertEquals(NetworkTransition.IGNORED_STALE, foreign.transition)
        assertEquals(1L, foreign.epoch)
        assertEquals(setOf(NetworkTransportKind.WIFI), tracker.context!!.transports)

        // A different default network while the old one is still "active" is a CHANGE:
        // the epoch moves immediately (segment close/rebase boundary) and the context resets.
        val changed = tracker.onAvailable("net-b", elapsedMs = 5_000L)
        assertEquals(2L, changed.epoch)
        assertEquals(NetworkTransition.SESSION_CHANGED, changed.transition)
        assertEquals(NetworkCoverage.PENDING, changed.coverage)
        assertEquals("net-b", changed.context!!.networkKey)
        assertFalse("transports of the old network must never leak", changed.context!!.capabilitiesObserved)
        assertNotEquals(available.epoch, changed.epoch)

        tracker.onCapabilitiesChanged(
            networkKey = "net-b",
            transports = setOf(NetworkTransportKind.CELLULAR),
            validated = true,
            captivePortal = false,
            metered = true,
        )
        val completeB = tracker.onLinkPropertiesChanged("net-b", elapsedMs = 5_200L)
        assertEquals(2L, completeB.epoch)
        assertEquals(NetworkCoverage.ACTIVE, completeB.coverage)
        assertEquals(true, completeB.context!!.metered)

        // Loss closes the session epoch (close/rebase) and voids the context.
        val lost = tracker.onLost("net-b", elapsedMs = 9_000L)
        assertEquals(3L, lost.epoch)
        assertEquals(NetworkTransition.SESSION_LOST, lost.transition)
        assertEquals(NetworkCoverage.LOST, lost.coverage)
        assertNull(lost.context)
        // Duplicate/late loss for another network is stale: no second epoch bump.
        val lateLost = tracker.onLost("net-b", elapsedMs = 9_100L)
        assertEquals(NetworkTransition.IGNORED_STALE, lateLost.transition)
        assertEquals(3L, lateLost.epoch)

        // Reappearance opens a fresh epoch again.
        val reappeared = tracker.onAvailable("net-c", elapsedMs = 12_000L)
        assertEquals(4L, reappeared.epoch)
        assertEquals(NetworkTransition.AWAITING_INITIAL, reappeared.transition)

        // Mutation oracle: a VPN-only transport set must NOT be classified as ACTIVE physical
        // underlay (own-UID default callback is expected to report the physical network; if a
        // VPN ever appears it is recorded but never accepted as a healthy physical session).
        tracker.onCapabilitiesChanged(
            networkKey = "net-c",
            transports = setOf(NetworkTransportKind.VPN),
            validated = true,
            captivePortal = false,
            metered = null,
        )
        val vpnOnly = tracker.onLinkPropertiesChanged("net-c", elapsedMs = 12_200L)
        assertEquals("VPN-only transport is not physical coverage", NetworkCoverage.UNKNOWN, vpnOnly.coverage)
        assertFalse(vpnOnly.context!!.hasPhysicalUnderlay)
        assertEquals(setOf(NetworkTransportKind.VPN), vpnOnly.context!!.transports)
        assertEquals("epoch still moves only on session boundaries", 4L, vpnOnly.epoch)
        val context: BasicNetworkContext = tracker.context!!
        assertEquals("net-c", context.networkKey)
    }
}
