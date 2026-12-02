package dev.firstagentdev.androidbypass.acceptance

import io.github.firstagentdev.byezapret.H2MediaSlotTimeoutException
import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgLogCensor
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgSessionTermination
import io.github.firstagentdev.byezapret.TgStats
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.isClientDisconnect
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-I04-4.1 / CT-I04-4.1: Verifies truthful stream outcome reporting, AtomicLong byte
 * preservation across drain timeout, full-queue EOF delivery, effectiveCfDomains censoring,
 * and domain-free TgStats keys (INV3).
 */
class TgSessionOutcomeTest {

    private val testSecret = "0123456789abcdef0123456789abcdef"

    @Test
    fun streamUpstreamFailureReportsUpstreamErrorAndNonNullMessage() {
        val executor = Executors.newCachedThreadPool()
        val stats = TgStats()
        val observed = AtomicReference<TgSessionSummary?>(null)
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        try {
            val failingUpstream = TgUpstreamConnector { _, _ ->
                object : TgUpstreamConnection {
                    override val kind: TgTransportKind = TgTransportKind.DIRECT_WS
                    override val label: String = "ws:dc2"
                    private val receives = AtomicInteger(0)

                    override fun send(data: ByteArray) {
                        // Accept outbound obf2 init and payload.
                    }

                    override fun receive(): ByteArray? {
                        if (receives.incrementAndGet() == 1) {
                            throw IOException("simulated peer reset")
                        }
                        return null
                    }

                    override fun close() = Unit
                }
            }
            val chain = TgTransportChain(
                h2MediaConnector = null,
                directWsConnector = failingUpstream,
                cfWsConnector = null,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(emptyList()),
            )
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain,
                relayExecutor = executor,
                stats = stats,
                onOutcome = { observed.set(it) },
            )

            val clientFuture = executor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, _) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = testSecret,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = 2,
                    )
                    client.getOutputStream().write(wireInit)
                    client.getOutputStream().flush()
                    // Wait for relay teardown.
                    client.getInputStream().read()
                }
            }

            val summary = server.accept().use { accepted -> session.handle(accepted) }
            clientFuture.get(5, TimeUnit.SECONDS)

            assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, summary.closedBy)
            assertNotNull("Stream failure must report non-null error", summary.error)
            assertTrue(summary.error!!.contains("simulated peer reset"))
            assertEquals(summary, observed.get())
            assertEquals(1L, stats.snapshot()["close_upstream_error"])
        } finally {
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun drainTimeoutPreservesAccumulatedDownstreamBytesInsteadOfZero() {
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val firstChunkWritten = CountDownLatch(1)
        val releaseSecondReceive = CountDownLatch(1)
        try {
            val slowDrainUpstream = TgUpstreamConnector { _, _ ->
                object : TgUpstreamConnection {
                    override val kind: TgTransportKind = TgTransportKind.DIRECT_WS
                    override val label: String = "ws:dc2"
                    private val receives = AtomicInteger(0)

                    override fun send(data: ByteArray) = Unit

                    override fun receive(): ByteArray? {
                        return when (receives.incrementAndGet()) {
                            1 -> ByteArray(64) { 0x42 }
                            else -> {
                                firstChunkWritten.countDown()
                                // Block longer than drainTimeoutMs to trigger TimeoutException.
                                releaseSecondReceive.await(5, TimeUnit.SECONDS)
                                null
                            }
                        }
                    }

                    override fun close() = Unit
                }
            }
            val chain = TgTransportChain(
                h2MediaConnector = null,
                directWsConnector = slowDrainUpstream,
                cfWsConnector = null,
                directTcpConnector = null,
                cfBalancer = TgDomainBalancer(emptyList()),
            )
            val session = TgRelaySession(
                secretHex = testSecret,
                h2MediaEnabled = false,
                transportChain = chain,
                relayExecutor = executor,
                drainTimeoutMs = 150L,
            )

            val clientFuture = executor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val (wireInit, _) = MtprotoObf2.buildClientInit(
                        seed56 = MtprotoObf2.generateSafeSeed56(),
                        secretHex = testSecret,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = 2,
                    )
                    client.getOutputStream().write(wireInit)
                    client.getOutputStream().flush()
                    val buf = ByteArray(64)
                    var readTotal = 0
                    while (readTotal < 64) {
                        val n = client.getInputStream().read(buf, readTotal, 64 - readTotal)
                        if (n <= 0) break
                        readTotal += n
                    }
                    firstChunkWritten.await(3, TimeUnit.SECONDS)
                    // Close client so c2u exits while u2c is still blocked in receive().
                }
            }

            val summary = server.accept().use { accepted -> session.handle(accepted) }
            releaseSecondReceive.countDown()
            clientFuture.get(5, TimeUnit.SECONDS)

            assertEquals(64L, summary.bytesUpstreamToClient)
        } finally {
            releaseSecondReceive.countDown()
            server.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun builtInDefaultCfDomainsAreRedactedWhenUserDomainListIsEmpty() {
        val config = TgRelayConfig(
            port = TgRelayConfig.DEFAULT_PORT,
            secretHex = testSecret,
            cfDomains = emptyList(),
        )
        val builtInDomain = config.effectiveCfDomains().first()
        val raw = "Failed to connect to kws2.$builtInDomain/apiws"
        val censored = TgLogCensor.censor(
            raw,
            secrets = listOf(config.secretHex),
            sensitiveDomains = config.effectiveCfDomains(),
        )
        assertFalse("Built-in CF domain must be redacted", censored.contains(builtInDomain))
        assertTrue(censored.contains("[REDACTED_DOMAIN]"))
    }

    @Test
    fun tgStatsKeysNeverContainDomainsOrUrls() {
        val stats = TgStats()
        val builtInDomains = TgRelayConfigCodec.defaultCfProxyDomains()
        stats.recordOutcome(
            TgSessionSummary(
                dcIdx = -2,
                transportKind = TgTransportKind.H2_MEDIA,
                bytesClientToUpstream = 128L,
                bytesUpstreamToClient = 4096L,
                error = "u2c: failed on kws2.${builtInDomains.first()}",
                closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
                setupMs = 42L,
            ),
        )
        stats.increment("h2_reply_queue_overflows")
        val snap = stats.snapshot()
        assertEquals(1L, snap["sessions_total"])
        assertEquals(1L, snap["via_h2_media_upstream_error"])
        assertEquals(4096L, snap["bytes_down"])
        assertEquals(1L, snap["h2_reply_queue_overflows"])
        for (key in snap.keys) {
            assertFalse("TgStats key must not contain URL", key.contains("://"))
            for (domain in builtInDomains) {
                assertFalse("TgStats key '$key' leaked domain '$domain'", key.contains(domain))
            }
        }
    }

    @Test
    fun closingFullH2ReplyQueueDeliversEofWithoutStrandingReceive() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val exec = Executors.newCachedThreadPool()
        val resources = io.github.firstagentdev.byezapret.TgTransportResources()
        try {
            exec.submit {
                while (!server.isClosed) {
                    val s = try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                    exec.submit {
                        s.use { sock ->
                            try {
                                val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                                var len = 0
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.lowercase().startsWith("content-length:")) {
                                        len = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                    }
                                }
                                if (len > 0) reader.read(CharArray(len), 0, len)
                                val body = ByteArray(8) { 0x11 }
                                sock.getOutputStream().write(
                                    "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray(),
                                )
                                sock.getOutputStream().write(body)
                                sock.getOutputStream().flush()
                            } catch (_: IOException) {
                            }
                        }
                    }
                }
            }

            val transport = io.github.firstagentdev.byezapret.TgH2MediaTransport(resources.h2HttpClient)
            val conn = transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/api")
            // Fill the reply queue to capacity (MAX_QUEUE_REPLIES = 64) without calling receive().
            repeat(io.github.firstagentdev.byezapret.TgH2MediaTransport.MAX_QUEUE_REPLIES) {
                conn.send(ByteArray(16) { 0x22 })
            }
            // Wait briefly for replies to populate the queue, then close and assert receive() terminates promptly.
            Thread.sleep(300L)
            conn.close()
            val future = exec.submit<ByteArray?> { conn.receive() }
            val result = future.get(2, TimeUnit.SECONDS)
            assertEquals(null, result)
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }


    @Test
    fun terminationKeepsErrorWhenPumpsRaceAndNeverDowngradesAnErrorCause() {
        // The two pumps race. A clean EOF recorded first must not swallow a real failure
        // recorded moments later: that coupling produced "close=CLIENT_EOF, error=null".
        val raced = TgSessionTermination()
        raced.record(TgSessionCloseCause.CLIENT_EOF)
        raced.record(TgSessionCloseCause.UPSTREAM_ERROR, "u2c: CF /api HTTP 520")
        assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, raced.cause())
        assertEquals("u2c: CF /api HTTP 520", raced.error())

        // An EOF-class cause arriving later must not downgrade an error cause.
        val errorFirst = TgSessionTermination()
        errorFirst.record(TgSessionCloseCause.LOCAL_ERROR, "c2u: send failed")
        errorFirst.record(TgSessionCloseCause.UPSTREAM_EOF)
        assertEquals(TgSessionCloseCause.LOCAL_ERROR, errorFirst.cause())
        assertEquals("c2u: send failed", errorFirst.error())

        // The first error text wins, so the earliest real cause is what gets reported.
        val twice = TgSessionTermination()
        twice.record(TgSessionCloseCause.UPSTREAM_ERROR, "first")
        twice.record(TgSessionCloseCause.LOCAL_ERROR, "second")
        assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, twice.cause())
        assertEquals("first", twice.error())

        // Nothing recorded still yields a defined cause.
        assertEquals(TgSessionCloseCause.CLIENT_EOF, TgSessionTermination().cause())
    }

    @Test
    fun h2SlotTimeoutReportsLocalCapacityWithoutCoolingRoute() {
        val secret = "0123456789abcdef0123456789abcdef"
        val stats = TgStats()
        val receiveLatch = CountDownLatch(1)

        val h2Connector = TgUpstreamConnector { _, _ ->
            object : TgUpstreamConnection {
                override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
                override val label: String = "cf-h2-media:dc2"
                override fun send(data: ByteArray) {
                    stats.increment("h2_slot_timeouts")
                    throw H2MediaSlotTimeoutException("H2 media slot timeout")
                }
                override fun receive(): ByteArray? {
                    receiveLatch.await(2, TimeUnit.SECONDS)
                    return null
                }
                override fun close() {
                    receiveLatch.countDown()
                }
            }
        }

        val balancer = TgDomainBalancer(listOf("edge.example.test"))
        val chain = TgTransportChain(
            cfBalancer = balancer,
            directWsConnector = TgUpstreamConnector { _, _ -> throw IOException("direct blocked") },
            h2MediaConnector = h2Connector,
            cfWsConnector = TgUpstreamConnector { _, _ -> throw IOException("cf-ws unused") },
            directTcpConnector = TgUpstreamConnector { _, _ -> throw IOException("tcp unused") },
        )

        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val exec = Executors.newCachedThreadPool()
        try {
            val summaryRef = AtomicReference<TgSessionSummary?>(null)
            val doneLatch = CountDownLatch(1)
            val session = TgRelaySession(
                secretHex = secret,
                h2MediaEnabled = true,
                transportChain = chain,
                relayExecutor = exec,
                stats = stats,
            )

            exec.submit {
                server.accept().use { accepted ->
                    summaryRef.set(session.handle(accepted))
                    doneLatch.countDown()
                }
            }

            Socket("127.0.0.1", server.localPort).use { client ->
                val (initFrame, ciphers) = MtprotoObf2.buildClientInit(
                    seed56 = MtprotoObf2.generateSafeSeed56(),
                    secretHex = secret,
                    dcIdx = -2,
                    protocolTag = MtprotoProtocolTag.INTERMEDIATE,
                )
                val out = client.getOutputStream()
                out.write(initFrame)
                // Send one Intermediate-framed MTProto packet (length=8, 8 payload bytes)
                val packet = byteArrayOf(8, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8)
                out.write(ciphers.first.update(packet))
                out.flush()
                assertTrue("Session must finish after slot timeout", doneLatch.await(3, TimeUnit.SECONDS))
            }

            val summary = summaryRef.get()
            assertNotNull(summary)
            assertEquals(TgSessionCloseCause.LOCAL_CAPACITY, summary!!.closedBy)
            assertNotNull(summary.error)
            assertTrue(summary.error!!.contains("H2 media slot timeout"))
            val snap = stats.snapshot()
            assertEquals(1L, snap["close_local_capacity"])
            assertEquals(null, snap["close_upstream_error"])
            assertEquals(1L, snap["h2_slot_timeouts"])
            assertEquals(1, balancer.snapshotAvailableCount())
        } finally {
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun abruptClientDisconnectReportsClientGoneInsteadOfLocalErrorOrClientEof() {
        // 1. Classifier distinguishes abrupt client socket disconnects from genuine local errors.
        assertTrue(java.net.SocketException("Broken pipe").isClientDisconnect())
        assertTrue(java.net.SocketException("Connection reset by peer").isClientDisconnect())
        assertTrue(IOException("Broken pipe").isClientDisconnect())
        assertFalse(IOException("Invalid MTProto frame length").isClientDisconnect())

        // 2. Termination precedence: UPSTREAM_ERROR recorded first is preserved over CLIENT_GONE;
        //    CLIENT_GONE outranks EOF-class and is never downgraded to CLIENT_EOF.
        val upstreamFirst = TgSessionTermination()
        upstreamFirst.record(TgSessionCloseCause.UPSTREAM_ERROR, "u2c: upstream timeout")
        upstreamFirst.record(TgSessionCloseCause.CLIENT_GONE, "u2c-local: Broken pipe")
        assertEquals(TgSessionCloseCause.UPSTREAM_ERROR, upstreamFirst.cause())

        val eofThenGone = TgSessionTermination()
        eofThenGone.record(TgSessionCloseCause.CLIENT_EOF)
        eofThenGone.record(TgSessionCloseCause.CLIENT_GONE, "u2c-local: Broken pipe")
        assertEquals(TgSessionCloseCause.CLIENT_GONE, eofThenGone.cause())
        assertEquals("u2c-local: Broken pipe", eofThenGone.error())

        val goneThenEof = TgSessionTermination()
        goneThenEof.record(TgSessionCloseCause.CLIENT_GONE, "c2u-local: Connection reset")
        goneThenEof.record(TgSessionCloseCause.CLIENT_EOF)
        assertEquals(TgSessionCloseCause.CLIENT_GONE, goneThenEof.cause())

        // 3. TgStats records close_client_gone (not close_local_error and not close_client_eof).
        val stats = TgStats()
        stats.recordOutcome(
            TgSessionSummary(
                dcIdx = -2,
                transportKind = TgTransportKind.H2_MEDIA,
                bytesClientToUpstream = 1024L,
                bytesUpstreamToClient = 1_048_576L,
                error = "u2c-local: Broken pipe",
                closedBy = TgSessionCloseCause.CLIENT_GONE,
            ),
        )
        val snap = stats.snapshot()
        assertEquals(1L, snap["close_client_gone"])
        assertEquals(null, snap["close_local_error"])
        assertEquals(null, snap["close_client_eof"])
    }
}
