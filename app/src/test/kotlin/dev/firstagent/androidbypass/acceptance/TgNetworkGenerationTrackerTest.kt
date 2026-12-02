package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.GenerationDecision
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgH2MediaTransport
import io.github.firstagentdev.byezapret.TgNetworkGenerationTracker
import io.github.firstagentdev.byezapret.TgRouteHealthStore
import io.github.firstagentdev.byezapret.TgSchemePreference
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportResources
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-I04-4.5 / CT-I04-4.5: Verifies VPN-transport filtering (INV6), unvalidated ignore,
 * 1500 ms debounce, distinct generation ids, and exact reset scope (scheme preference,
 * verifiedApiUrls, directWsBlockedUntil — never per-domain cooldowns).
 */
class TgNetworkGenerationTrackerTest {

    @Test
    fun vpnTransportEventIsIgnoredEvenWhenValidated() {
        val tracker = TgNetworkGenerationTracker()
        assertEquals(
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(hasVpnTransport = true, isValidated = true, nowMs = 1_000L),
        )
    }

    @Test
    fun unvalidatedNonVpnEventIsIgnored() {
        val tracker = TgNetworkGenerationTracker()
        assertEquals(
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(hasVpnTransport = false, isValidated = false, nowMs = 1_000L),
        )
    }

    @Test
    fun burstWithinDebounceWindowYieldsOneNewGenerationAndOneDebounce() {
        val tracker = TgNetworkGenerationTracker(debounceMs = 1_500L)
        val first = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 10_000L)
        val second = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 10_400L)
        assertTrue(first is GenerationDecision.NewGeneration)
        assertEquals(GenerationDecision.Debounce, second)
    }

    @Test
    fun eventsBeyondDebounceWindowYieldDistinctGenerations() {
        val tracker = TgNetworkGenerationTracker(debounceMs = 1_500L)
        val first = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 10_000L)
        val second = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 11_600L)
        assertTrue(first is GenerationDecision.NewGeneration)
        assertTrue(second is GenerationDecision.NewGeneration)
        assertNotEquals(
            (first as GenerationDecision.NewGeneration).id,
            (second as GenerationDecision.NewGeneration).id,
        )
    }

    @Test
    fun newGenerationResetsSchemePreflightAndDirectWsOnlyWhilePreservingDomainCooldowns() {
        var now = 5_000L
        val scheme = TgSchemePreference(initialPrefersTls = true)
        scheme.onTransportFailure(failedSecure = true, tlsClass = true)
        assertFalse(scheme.prefersTls())

        val cfBalancer = TgDomainBalancer(listOf("edge1.test"), clockMs = { now })
        cfBalancer.markFailure("edge1.test")
        assertEquals(0, cfBalancer.snapshotAvailableCount())

        val h2Health = TgRouteHealthStore(clockMs = { now })
        h2Health.markFailure(-2, "edge1.test")
        assertTrue(h2Health.isCooled(-2, "edge1.test"))

        val directDials = AtomicInteger(0)
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                directDials.incrementAndGet()
                throw IOException("blocked on old net")
            },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = cfBalancer,
            clockMs = { now },
            h2Health = h2Health,
        )
        // Put directWs into 60s cooldown on old network.
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals(1, directDials.get())
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("Still cooled before network switch", 1, directDials.get())

        val resources = TgTransportResources()
        try {
            val h2 = TgH2MediaTransport(resources.h2HttpClient, schemePreference = scheme)
            val tracker = TgNetworkGenerationTracker()
            val decision = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = now)
            assertTrue(decision is GenerationDecision.NewGeneration)
            val genId = (decision as GenerationDecision.NewGeneration).id

            // Apply CT-I04-4.5b reset scope.
            scheme.resetForGeneration(genId)
            h2.clearVerifiedUrls()
            chain.resetDirectWsCooldowns()

            // Scheme preference reset back to TLS.
            assertTrue(scheme.prefersTls())
            assertEquals(genId, scheme.currentGeneration())

            // directWsBlockedUntil cleared -> immediate retry allowed.
            chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
            assertEquals(2, directDials.get())

            // Per-domain cooldowns MUST remain untouched.
            assertEquals(0, cfBalancer.snapshotAvailableCount())
            assertTrue(h2Health.isCooled(-2, "edge1.test"))
        } finally {
            resources.close()
        }
    }

    @Test
    fun sameNetworkHandleCapabilitiesJitterIsIgnoredWhileSwitchTriggersNewGeneration() {
        val tracker = TgNetworkGenerationTracker(debounceMs = 1_500L)
        // Baseline registration on Wi-Fi (handle 101) -> Ignore.
        assertEquals(
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 1_000L, networkHandle = 101L),
        )
        // Signal/bandwidth jitter on the SAME Wi-Fi (handle 101) 5 seconds later -> Ignore.
        assertEquals(
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 6_000L, networkHandle = 101L),
        )
        // Real switch to cellular (handle 202) -> NewGeneration.
        val switchDecision = tracker.onNetworkEvent(hasVpnTransport = false, isValidated = true, nowMs = 8_000L, networkHandle = 202L)
        assertTrue(switchDecision is GenerationDecision.NewGeneration)
    }


    @Test
    fun debouncedSwitchStillRecordsHandleSoLaterJitterIsIgnored() {
        val tracker = TgNetworkGenerationTracker()
        assertEquals(
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(
                hasVpnTransport = false, isValidated = true, nowMs = 1_000L, networkHandle = 11L,
            ),
        )
        val first = tracker.onNetworkEvent(
            hasVpnTransport = false, isValidated = true, nowMs = 5_000L, networkHandle = 22L,
        )
        assertTrue("First real switch must start a generation", first is GenerationDecision.NewGeneration)
        assertEquals(
            GenerationDecision.Debounce,
            tracker.onNetworkEvent(
                hasVpnTransport = false, isValidated = true, nowMs = 5_400L, networkHandle = 33L,
            ),
        )
        assertEquals(
            "Jitter on the debounced network must not look like a fresh switch",
            GenerationDecision.Ignore,
            tracker.onNetworkEvent(
                hasVpnTransport = false, isValidated = true, nowMs = 9_000L, networkHandle = 33L,
            ),
        )
    }
}
