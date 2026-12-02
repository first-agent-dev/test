package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgLogCensor
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgStats
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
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
}
