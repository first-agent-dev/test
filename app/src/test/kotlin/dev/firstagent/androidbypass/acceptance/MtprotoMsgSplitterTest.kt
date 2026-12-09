package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoMsgSplitter
import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgRelaySession
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MtprotoMsgSplitterTest {

    private fun int32Le(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private fun makeIntermediatePacket(payloadSize: Int, fill: Byte): ByteArray {
        val body = ByteArray(payloadSize) { fill }
        return int32Le(payloadSize) + body
    }

    private fun makeAbridgedPacket(words: Int, fill: Byte): ByteArray {
        val body = ByteArray(words * 4) { fill }
        val header = if (words < 0x7F) {
            byteArrayOf(words.toByte())
        } else {
            byteArrayOf(
                0x7F,
                (words and 0xFF).toByte(),
                ((words shr 8) and 0xFF).toByte(),
                ((words shr 16) and 0xFF).toByte(),
            )
        }
        return header + body
    }

    @Test
    fun splitsCoalescedPaddedIntermediatePacketsIntoIndividualFrames() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.PADDED_INTERMEDIATE)
        val p1 = makeIntermediatePacket(16, 0x11)
        val p2 = makeIntermediatePacket(24, 0x22)
        val combinedPlain = p1 + p2
        val combinedCipher = ByteArray(combinedPlain.size) { (combinedPlain[it].toInt() xor 0x5A).toByte() }

        val parts = splitter.split(combinedCipher, combinedPlain)
        assertEquals(2, parts.size)
        assertArrayEquals(combinedCipher.copyOfRange(0, p1.size), parts[0])
        assertArrayEquals(combinedCipher.copyOfRange(p1.size, combinedCipher.size), parts[1])
        assertTrue(splitter.flush().isEmpty())
    }

    @Test
    fun buffersFragmentedPacketAcrossReadsUntilComplete() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.INTERMEDIATE)
        val packet = makeIntermediatePacket(20, 0x33) // 4 + 20 = 24 bytes
        val cipher = ByteArray(packet.size) { (it + 1).toByte() }

        // Split into 3 fragments: 2 bytes (incomplete header), 10 bytes (partial body), 12 bytes (rest)
        assertTrue(splitter.split(cipher.copyOfRange(0, 2), packet.copyOfRange(0, 2)).isEmpty())
        assertTrue(splitter.split(cipher.copyOfRange(2, 12), packet.copyOfRange(2, 12)).isEmpty())
        val parts = splitter.split(cipher.copyOfRange(12, 24), packet.copyOfRange(12, 24))

        assertEquals(1, parts.size)
        assertArrayEquals(cipher, parts[0])
        assertTrue(splitter.flush().isEmpty())
    }

    @Test
    fun splitsAbridgedShortAndExtendedLengthPackets() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.ABRIDGED)
        val shortPkt = makeAbridgedPacket(words = 4, fill = 0x44) // 1 + 16 = 17 bytes
        val longPkt = makeAbridgedPacket(words = 0x80, fill = 0x55) // 4 + 512 = 516 bytes
        val combined = shortPkt + longPkt

        val parts = splitter.split(combined, combined)
        assertEquals(2, parts.size)
        assertArrayEquals(shortPkt, parts[0])
        assertArrayEquals(longPkt, parts[1])
    }

    @Test
    fun invalidZeroLengthDisablesSplitterAndPassesThroughWithoutDroppingData() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.INTERMEDIATE)
        val badChunk = byteArrayOf(0, 0, 0, 0, 1, 2, 3, 4)

        val first = splitter.split(badChunk, badChunk)
        assertTrue(splitter.isDisabled)
        assertEquals(1, first.size)
        assertArrayEquals(badChunk, first[0])

        val next = byteArrayOf(9, 8, 7)
        val second = splitter.split(next, next)
        assertEquals(1, second.size)
        assertArrayEquals(next, second[0])
    }

    @Test
    fun oversizedHeaderDisablesSplitterInsteadOfBufferingUnboundedly() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.INTERMEDIATE)
        val hugeLen = MtprotoMsgSplitter.MAX_PACKET_BYTES + 4
        val badChunk = int32Le(hugeLen) + byteArrayOf(1, 2, 3, 4)

        val parts = splitter.split(badChunk, badChunk)
        assertTrue(splitter.isDisabled)
        assertEquals(1, parts.size)
        assertArrayEquals(badChunk, parts[0])
        assertTrue(splitter.flush().isEmpty())
    }

    @Test
    fun flushReturnsIncompleteTailOnEof() {
        val splitter = MtprotoMsgSplitter(MtprotoProtocolTag.INTERMEDIATE)
        val partial = makeIntermediatePacket(16, 0x77).copyOfRange(0, 10)

        assertTrue(splitter.split(partial, partial).isEmpty())
        val flushed = splitter.flush()
        assertEquals(1, flushed.size)
        assertArrayEquals(partial, flushed[0])
        assertTrue(splitter.flush().isEmpty())
    }

    @Test
    fun relaySessionSplitsCoalescedPacketsOverDirectWsIntoSeparateFrames() {
        val secretHex = "0123456789abcdef0123456789abcdef"
        val sentFrames = CopyOnWriteArrayList<ByteArray>()

        val closeLatch = java.util.concurrent.CountDownLatch(1)
        val mockWsConn = object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.DIRECT_WS
            override val label: String = "ws:dc-2"
            override fun send(data: ByteArray) {
                sentFrames.add(data)
            }
            override fun receive(): ByteArray? {
                closeLatch.await(5, TimeUnit.SECONDS)
                return null
            }
            override fun close() {
                closeLatch.countDown()
            }
        }

        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> mockWsConn },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = TgDomainBalancer(emptyList()),
        )

        val relayExecutor = Executors.newCachedThreadPool()
        val session = TgRelaySession(
            secretHex = secretHex,
            h2MediaEnabled = false,
            transportChain = chain,
            relayExecutor = relayExecutor,
        )

        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        try {
            val clientFuture = relayExecutor.submit {
                Socket("127.0.0.1", server.localPort).use { client ->
                    val out = client.getOutputStream()
                    val (wireInit, ciphers) = MtprotoObf2.buildClientInit(
                        secretHex = secretHex,
                        protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
                        dcIdx = -2,
                        seed56 = ByteArray(56) { (it + 1).toByte() },
                    )
                    val (clientEncryptor, _) = ciphers
                    out.write(wireInit)
                    val p1 = makeIntermediatePacket(16, 0x1A)
                    val p2 = makeIntermediatePacket(20, 0x2B)
                    // Send both MTProto packets in a single TCP write
                    out.write(clientEncryptor.update(p1 + p2))
                    out.flush()
                    client.shutdownOutput()
                    // Wait briefly for server to read and close
                    client.getInputStream().read()
                }
            }

            val accepted = server.accept()
            val summary = session.handle(accepted)
            clientFuture.get(5, TimeUnit.SECONDS)

            assertFalse("Unexpected error: ${summary.error}", summary.error != null)
            assertEquals(TgTransportKind.DIRECT_WS, summary.transportKind)
            assertTrue(
                "Expected CLIENT_EOF or UPSTREAM_EOF, got ${summary.closedBy}",
                summary.closedBy == TgSessionCloseCause.CLIENT_EOF || summary.closedBy == TgSessionCloseCause.UPSTREAM_EOF,
            )
            // Frame 0: 64-byte obf2 init; Frame 1: p1 (20 bytes); Frame 2: p2 (24 bytes)
            assertEquals("Expected 3 WS frames (init + 2 split MTProto packets)", 3, sentFrames.size)
            assertEquals(64, sentFrames[0].size)
            assertEquals(20, sentFrames[1].size)
            assertEquals(24, sentFrames[2].size)
        } finally {
            server.close()
            relayExecutor.shutdownNow()
        }
    }
}
