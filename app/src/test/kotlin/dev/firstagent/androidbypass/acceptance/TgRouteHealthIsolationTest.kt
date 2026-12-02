package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoPacketFramer
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgApiReply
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
import io.github.firstagentdev.byezapret.TgTransportResources
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.TgWsTransport
import io.github.firstagentdev.byezapret.describeWsFailure
import io.github.firstagentdev.byezapret.isDnsResolutionFailure
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
    fun establishedH2ChannelFailureMidTransferReportsErrorWithoutThrowawayCfWsProbe() {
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
            assertNotNull("Mid-transfer H2 failure must report a cause", summary.error)
            // CT-I04-4.3d as revised: no throwaway CF_WS probe. Recovery is per session, because
            // the failed (dc, domain) is cooled in h2Health by the transport's onRouteFailure, so
            // the next connect() for this dc skips H2 and reaches CF_WS (asserted in
            // TgH2ValidationTest.http429SurfacesNativeErrorWithoutCoolingWhile520CoolsRoute).
            assertEquals("No CF_WS dial may be burned on a probe", 0, cfWsAttempts.get())
            assertEquals(1L, stats.snapshot()["h2_media_failed_recovery_deferred_to_next_session"])
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun dnsResolutionFailureIsNotTlsClassAndDoesNotFlipSchemePreference() {
        val resources = TgTransportResources()
        val preference = TgSchemePreference()
        try {
            val transport = TgH2MediaTransport(
                client = resources.h2HttpClient,
                schemePreference = preference,
            )

            // Deterministic route-class case: a refused TCP connect must stay tlsClass = true,
            // because switching to the other scheme is exactly how it can be repaired.
            val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val refused = transport.preflightReply("http://127.0.0.1:$closedPort/api")
            assertTrue("Expected a transport failure", refused is TgApiReply.TransportFailure)
            assertTrue("A refused connect is route-class", (refused as TgApiReply.TransportFailure).tlsClass)

            // DNS case: name resolution cannot be repaired by switching scheme (CT-I04-4.3c).
            val unresolvable = transport.preflightReply("https://byezapret-unresolvable.invalid/api")
            assumeTrue(
                "Resolver answered for .invalid; the DNS case is not testable on this host",
                unresolvable is TgApiReply.TransportFailure && unresolvable.cause.isDnsResolutionFailure(),
            )
            val dnsFailure = unresolvable as TgApiReply.TransportFailure
            assertFalse("Switching scheme cannot repair name resolution", dnsFailure.tlsClass)
            preference.onTransportFailure(failedSecure = true, tlsClass = dnsFailure.tlsClass)
            assertTrue("Scheme preference must stay on TLS", preference.prefersTls())
        } finally {
            resources.close()
        }
    }

    @Test
    fun dnsFailureClassifierIsPureBoundedAndRejectsTlsErrors() {
        // The classifier that CT-I04-4.3c depends on, with no sockets, no resolver and no
        // TgTransportResources. It is deliberately NOT part of the test above: that one calls
        // assumeTrue when the host's resolver answers for .invalid, and an aborted test would
        // silently skip these deterministic assertions on exactly the hosts where they matter.
        assertTrue(UnknownHostException("nx").isDnsResolutionFailure())
        assertTrue(IOException("wrapped", UnknownHostException("nx")).isDnsResolutionFailure())
        assertFalse(SSLHandshakeException("handshake").isDnsResolutionFailure())
        assertFalse(IOException("plain").isDnsResolutionFailure())
        val noThrowable: Throwable? = null
        assertFalse("A missing throwable is not a DNS failure", noThrowable.isDnsResolutionFailure())

        // The walk is bounded (4 nodes), which is what keeps a long or cyclic OkHttp cause chain
        // from looping forever. Assert both sides of the bound so changing it fails here.
        var withinBound: Throwable = UnknownHostException("deep")
        repeat(3) { withinBound = IOException("wrap$it", withinBound) }
        assertTrue("UnknownHostException inside the bounded walk", withinBound.isDnsResolutionFailure())
        var beyondBound: Throwable = UnknownHostException("deep")
        repeat(5) { beyondBound = IOException("wrap$it", beyondBound) }
        assertFalse("UnknownHostException beyond the bounded walk", beyondBound.isDnsResolutionFailure())
    }

    @Test
    fun wsFailureDescriptionNamesExceptionClassWhenMessageIsNull() {
        // The office Wi-Fi log read "WebSocket stream failed for ws:dc2: null". A null message is
        // the signature of a bare EOFException - a TCP flow cut without a Close frame - and naming
        // the class is what separates that from a reset or a TLS failure (Q43 evidence).
        assertEquals("EOFException", describeWsFailure(EOFException()))
        assertEquals("SocketException", describeWsFailure(SocketException()))
        assertEquals("IOException: boom", describeWsFailure(IOException("boom")))
        assertEquals("no-error", describeWsFailure(null))
    }
}
