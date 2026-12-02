package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoPacketFramer
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgConnectResult
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgH2MediaTransport
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgRouteHealthStore
import io.github.firstagentdev.byezapret.TgSchemePreference
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgStats
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.TgWsTransport
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-I04-4.3 / CT-I04-4.3: Verifies isolated H2/CF_WS health stores (P0.8),
 * generation-scoped shared TLS preference (P2.2), and in-session H2->CF_WS fallthrough (P0.7).
 */
class TgRouteHealthIsolationTest {

    private val testSecret = "0123456789abcdef0123456789abcdef"

    private fun dummyConn(kind: TgTransportKind, label: String): TgUpstreamConnection =
        object : TgUpstreamConnection {
            override val kind: TgTransportKind = kind
            override val label: String = label
            override fun send(data: ByteArray) = Unit
            override fun receive(): ByteArray? = null
            override fun close() = Unit
        }

    @Test
    fun h2SuccessDoesNotEraseCfWsCooldownOnSameDomain() {
        var now = 1_000L
        val cfBalancer = TgDomainBalancer(listOf("edge1.test", "edge2.test"), clockMs = { now })
        val h2Health = TgRouteHealthStore(clockMs = { now })

        // CF_WS cools edge1.test for 30s.
        cfBalancer.markFailure("edge1.test")
        assertEquals(1, cfBalancer.snapshotAvailableCount())

        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { _, domain -> dummyConn(TgTransportKind.H2_MEDIA, "h2:$domain") },
            directWsConnector = null,
            cfWsConnector = TgUpstreamConnector { _, domain -> dummyConn(TgTransportKind.CF_WS, "cfws:$domain") },
            directTcpConnector = null,
            cfBalancer = cfBalancer,
            clockMs = { now },
            h2Health = h2Health,
        )

        // H2 succeeds on edge1.test for dc=-2.
        val res = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = true)
        assertTrue(res is TgConnectResult.Connected)

        // CF_WS cooldown on edge1.test must STILL be active (nextAvailable skips edge1.test).
        assertEquals(1, cfBalancer.snapshotAvailableCount())
        assertEquals("edge2.test", cfBalancer.nextAvailable())
    }

    @Test
    fun h2FailureCoolsOnlyH2HealthAndLeavesCfWsBalancerUntouched() {
        var now = 1_000L
        val cfBalancer = TgDomainBalancer(listOf("edge1.test"), clockMs = { now })
        val h2Health = TgRouteHealthStore(clockMs = { now })

        val chain = TgTransportChain(
            h2MediaConnector = TgUpstreamConnector { _, _ -> throw IOException("H2 520") },
            directWsConnector = null,
            cfWsConnector = TgUpstreamConnector { _, domain -> dummyConn(TgTransportKind.CF_WS, "cfws:$domain") },
            directTcpConnector = null,
            cfBalancer = cfBalancer,
            clockMs = { now },
            h2Health = h2Health,
        )

        val res = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = true)
        assertTrue(res is TgConnectResult.Connected)
        assertEquals(TgTransportKind.CF_WS, (res as TgConnectResult.Connected).connection.kind)
        assertTrue("H2 health must be cooled for (dc=2, edge1.test)", h2Health.isCooled(-2, "edge1.test"))
        assertEquals("CF_WS balancer must remain available", 1, cfBalancer.snapshotAvailableCount())
    }

    @Test
    fun sharedSchemePreferenceFlipsOnlyOnTlsClassFailure() {
        val pref = TgSchemePreference(initialPrefersTls = true)

        // Answered HTTP 520 (tlsClass = false) must NOT flip preference.
        pref.onTransportFailure(failedSecure = true, tlsClass = false)
        assertTrue(pref.prefersTls())

        // TLS/route failure (tlsClass = true) flips preference once; both WS and H2 use plain URLs.
        pref.onTransportFailure(failedSecure = true, tlsClass = true)
        assertFalse(pref.prefersTls())
        assertTrue(TgWsTransport.buildEndpointUrl(2, false, "edge.test", pref.prefersTls()).startsWith("ws://"))
        assertTrue(TgH2MediaTransport.buildApiUrl(2, "edge.test", pref.prefersTls()).startsWith("http://"))
    }

    @Test
    fun establishedH2ChannelFailureMidTransferAttemptsCfWsFallthroughOnce() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val cfWsAttempts = AtomicInteger(0)
        val stats = TgStats()
        try {
            val closeLatch = java.util.concurrent.CountDownLatch(1)
            val failingH2 = TgUpstreamConnector { _, _ ->
                object : TgUpstreamConnection {
                    override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
                    override val label: String = "cf-h2-media:dc2"
                    override fun send(data: ByteArray) {
                        throw IOException("CF /api HTTP 520")
                    }
                    override fun receive(): ByteArray? {
                        closeLatch.await(5, TimeUnit.SECONDS)
                        return null
                    }
                    override fun close() {
                        closeLatch.countDown()
                    }
                }
            }
            val countingCfWs = TgUpstreamConnector { _, _ ->
                cfWsAttempts.incrementAndGet()
                throw IOException("CF_WS simulated fail")
            }
            val chain = TgTransportChain(
                h2MediaConnector = failingH2,
                directWsConnector = null,
                cfWsConnector = countingCfWs,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(listOf("edge1.test")),
            )
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = true,
                transportChain = chain,
                relayExecutor = executor,
                stats = stats,
            )

            val clientFuture = executor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, ciphers) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = testSecret,
                        protocolTag = MtprotoProtocolTag.INTERMEDIATE,
                        dcIdx = -2,
                    )
                    val out = client.getOutputStream()
                    out.write(wireInit)
                    val framedPacket = MtprotoPacketFramer.encodeReply(ByteArray(16) { 0x33 }, MtprotoProtocolTag.INTERMEDIATE)
                    out.write(ciphers.first.update(framedPacket))
                    out.flush()
                    client.getInputStream().read()
                }
            }

            val summary = server.accept().use { accepted -> session.handle(accepted) }
            clientFuture.get(5, TimeUnit.SECONDS)

            assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, summary.closedBy)
            assertEquals("Expected exactly 1 CF_WS fallthrough attempt", 1, cfWsAttempts.get())
            assertEquals(1L, stats.snapshot()["h2_cfws_fallthrough_attempts"])
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }
}
