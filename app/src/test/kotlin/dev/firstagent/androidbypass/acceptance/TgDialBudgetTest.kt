package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConnectResult
import io.github.firstagentdev.byezapret.TgDirectTcpTransport
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.TgWsTransport
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * TEST-I04-4.4 / CT-I04-4.4: Verifies CF_WS <= 5 dial cap (P0.4), client-EOF cancellation (P0.3),
 * exponential TCP backoff (P0.6), DC-IP overrides in TgDirectTcpTransport (CT-I04-4.4d),
 * DC 203 parity (P2.3), and directWsMediaHosts (P2.1).
 */
class TgDialBudgetTest {

    @Test
    fun cfWsFanoutIsCappedAtFiveAttemptsAcrossTwentyDomains() {
        val domains = (1..20).map { "edge$it.test" }
        val balancer = TgDomainBalancer(domains)
        val dials = AtomicInteger(0)
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = null,
            cfWsConnector = TgUpstreamConnector { _, _ ->
                dials.incrementAndGet()
                throw IOException("timeout")
            },
            directTcpConnector = null,
            cfBalancer = balancer,
        )

        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertTrue(result is TgConnectResult.Failed)
        assertEquals(TgTransportChain.MAX_CF_WS_ATTEMPTS, dials.get())
    }

    @Test
    fun clientCancellationStopsFurtherDialsAndReturnsCancelledReason() {
        val domains = (1..10).map { "edge$it.test" }
        val balancer = TgDomainBalancer(domains)
        val cancelled = AtomicBoolean(false)
        val dials = AtomicInteger(0)
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = null,
            cfWsConnector = TgUpstreamConnector { _, _ ->
                if (dials.incrementAndGet() == 2) {
                    cancelled.set(true)
                }
                throw IOException("slow edge")
            },
            directTcpConnector = null,
            cfBalancer = balancer,
        )

        val result = chain.connect(
            dcIdx = 2,
            isMediaDc = false,
            h2MediaEnabled = false,
            isCancelled = { cancelled.get() },
        )
        assertTrue(result is TgConnectResult.Failed)
        assertEquals(2, dials.get())
        assertTrue((result as TgConnectResult.Failed).reason.contains(TgTransportChain.CANCELLED_REASON))
        assertTrue("Cancellation must be typed, not string-matched", (result as TgConnectResult.Failed).cancelled)
    }

    @Test
    fun tcpBackoffSkipsSecondDialInsideWindowAndRetriesAfterExpiry() {
        var now = 10_000L
        val tcpDials = AtomicInteger(0)
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = null,
            cfWsConnector = null,
            directTcpConnector = TgUpstreamConnector { _, _ ->
                tcpDials.incrementAndGet()
                throw IOException("tcp dropped")
            },
            cfBalancer = TgDomainBalancer(emptyList()),
            clockMs = { now },
        )

        // First dial fails -> 1s backoff.
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals(1, tcpDials.get())

        // Inside 1s window -> skipped.
        now += 500L
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals(1, tcpDials.get())

        // After 1s window -> retried (now 2s backoff).
        now += 600L
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals(2, tcpDials.get())
    }

    @Test
    fun directTcpHonoursDcIpOverridesAndUpstreamDcTable() {
        assertEquals("149.154.167.220", TgDirectTcpTransport.resolveTcpHost(2))
        assertEquals("149.154.167.220", TgDirectTcpTransport.resolveTcpHost(-2))
        assertEquals("149.154.167.220", TgDirectTcpTransport.resolveTcpHost(4))
        assertEquals("149.154.175.50", TgDirectTcpTransport.resolveTcpHost(1))
        assertEquals("149.154.171.5", TgDirectTcpTransport.resolveTcpHost(5))
        assertEquals("91.105.192.100", TgDirectTcpTransport.resolveTcpHost(203))
    }

    @Test
    fun validateTelegramDcMaps203To2AndRejectsInvalidIndices() {
        assertEquals(2, TgWsTransport.validateTelegramDc(203))
        assertEquals(2, TgWsTransport.validateTelegramDc(-203))
        for (invalid in listOf(0, 99, -99)) {
            try {
                TgWsTransport.validateTelegramDc(invalid)
                fail("Expected IOException for DC $invalid")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun directMediaHostsIncludeBothDash1AndPlainWhileCfMediaHasNoDash1() {
        assertEquals(
            listOf("kws4-1.web.telegram.org", "kws4.web.telegram.org"),
            TgWsTransport.directWsMediaHosts(4),
        )
        assertEquals(
            "wss://kws4.edge.test/apiws",
            TgWsTransport.buildEndpointUrl(4, isMedia = true, cfDomain = "edge.test", secure = true),
        )
    }
}
