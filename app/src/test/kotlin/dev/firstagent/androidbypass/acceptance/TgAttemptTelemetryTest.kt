package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgAttemptDetail
import io.github.firstagentdev.byezapret.TgAttemptStage
import io.github.firstagentdev.byezapret.TgConnectResult
import io.github.firstagentdev.byezapret.TgDialFailure
import io.github.firstagentdev.byezapret.TgDirectMediaHostMode
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgH2MediaTransport
import io.github.firstagentdev.byezapret.TgHttpStageTracker
import io.github.firstagentdev.byezapret.TgLogCensor
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgRouteClass
import io.github.firstagentdev.byezapret.TgSchemePreference
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionLog
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgTransportAttempt
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.TgWsTransport
import io.github.firstagentdev.byezapret.classifyFailureStage
import io.github.firstagentdev.byezapret.classifyWsStage
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import javax.net.SocketFactory
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * TEST-I04-6.1 / CT-I04-6.1: per-dial stage + elapsed timing and the session attempt list.
 *
 * Covers the three questions the 2026-12-02 device runs could not answer: where a dial spent its
 * time (DNS / TCP / TLS / upgrade), which media host was used, and how many dials a session made.
 */
class TgAttemptTelemetryTest {
    private val secret = "0123456789abcdef0123456789abcdef"

    private fun fakeConn(
        kind: TgTransportKind,
        label: String,
        route: TgRouteClass? = null,
        prior: List<TgTransportAttempt> = emptyList(),
    ): TgUpstreamConnection = object : TgUpstreamConnection {
        override val kind: TgTransportKind = kind
        override val label: String = label
        override val route: TgRouteClass? = route
        override val priorAttempts: List<TgTransportAttempt> = prior
        override fun send(data: ByteArray) = Unit
        override fun receive(): ByteArray? = null
        override fun close() = Unit
    }

    // ---------------------------------------------------------------- pure classifiers

    @Test
    fun failureStagesAreClassifiedConservativelyFromExceptionClasses() {
        assertEquals(TgAttemptStage.DNS, classifyFailureStage(UnknownHostException("no dns")))
        assertEquals(TgAttemptStage.TLS, classifyFailureStage(SSLHandshakeException("handshake")))
        assertEquals(TgAttemptStage.TCP, classifyFailureStage(ConnectException("Failed to connect")))
        assertEquals(
            TgAttemptStage.TCP,
            classifyFailureStage(
                ConnectException("Failed to connect").apply { initCause(SocketTimeoutException("connect timed out")) },
            ),
        )
        assertEquals(
            TgAttemptStage.UPGRADE,
            classifyFailureStage(ProtocolException("Expected HTTP 101 response but was '403 Forbidden'")),
        )
        assertEquals(TgAttemptStage.DNS, classifyFailureStage(IOException("wrapped", UnknownHostException("inner"))))
        // Ambiguous failures must stay UNKNOWN instead of guessing a stage.
        assertEquals(TgAttemptStage.UNKNOWN, classifyFailureStage(java.io.EOFException()))
        assertEquals(TgAttemptStage.UNKNOWN, classifyFailureStage(SocketException("Connection reset")))
        assertEquals(TgAttemptStage.UNKNOWN, classifyFailureStage(SocketTimeoutException("read timed out")))
        assertEquals(TgAttemptStage.UNKNOWN, classifyFailureStage(null))
    }

    @Test
    fun webSocketStageIsUpgradeWhenEdgeAnsweredAndUnknownWithoutEvidence() {
        assertEquals(TgAttemptStage.UPGRADE, classifyWsStage(IOException("unexpected end of stream"), 403))
        assertEquals(TgAttemptStage.TLS, classifyWsStage(SSLHandshakeException("bad cert"), null))
        assertEquals(TgAttemptStage.DNS, classifyWsStage(UnknownHostException("kws2"), null))
        assertEquals(TgAttemptStage.UNKNOWN, classifyWsStage(java.io.EOFException(), null))
    }

