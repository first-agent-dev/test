package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgBridgeLoopbackTest {
    private val secret = "0123456789abcdef0123456789abcdef"

    @Test
    fun relaysBidirectionalMtprotoStreamByteExactOverLoopbackAndTearsDownCleanly() {
        val executor = Executors.newCachedThreadPool()
        val serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }

        // Fake Telegram DC upstream: parses plain 64-byte obf2 init, decrypts payload, and re-encrypts echo.
        val upstreamClosed = AtomicBoolean(false)
        val echoQueue = LinkedBlockingQueue<ByteArray>()
        val eof = ByteArray(0)
        val fakeUpstreamConnector = TgUpstreamConnector { dcIdx, _ ->
            assertEquals(2, dcIdx)
            object : TgUpstreamConnection {
                override val kind: TgTransportKind = TgTransportKind.DIRECT_WS
                override val label: String = "fake-tg-dc:dc$dcIdx"
                private var dcSession: io.github.firstagentdev.byezapret.Obf2Session? = null

                override fun send(data: ByteArray) {
                    if (upstreamClosed.get()) throw IOException("closed")
                    val current = dcSession
                    if (current == null) {
                        val parsed = MtprotoObf2.parsePlainUpstreamInit(data)
                        assertTrue("Relay must send valid plain obf2 init to Telegram DC", parsed is io.github.firstagentdev.byezapret.Obf2HandshakeResult.Accepted)
                        val session = (parsed as io.github.firstagentdev.byezapret.Obf2HandshakeResult.Accepted).session
                        assertEquals(2, session.dcIdx)
                        assertEquals(MtprotoProtocolTag.PADDED_INTERMEDIATE, session.protocolTag)
                        dcSession = session
                    } else {
                        val plain = current.clientToServerDecryptor.update(data)
                        val reEncrypted = current.serverToClientEncryptor.update(plain)
                        echoQueue.offer(reEncrypted)
                    }
                }

                override fun receive(): ByteArray? {
                    val item = echoQueue.take()
                    return if (item === eof) null else item
                }

                override fun close() {
                    if (upstreamClosed.compareAndSet(false, true)) {
                        echoQueue.offer(eof)
                    }
                }
            }
        }

        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = fakeUpstreamConnector,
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

        val serverFuture = executor.submit<io.github.firstagentdev.byezapret.TgSessionSummary> {
            val accepted = serverSocket.accept()
            session.handle(accepted)
        }

        try {
            val seed56 = MtprotoObf2.generateSafeSeed56(java.util.Random(7))
            val (wireInit, clientCiphers) = MtprotoObf2.buildClientInit(
                secretHex = secret,
                protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                dcIdx = 2,
                seed56 = seed56,
            )
            val (clientEncryptor, clientDecryptor) = clientCiphers

            Socket("127.0.0.1", serverSocket.localPort).use { client ->
                client.soTimeout = 5_000
                val out = client.getOutputStream()
                val input = client.getInputStream()

                // 1. Send 64-byte obf2 init
                out.write(wireInit)
                // 2. Send encrypted payload
                val payload = "ping-mtproto-payload-12345".encodeToByteArray()
                out.write(clientEncryptor.update(payload))
                out.flush()

                // 3. Read echoed encrypted payload back and decrypt
                val receivedWire = ByteArray(payload.size)
                var offset = 0
                while (offset < receivedWire.size) {
                    val n = input.read(receivedWire, offset, receivedWire.size - offset)
                    assertTrue("Unexpected EOF from relay", n > 0)
                    offset += n
                }
                val decrypted = clientDecryptor.update(receivedWire)
                assertArrayEquals(payload, decrypted)
            }

            val summary = serverFuture.get(5, TimeUnit.SECONDS)
            assertNull("Expected clean session teardown, got: ${summary.error}", summary.error)
            assertEquals(2, summary.dcIdx)
            assertEquals(TgTransportKind.DIRECT_WS, summary.transportKind)
            assertEquals(26L, summary.bytesClientToUpstream)
            assertEquals(26L, summary.bytesUpstreamToClient)
            assertTrue("Upstream connection must be closed on teardown", upstreamClosed.get())
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun rejectsMalformedHandshakeWithoutConnectingUpstream() {
        val executor = Executors.newCachedThreadPool()
        val serverSocket = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("127.0.0.1", 0))
        }
        val upstreamCalled = AtomicBoolean(false)
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ ->
                upstreamCalled.set(true)
                error("Upstream must not be called for invalid handshake")
            },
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

        val serverFuture = executor.submit<io.github.firstagentdev.byezapret.TgSessionSummary> {
            session.handle(serverSocket.accept())
        }

        try {
            Socket("127.0.0.1", serverSocket.localPort).use { client ->
                client.getOutputStream().write(ByteArray(64) { 0x42 })
                client.getOutputStream().flush()
            }
            val summary = serverFuture.get(5, TimeUnit.SECONDS)
            assertNotNull("Expected rejection error for malformed handshake", summary.error)
            assertNull(summary.dcIdx)
            assertEquals(false, upstreamCalled.get())
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }
}
