package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConnectResult
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgLogCensor
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgTransportFallbackTest {

    private fun fakeConn(kind: TgTransportKind, label: String): TgUpstreamConnection =
        object : TgUpstreamConnection {
            override val kind: TgTransportKind = kind
            override val label: String = label
            override fun send(data: ByteArray) {}
            override fun receive(): ByteArray? = null
            override fun close() {}
        }

    @Test
    fun domainBalancerRotatesAppliesCooldownAndRecoversAfterExpiry() {
        var nowMs = 1_000L
        val balancer = TgDomainBalancer(
            domains = listOf("cf1.example.com", "cf2.example.com"),
            cooldownMs = 30_000L,
            clockMs = { nowMs },
        )

        assertEquals("cf1.example.com", balancer.nextAvailable())
        assertEquals("cf2.example.com", balancer.nextAvailable())

        balancer.markFailure("cf1.example.com")
        assertEquals("cf2.example.com", balancer.nextAvailable())
        assertEquals("cf2.example.com", balancer.nextAvailable())

        balancer.markFailure("cf2.example.com")
        assertNull(balancer.nextAvailable())

        nowMs += 30_000L
        assertEquals(2, balancer.snapshotAvailableCount())
        assertEquals("cf1.example.com", balancer.nextAvailable())
    }

    @Test
    fun mainDcFallsBackFromDirectWsToCfBalancerThenToDirectTcp() {
        var nowMs = 10_000L
        val balancer = TgDomainBalancer(
            domains = listOf("edge-a.example.net", "edge-b.example.net"),
            cooldownMs = 30_000L,
            clockMs = { nowMs },
        )
        val triedCfDomains = mutableListOf<String?>()

        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { _, _ -> error("H2 must not be called for main DC") },
            directWsConnector = TgUpstreamConnector { _, _ -> throw IOException("WS blocked") },
            cfWsConnector = TgUpstreamConnector { _, domain ->
                triedCfDomains += domain
                if (domain == "edge-a.example.net") throw IOException("edge-a reset")
                fakeConn(TgTransportKind.CF_WS, "cf:$domain")
            },
            directTcpConnector = TgUpstreamConnector { _, _ -> fakeConn(TgTransportKind.DIRECT_TCP, "tcp") },
            cfBalancer = balancer,
        )

        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = true)
        assertTrue(result is TgConnectResult.Connected)
        val connected = result as TgConnectResult.Connected
        assertEquals(TgTransportKind.CF_WS, connected.connection.kind)
        assertEquals("cf:edge-b.example.net", connected.connection.label)
        assertEquals(listOf("edge-a.example.net", "edge-b.example.net"), triedCfDomains)
        assertEquals(1, balancer.snapshotAvailableCount()) // edge-a is in cooldown
    }

    @Test
    fun mediaDcAttemptsH2ThenDirectWsThenCfWsOnFailure() {
        val balancer = TgDomainBalancer(domains = listOf("media-cf.example.org"))
        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { _, _ -> throw IOException("HTTP/2 not supported") },
            directWsConnector = TgUpstreamConnector { _, _ -> throw IOException("Direct WS blocked") },
            cfWsConnector = TgUpstreamConnector { dc, domain -> fakeConn(TgTransportKind.CF_WS, "cf-ws:$dc:$domain") },
            directTcpConnector = null,
            cfBalancer = balancer,
        )

        val result = chain.connect(dcIdx = -4, isMediaDc = true, h2MediaEnabled = true)
        assertTrue(result is TgConnectResult.Connected)
        val connected = result as TgConnectResult.Connected
        assertEquals(TgTransportKind.CF_WS, connected.connection.kind)
        assertEquals(
            listOf(TgTransportKind.H2_MEDIA, TgTransportKind.DIRECT_WS, TgTransportKind.CF_WS),
            connected.attempts.map { it.kind },
        )
        assertFalse(connected.attempts[0].succeeded)
        assertFalse(connected.attempts[1].succeeded)
        assertTrue(connected.attempts[2].succeeded)
    }

    @Test
    fun mediaDcPrefersH2MediaOverDirectWsWhenH2Succeeds() {
        val balancer = TgDomainBalancer(domains = listOf("media-cf.example.org"))
        var directWsCalled = false
        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { dc, domain -> fakeConn(TgTransportKind.H2_MEDIA, "h2:$dc:$domain") },
            directWsConnector = TgUpstreamConnector { _, _ ->
                directWsCalled = true
                fakeConn(TgTransportKind.DIRECT_WS, "ws:should-not-be-called")
            },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = balancer,
        )

        val result = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = true)
        assertTrue(result is TgConnectResult.Connected)
        val connected = result as TgConnectResult.Connected
        assertEquals(TgTransportKind.H2_MEDIA, connected.connection.kind)
        assertEquals(listOf(TgTransportKind.H2_MEDIA), connected.attempts.map { it.kind })
        assertFalse("DIRECT_WS should not be dialled when H2_MEDIA succeeds for media DC", directWsCalled)
    }

    @Test
    fun connectStopsStartingNewRungsWhenMaxConnectBudgetIsExhausted() {
        var nowMs = 1_000L
        var cfAttempts = 0
        var tcpCalled = false
        val balancer = TgDomainBalancer(
            domains = listOf("d1.example.org", "d2.example.org", "d3.example.org"),
            clockMs = { nowMs },
        )
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                nowMs += 20_000L
                throw IOException("Direct WS timeout")
            },
            cfWsConnector = TgUpstreamConnector { _, _ ->
                cfAttempts++
                nowMs += 20_000L
                throw IOException("CF WS timeout")
            },
            directTcpConnector = TgUpstreamConnector { _, _ ->
                tcpCalled = true
                fakeConn(TgTransportKind.DIRECT_TCP, "tcp")
            },
            cfBalancer = balancer,
            clockMs = { nowMs },
            maxConnectBudgetMs = TgTransportChain.DEFAULT_MAX_CONNECT_BUDGET_MS,
        )

        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertTrue(result is TgConnectResult.Failed)
        assertEquals("Should stop after first CF_WS attempt exceeds 35s budget", 1, cfAttempts)
        assertFalse("DIRECT_TCP must not start once 35s connect budget is exhausted", tcpCalled)
    }

    @Test
    fun fullFailureFallsBackToTcpOrReturnsCensoredErrorWithoutLeakingSecretsOrDomains() {
        val secret = "0123456789abcdef0123456789abcdef"
        val sensitiveDomain = "secret-cf.example.net"
        val balancer = TgDomainBalancer(domains = listOf(sensitiveDomain))

        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> throw IOException("WS failed secret=$secret") },
            cfWsConnector = TgUpstreamConnector { _, _ -> throw IOException("CF $sensitiveDomain timeout") },
            directTcpConnector = TgUpstreamConnector { _, _ -> throw IOException("TCP $sensitiveDomain secret=dd$secret") },
            cfBalancer = balancer,
            secretsToCensor = listOf(secret),
            sensitiveDomains = listOf(sensitiveDomain),
        )

        val result = chain.connect(dcIdx = 1, isMediaDc = false, h2MediaEnabled = false)
        assertTrue(result is TgConnectResult.Failed)
        val failed = result as TgConnectResult.Failed
        assertEquals(
            listOf(TgTransportKind.DIRECT_WS, TgTransportKind.CF_WS, TgTransportKind.DIRECT_TCP),
            failed.attempts.map { it.kind },
        )
        assertFalse("Secret leaked: ${failed.reason}", failed.reason.contains(secret))
        assertFalse("Domain leaked: ${failed.reason}", failed.reason.contains(sensitiveDomain))
        assertTrue(failed.reason.contains(TgLogCensor.REDACTED_DOMAIN))
    }

    @Test
    fun h2MediaFailureDoesNotPoisonCfBalancerForCfWsFallback() {
        val balancer = TgDomainBalancer(domains = listOf("cf-only-ws.example.org"))
        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { _, _ -> throw IOException("H2 unsupported") },
            directWsConnector = TgUpstreamConnector { _, _ -> throw IOException("Direct WS blocked") },
            cfWsConnector = TgUpstreamConnector { _, domain ->
                fakeConn(TgTransportKind.CF_WS, "cf:$domain")
            },
            directTcpConnector = null,
            cfBalancer = balancer,
        )

        val result = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = true)
        assertTrue(result is TgConnectResult.Connected)
        val connected = result as TgConnectResult.Connected
        assertEquals(TgTransportKind.CF_WS, connected.connection.kind)
        assertEquals("cf:cf-only-ws.example.org", connected.connection.label)
        assertEquals(1, balancer.snapshotAvailableCount())
    }

    @Test
    fun rejectsUnsupportedTelegramDcIndices() {
        assertEquals(2, io.github.firstagentdev.byezapret.TgWsTransport.validateTelegramDc(-2))
        assertEquals(5, io.github.firstagentdev.byezapret.TgWsTransport.validateTelegramDc(5))
        var rejectedZero = false
        try {
            io.github.firstagentdev.byezapret.TgWsTransport.validateTelegramDc(0)
        } catch (_: IOException) {
            rejectedZero = true
        }
        assertTrue(rejectedZero)

        var rejectedOutOfRange = false
        try {
            io.github.firstagentdev.byezapret.TgWsTransport.validateTelegramDc(99)
        } catch (_: IOException) {
            rejectedOutOfRange = true
        }
        assertTrue(rejectedOutOfRange)
    }

    @Test
    fun buildsUpstreamCompatibleKwsEndpointUrlsForDirectAndCfProxy() {
        assertEquals(
            "wss://kws2.web.telegram.org/apiws",
            io.github.firstagentdev.byezapret.TgWsTransport.buildEndpointUrl(2, isMedia = false, cfDomain = null, secure = true),
        )
        assertEquals(
            "wss://kws4-1.web.telegram.org/apiws",
            io.github.firstagentdev.byezapret.TgWsTransport.buildEndpointUrl(4, isMedia = true, cfDomain = null, secure = true),
        )
        assertEquals(
            "wss://kws2.edge.example.co.uk/apiws",
            io.github.firstagentdev.byezapret.TgWsTransport.buildEndpointUrl(2, isMedia = false, cfDomain = "edge.example.co.uk", secure = true),
        )
        assertEquals(
            "ws://kws2.edge.example.co.uk/apiws",
            io.github.firstagentdev.byezapret.TgWsTransport.buildEndpointUrl(2, isMedia = true, cfDomain = "edge.example.co.uk", secure = false),
        )
        assertEquals(
            "https://kws4.edge.example.co.uk/api",
            io.github.firstagentdev.byezapret.TgH2MediaTransport.buildApiUrl(4, "edge.example.co.uk", secure = true),
        )
        assertEquals(
            "http://kws2.edge.example.co.uk/api",
            io.github.firstagentdev.byezapret.TgH2MediaTransport.buildApiUrl(2, "edge.example.co.uk", secure = false),
        )

        val v6 = java.net.InetAddress.getByName("2606:4700::1")
        val v4 = java.net.InetAddress.getByName("104.16.0.1")
        val sorted = io.github.firstagentdev.byezapret.TelegramWsDns.prioritizeIpv4(listOf(v6, v4))
        assertEquals(listOf(v4, v6), sorted)
    }
}