    @Test
    fun httpStageTrackerFollowsDnsTcpTlsUpgradeReadyAndKeepsStageOnFailure() {
        val client = OkHttpClient()
        val request = Request.Builder().url("https://example.test/api").build()
        val call = client.newCall(request)
        val address = InetSocketAddress("127.0.0.1", 443)
        val tracker = TgHttpStageTracker()

        assertEquals(TgAttemptStage.UNKNOWN, tracker.stage())
        tracker.dnsStart(call, "example.test")
        assertEquals(TgAttemptStage.DNS, tracker.stage())
        tracker.connectStart(call, address, Proxy.NO_PROXY)
        assertEquals(TgAttemptStage.TCP, tracker.stage())
        tracker.secureConnectStart(call)
        assertEquals(TgAttemptStage.TLS, tracker.stage())
        tracker.secureConnectEnd(call, null)
        assertEquals(TgAttemptStage.UPGRADE, tracker.stage())
        tracker.connectEnd(call, address, Proxy.NO_PROXY, Protocol.HTTP_2)
        assertEquals(TgAttemptStage.UPGRADE, tracker.stage())
        tracker.callFailed(call, IOException("boom"))
        assertEquals("A failure keeps the stage that was in progress", TgAttemptStage.UPGRADE, tracker.stage())
        tracker.responseHeadersEnd(
            call,
            Response.Builder().request(request).protocol(Protocol.HTTP_2).code(200).message("OK").build(),
        )
        assertEquals(TgAttemptStage.READY, tracker.stage())
    }

    // ---------------------------------------------------------------- chain bookkeeping

    @Test
    fun chainRecordsElapsedStageAndRouteOfTypedFailure() {
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                Thread.sleep(15L)
                throw TgDialFailure("tls broke", TgAttemptStage.TLS, TgRouteClass.KWS_MAIN)
            },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = TgDomainBalancer(emptyList()),
        )

        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertTrue(result is TgConnectResult.Failed)
        val failed = result as TgConnectResult.Failed
        assertEquals(1, failed.attempts.size)
        val attempt = failed.attempts[0]
        assertEquals(TgTransportKind.DIRECT_WS, attempt.kind)
        assertFalse(attempt.succeeded)
        assertEquals(TgAttemptStage.TLS, attempt.stage)
        assertEquals(TgRouteClass.KWS_MAIN, attempt.route)
        assertTrue("elapsedMs must reflect the dial, got ${attempt.elapsedMs}", attempt.elapsedMs >= 10L)
    }

    @Test
    fun chainFallsBackToExceptionClassificationForUntypedConnectors() {
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> throw UnknownHostException("kws2.web.telegram.org") },
            cfWsConnector = null,
            directTcpConnector = TgUpstreamConnector { _, _ -> throw ConnectException("Failed to connect") },
            cfBalancer = TgDomainBalancer(emptyList()),
        )

        val failed = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false) as TgConnectResult.Failed
        assertEquals(listOf(TgAttemptStage.DNS, TgAttemptStage.TCP), failed.attempts.map { it.stage })
        assertNull(failed.attempts[0].route)
    }

    @Test
    fun chainExpandsSubAttemptsAndCensorsEveryError() {
        val domain = "edge-secret.example.net"
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                throw TgDialFailure(
                    message = "media hosts exhausted",
                    attemptStage = TgAttemptStage.UNKNOWN,
                    attemptRoute = TgRouteClass.KWS_MEDIA,
                    subAttempts = listOf(
                        TgTransportAttempt(
                            TgTransportKind.DIRECT_WS,
                            false,
                            "timeout for kws2-1.$domain secret=$secret",
                            2_501L,
                            TgAttemptStage.UNKNOWN,
                            TgRouteClass.KWS_MEDIA_1,
                        ),
                        TgTransportAttempt(
                            TgTransportKind.DIRECT_WS,
                            false,
                            "failed for kws2.$domain",
                            310L,
                            TgAttemptStage.TLS,
                            TgRouteClass.KWS_MEDIA,
                        ),
                    ),
                )
            },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = TgDomainBalancer(emptyList()),
            secretsToCensor = listOf(secret),
            sensitiveDomains = listOf(domain),
        )

        val failed = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = false) as TgConnectResult.Failed
        assertEquals(2, failed.attempts.size)
        assertEquals(listOf(TgRouteClass.KWS_MEDIA_1, TgRouteClass.KWS_MEDIA), failed.attempts.map { it.route })
        assertEquals(listOf(2_501L, 310L), failed.attempts.map { it.elapsedMs })
        for (attempt in failed.attempts) {
            assertFalse("Domain leaked: ${attempt.error}", attempt.error!!.contains(domain))
            assertFalse("Secret leaked: ${attempt.error}", attempt.error!!.contains(secret))
        }
        assertFalse("Domain leaked: ${failed.reason}", failed.reason.contains(domain))
    }

    @Test
    fun chainKeepsPriorAttemptsOfTheWinningConnection() {
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                fakeConn(
                    kind = TgTransportKind.DIRECT_WS,
                    label = "ws:dc-2",
                    route = TgRouteClass.KWS_MEDIA,
                    prior = listOf(
                        TgTransportAttempt(
                            TgTransportKind.DIRECT_WS,
                            false,
                            "timeout",
                            2_501L,
                            TgAttemptStage.UNKNOWN,
                            TgRouteClass.KWS_MEDIA_1,
                        ),
                    ),
                )
            },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = TgDomainBalancer(emptyList()),
        )

        val connected = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = false) as TgConnectResult.Connected
        assertEquals(2, connected.attempts.size)
        assertFalse(connected.attempts[0].succeeded)
        assertEquals(TgRouteClass.KWS_MEDIA_1, connected.attempts[0].route)
        assertTrue(connected.attempts[1].succeeded)
        assertEquals(TgAttemptStage.READY, connected.attempts[1].stage)
        assertEquals(TgRouteClass.KWS_MEDIA, connected.attempts[1].route)
    }

    // ---------------------------------------------------------------- session propagation

    @Test
    fun sessionSummaryCarriesAttemptsWhenUpstreamConnects() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        try {
            val connector = TgUpstreamConnector { _, _ ->
                fakeConn(TgTransportKind.DIRECT_WS, "ws:dc2", TgRouteClass.KWS_MAIN)
            }
            val chain = TgTransportChain(
                h2MediaConnector = null,
                directWsConnector = connector,
                cfWsConnector = null,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(emptyList()),
            )
            val session = TgRelaySession(
                secretHex = secret,
                h2MediaEnabled = false,
                transportChain = chain,
                relayExecutor = executor,
            )
            val clientFuture = executor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, _) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = secret,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = 2,
                    )
                    client.getOutputStream().write(wireInit)
                    client.getOutputStream().flush()
                    client.getInputStream().read()
                }
            }

            val summary = server.accept().use { accepted -> session.handle(accepted) }
            clientFuture.get(5, TimeUnit.SECONDS)

            assertEquals(1, summary.attempts.size)
            assertTrue(summary.attempts[0].succeeded)
            assertEquals(TgAttemptStage.READY, summary.attempts[0].stage)
            assertEquals(TgRouteClass.KWS_MAIN, summary.attempts[0].route)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun sessionSummaryCarriesAttemptsWhenEveryDialFails() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        try {
            val connector = TgUpstreamConnector { _, _ ->
                throw TgDialFailure("tls broke", TgAttemptStage.TLS, TgRouteClass.KWS_MAIN)
            }
            val chain = TgTransportChain(
                h2MediaConnector = null,
                directWsConnector = connector,
                cfWsConnector = null,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(emptyList()),
            )
            val session = TgRelaySession(
                secretHex = secret,
                h2MediaEnabled = false,
                transportChain = chain,
                relayExecutor = executor,
            )
            val clientFuture = executor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, _) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = secret,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = 2,
                    )
                    client.getOutputStream().write(wireInit)
                    client.getOutputStream().flush()
                    client.getInputStream().read()
                }
            }

            val summary = server.accept().use { accepted -> session.handle(accepted) }
            clientFuture.get(5, TimeUnit.SECONDS)

            assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, summary.closedBy)
            assertEquals(1, summary.attempts.size)
            assertEquals(TgAttemptStage.TLS, summary.attempts[0].stage)
            assertEquals(TgRouteClass.KWS_MAIN, summary.attempts[0].route)
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun sessionLogLineCarriesAttemptsAndNeverLeaksDomainsOrSecrets() {
        val domain = "edge-secret.example.net"
        val summary = TgSessionSummary(
            dcIdx = -2,
            transportKind = TgTransportKind.H2_MEDIA,
            bytesClientToUpstream = 128L,
            bytesUpstreamToClient = 4096L,
            error = "u2c: failed on kws2.$domain",
            closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
            setupMs = 13_179L,
            attempts = listOf(
                TgTransportAttempt(
                    TgTransportKind.DIRECT_WS,
                    false,
                    "WebSocket connect timeout for ws:dc-2",
                    2_501L,
                    TgAttemptStage.UNKNOWN,
                    TgRouteClass.KWS_MEDIA_1,
                ),
                TgTransportAttempt(
                    TgTransportKind.H2_MEDIA,
                    true,
                    null,
                    8_012L,
                    TgAttemptStage.READY,
                    TgRouteClass.CF_TLS,
                ),
            ),
        )

        val line = TgSessionLog.formatLine(summary, 65_000L) { raw ->
            raw?.let { TgLogCensor.censor(it, secrets = listOf(secret), sensitiveDomains = listOf(domain)) }
        }

        assertTrue(line, line.contains("setupMs=13179"))
        assertTrue(line, line.contains("dur=65000ms"))
        assertTrue(
            line,
            line.contains(
                "attempts=[DIRECT_WS/kws_media_1/unknown/2501ms/fail: WebSocket connect timeout for ws:dc-2, " +
                    "H2_MEDIA/cf_tls/ready/8012ms/ok]",
            ),
        )
        assertFalse("Domain leaked: $line", line.contains(domain))
    }

    // ---------------------------------------------------------------- live transports on loopback

    @Test
    fun directMediaWebSocketRecordsOneAttemptPerMediaHost() {
        // Silent server: both media hosts stall inside the handshake budget, which is the
        // 2 x 2.5 s pattern the LTE/Wi-Fi runs showed without being able to attribute it.
        val local = LocalServer { }
        local.start()
        val client = loopbackClient(local.port)
        val transport = TgWsTransport(client, connectTimeoutMs = 300L)
        try {
            transport.connect(-2, null)
            fail("Both media hosts must fail against a silent server")
        } catch (failure: IOException) {
            val detail = failure as TgAttemptDetail
            assertEquals(2, detail.subAttempts.size)
            assertEquals(
                listOf(TgRouteClass.KWS_MEDIA_1, TgRouteClass.KWS_MEDIA),
                detail.subAttempts.map { it.route },
            )
            assertTrue(detail.subAttempts.all { !it.succeeded })
            assertTrue(detail.subAttempts.all { it.stage == TgAttemptStage.UNKNOWN })
            assertTrue(detail.subAttempts.all { it.elapsedMs >= 250L })
            assertTrue(detail.subAttempts.all { it.error!!.contains("timeout") })
        } finally {
            local.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun directMediaHostPinningSelectsOnlyPinnedHostAndLabelsRouteAccurately() {
        assertEquals(
            listOf("kws2-1.web.telegram.org", "kws2.web.telegram.org"),
            TgDirectMediaHostMode.DEFAULT.selectHosts(2),
        )
        assertEquals(listOf("kws2-1.web.telegram.org"), TgDirectMediaHostMode.PIN_A_MEDIA_1.selectHosts(2))
        assertEquals(listOf("kws2.web.telegram.org"), TgDirectMediaHostMode.PIN_B_MEDIA_BASE.selectHosts(2))
        assertEquals(emptyList<String>(), TgDirectMediaHostMode.SKIP_DIRECT_MEDIA.selectHosts(2))
        assertEquals(TgDirectMediaHostMode.PIN_A_MEDIA_1, TgDirectMediaHostMode.parseOrDefault("pin_a\n"))
        assertEquals(TgDirectMediaHostMode.PIN_B_MEDIA_BASE, TgDirectMediaHostMode.parseOrDefault("PIN_B"))
        assertEquals(TgDirectMediaHostMode.SKIP_DIRECT_MEDIA, TgDirectMediaHostMode.parseOrDefault("SKIP_DIRECT_MEDIA"))
        assertEquals(TgDirectMediaHostMode.DEFAULT, TgDirectMediaHostMode.parseOrDefault(null))
        assertEquals(TgDirectMediaHostMode.DEFAULT, TgDirectMediaHostMode.parseOrDefault("unknown"))

        val local = LocalServer { }
        local.start()
        val client = loopbackClient(local.port)
        try {
            val pinB = TgWsTransport(
                client = client,
                connectTimeoutMs = 200L,
                directMediaHostMode = TgDirectMediaHostMode.PIN_B_MEDIA_BASE,
            )
            try {
                pinB.connect(-2, null)
                fail("PIN_B must fail against silent server")
            } catch (failure: IOException) {
                val detail = failure as TgAttemptDetail
                assertEquals(1, detail.subAttempts.size)
                assertEquals(TgRouteClass.KWS_MEDIA, detail.subAttempts[0].route)
            }

            val pinA = TgWsTransport(
                client = client,
                connectTimeoutMs = 200L,
                directMediaHostMode = TgDirectMediaHostMode.PIN_A_MEDIA_1,
            )
            try {
                pinA.connect(-2, null)
                fail("PIN_A must fail against silent server")
            } catch (failure: IOException) {
                val detail = failure as TgAttemptDetail
                assertEquals(1, detail.subAttempts.size)
                assertEquals(TgRouteClass.KWS_MEDIA_1, detail.subAttempts[0].route)
            }
        } finally {
            local.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun cloudflareWebSocketKeepsFailedTlsDialAndReportsPlainRouteOnSuccess() {
        val local = LocalServer { socket ->
            try {
                val input = socket.getInputStream()
                val firstByte = input.read()
                if (firstByte == 0x16) {
                    // TLS ClientHello against a plain socket: fail the dial fast.
                    socket.close()
                } else {
                    val headers = readHttpHeaders(input, firstByte)
                    val key = headers["sec-websocket-key"]
                        ?: throw IOException("Missing Sec-WebSocket-Key")
                    val accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1").digest(
                            (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII),
                        ),
                    )
                    val output = socket.getOutputStream()
                    output.write(
                        (
                            "HTTP/1.1 101 Switching Protocols\r\n" +
                                "Upgrade: websocket\r\n" +
                                "Connection: Upgrade\r\n" +
                                "Sec-WebSocket-Accept: $accept\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII),
                    )
                    output.flush()
                    // Hold the upgraded socket open until the client closes it.
                    while (input.read(ByteArray(1024)) >= 0) {
                        // drain
                    }
                }
            } catch (_: IOException) {
            }
        }
        local.start()
        val client = loopbackClient(local.port)
        val transport = TgWsTransport(
            client = client,
            connectTimeoutMs = 2_000L,
            schemePreference = TgSchemePreference(initialPrefersTls = true),
        )
        try {
            val connection = transport.connect(2, "edge.test")
            assertEquals(TgRouteClass.CF_PLAIN, connection.route)
            assertEquals(1, connection.priorAttempts.size)
            assertEquals(TgRouteClass.CF_TLS, connection.priorAttempts[0].route)
            assertFalse(connection.priorAttempts[0].succeeded)
            connection.close()
        } finally {
            local.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun h2PreflightRecordsAnsweredStageAndSkipsDialWhenEndpointIsCached() {
        val local = LocalServer { socket ->
            try {
                val input = socket.getInputStream()
                readHttpHeaders(input, input.read())
                val output = socket.getOutputStream()
                output.write(
                    "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII),
                )
                output.flush()
            } catch (_: IOException) {
            }
        }
        local.start()
        val client = loopbackClient(local.port)
        val transport = TgH2MediaTransport(
            client = client,
            schemePreference = TgSchemePreference(initialPrefersTls = false),
        )
        try {
            val first = transport.connect(-2, "edge.test")
            assertEquals(TgRouteClass.CF_PLAIN, first.route)
            assertEquals(1, first.priorAttempts.size)
            val attempt = first.priorAttempts[0]
            assertTrue(attempt.succeeded)
            assertEquals(TgAttemptStage.READY, attempt.stage)
            assertEquals(TgRouteClass.CF_PLAIN, attempt.route)
            first.close()

            client.connectionPool.evictAll()
            val second = transport.connect(-2, "edge.test")
            assertEquals(0, second.priorAttempts.size)
            second.close()
        } finally {
            local.close()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test
    fun h2PreflightRecordsTcpStageForBothSchemesWhenNothingListens() {
        val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val closedPort = closed.localPort
        closed.close()

        val client = loopbackClient(closedPort)
        val transport = TgH2MediaTransport(
            client = client,
            schemePreference = TgSchemePreference(initialPrefersTls = false),
        )
        try {
            transport.connect(-2, "edge.test")
            fail("Preflight against a closed port must fail")
        } catch (failure: IOException) {
            val detail = failure as TgAttemptDetail
            assertEquals(2, detail.subAttempts.size)
            assertEquals(
                listOf(TgRouteClass.CF_PLAIN, TgRouteClass.CF_TLS),
                detail.subAttempts.map { it.route },
            )
            assertTrue(detail.subAttempts.all { it.stage == TgAttemptStage.TCP })
            assertTrue(detail.subAttempts.all { !it.succeeded })
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    /**
     * CT-I06-1.10 / TEST-I06-1.10: the real TG producer is the terminal-summary owner hop.
     * Only allowlisted typed attempt/outcome fields reach the diagnostic sink; a stale
     * relay generation is rejected; no raw host/exception escapes and no feedback or
     * runtime-control path is touched.
     */
    @Test
    fun correlatesTypedAttemptsWithoutFeedbackOrRuntimeControl() {
        val summary = TgSessionSummary(
            dcIdx = 2,
            transportKind = TgTransportKind.DIRECT_WS,
            bytesClientToUpstream = 1_024L,
            bytesUpstreamToClient = 2_048L,
            error = "CANARY-SECRET-EXCEPTION",
            closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
            setupMs = 250L,
            attempts = listOf(
                TgTransportAttempt(
                    kind = TgTransportKind.DIRECT_WS,
                    succeeded = false,
                    error = "CANARY-SECRET-EXCEPTION",
                    elapsedMs = 2_501L,
                    stage = TgAttemptStage.UNKNOWN,
                    route = TgRouteClass.KWS_MEDIA_1,
                ),
                TgTransportAttempt(
                    kind = TgTransportKind.CF_WS,
                    succeeded = true,
                    elapsedMs = 120L,
                    stage = TgAttemptStage.READY,
                    route = TgRouteClass.CF_TLS,
                ),
            ),
        )
        val event = io.github.firstagentdev.byezapret.tgAttemptOutcomeEvent(
            summary = summary,
            relayGeneration = 9,
            expectedGeneration = 9,
            timestampMs = 1_000L,
        )
        assertTrue(event != null)
        assertEquals(io.github.firstagentdev.byezapret.TelemetryEventType.TG_ATTEMPT_OUTCOME, event!!.type)
        assertEquals("2", event.payload["dcIdx"])
        assertEquals("DIRECT_WS", event.payload["transportKind"])
        assertEquals("UPSTREAM_ERROR", event.payload["closedBy"])
        assertEquals("1024", event.payload["bytesUp"])
        assertEquals("2048", event.payload["bytesDown"])
        assertEquals("2", event.payload["attemptsCount"])
        assertEquals("1", event.payload["succeededCount"])
        assertEquals("UNKNOWN", event.payload["firstStage"])
        assertEquals("KWS_MEDIA_1", event.payload["firstRoute"])
        // No raw exception text, no host, no secret ever reaches the sink.
        assertFalse(event.payload.values.any { it.contains("CANARY-SECRET") })
        assertFalse(event.payload.values.any { it.contains("web.telegram.org") })

        // Stale relay generation is rejected at the owner hop.
        assertNull(
            io.github.firstagentdev.byezapret.tgAttemptOutcomeEvent(
                summary = summary,
                relayGeneration = 8,
                expectedGeneration = 9,
                timestampMs = 1_000L,
            ),
        )
    }

    // ---------------------------------------------------------------- loopback helpers

    /** Accepts loopback connections and hands each one to [onConnection] on a daemon thread. */
    private class LocalServer(private val onConnection: (Socket) -> Unit) : Closeable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val sockets = CopyOnWriteArrayList<Socket>()
        private val thread = Thread {
            try {
                while (true) {
                    val socket = server.accept()
                    sockets += socket
                    onConnection(socket)
                }
            } catch (_: IOException) {
            }
        }

        val port: Int get() = server.localPort

        fun start() {
            thread.isDaemon = true
            thread.start()
        }

        override fun close() {
            try {
                server.close()
            } catch (_: IOException) {
            }
            for (socket in sockets) {
                try {
                    socket.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    /** Resolves every host to loopback and redirects every TCP connect to [targetPort]. */
    private class LoopbackRedirectSocketFactory(private val targetPort: Int) : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                super.connect(InetSocketAddress("127.0.0.1", targetPort), timeout)
            }
        }

        override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            throw UnsupportedOperationException()

        override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            throw UnsupportedOperationException()
    }

    private fun loopbackClient(port: Int): OkHttpClient = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                listOf(InetAddress.getByName("127.0.0.1"))
        })
        .socketFactory(LoopbackRedirectSocketFactory(port))
        .connectTimeout(2, TimeUnit.SECONDS)
        .build()

    private fun readHttpHeaders(input: InputStream, firstByte: Int): Map<String, String> {
        val buffer = ByteArrayOutputStream()
        if (firstByte >= 0) buffer.write(firstByte)
        var state = 0
        while (state < 4) {
            val byte = input.read()
            if (byte < 0) throw IOException("EOF before the end of HTTP headers")
            buffer.write(byte)
            state = when {
                state == 0 && byte == 13 -> 1
                state == 1 && byte == 10 -> 2
                state == 2 && byte == 13 -> 3
                state == 3 && byte == 10 -> 4
                else -> 0
            }
        }
        return buffer.toString(Charsets.US_ASCII.name())
            .lines()
            .drop(1)
            .filter { it.contains(":") }
            .associate { line ->
                val separator = line.indexOf(':')
                line.substring(0, separator).trim().lowercase() to line.substring(separator + 1).trim()
            }
    }
}
