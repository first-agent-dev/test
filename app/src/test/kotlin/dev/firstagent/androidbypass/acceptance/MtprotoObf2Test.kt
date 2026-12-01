package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.MtprotoObf2
import io.github.firstagentdev.byezapret.MtprotoProtocolTag
import io.github.firstagentdev.byezapret.Obf2HandshakeResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MtprotoObf2Test {
    private val secret = "0123456789abcdef0123456789abcdef"
    private val deterministicSeed = ByteArray(56) { index -> ((index * 37 + 13) and 0xFF).toByte() }

    @Test
    fun parsesValidMainDcHandshakeAndStreamsBidirectionally() {
        val (wireInit, clientCiphers) = MtprotoObf2.buildClientInit(
            secretHex = secret,
            protocolTag = MtprotoProtocolTag.PADDED_INTERMEDIATE,
            dcIdx = 2,
            seed56 = deterministicSeed,
        )
        val (clientEncryptor, clientDecryptor) = clientCiphers

        val result = MtprotoObf2.parseClientInit(wireInit, secret)
        assertTrue(result is Obf2HandshakeResult.Accepted)
        val session = (result as Obf2HandshakeResult.Accepted).session
        assertEquals(MtprotoProtocolTag.PADDED_INTERMEDIATE, session.protocolTag)
        assertEquals(2, session.dcIdx)
        assertFalse(session.isMediaDc)

        // Client -> Server payload stream (CTR counter already advanced 64 bytes)
        val c2sPlain = "hello-mtproto-main-dc".encodeToByteArray()
        val c2sWire = clientEncryptor.update(c2sPlain)
        assertArrayEquals(c2sPlain, session.clientToServerDecryptor.update(c2sWire))

        // Server -> Client payload stream (reversed key/IV, counter starts at 0)
        val s2cPlain = "server-ack-chunk-01".encodeToByteArray()
        val s2cWire = session.serverToClientEncryptor.update(s2cPlain)
        assertArrayEquals(s2cPlain, clientDecryptor.update(s2cWire))
    }

    @Test
    fun detectsNegativeMediaDcAndSupportsAllProtocolTags() {
        for (tag in MtprotoProtocolTag.entries) {
            val (wireInit, _) = MtprotoObf2.buildClientInit(
                secretHex = secret,
                protocolTag = tag,
                dcIdx = -4,
                seed56 = deterministicSeed,
            )
            val result = MtprotoObf2.parseClientInit(wireInit, secret)
            assertTrue("Expected Accepted for $tag", result is Obf2HandshakeResult.Accepted)
            val session = (result as Obf2HandshakeResult.Accepted).session
            assertEquals(tag, session.protocolTag)
            assertEquals(-4, session.dcIdx)
            assertTrue(session.isMediaDc)
        }
    }

    @Test
    fun rejectsWrongSecretCorruptedTagAndWrongLength() {
        val (wireInit, _) = MtprotoObf2.buildClientInit(
            secretHex = secret,
            protocolTag = MtprotoProtocolTag.INTERMEDIATE,
            dcIdx = 1,
            seed56 = deterministicSeed,
        )

        val wrongSecret = MtprotoObf2.parseClientInit(wireInit, "fedcba9876543210fedcba9876543210")
        assertTrue(wrongSecret is Obf2HandshakeResult.Rejected)

        val shortFrame = MtprotoObf2.parseClientInit(wireInit.copyOf(63), secret)
        assertTrue(shortFrame is Obf2HandshakeResult.Rejected)

        val corruptedTag = wireInit.copyOf()
        corruptedTag[56] = (corruptedTag[56].toInt() xor 0xFF).toByte()
        val badTagResult = MtprotoObf2.parseClientInit(corruptedTag, secret)
        assertTrue(badTagResult is Obf2HandshakeResult.Rejected)
    }

    @Test
    fun rejectsForbiddenSeedPrefixesAndGeneratesSafeSeed56() {
        val headSeed = ByteArray(56).apply {
            this[0] = 'H'.code.toByte()
            this[1] = 'E'.code.toByte()
            this[2] = 'A'.code.toByte()
            this[3] = 'D'.code.toByte()
            this[4] = 1
        }
        assertTrue(MtprotoObf2.isForbiddenSeedPrefix(headSeed))

        val efSeed = ByteArray(56).apply {
            this[0] = 0xef.toByte()
            this[4] = 1
        }
        assertTrue(MtprotoObf2.isForbiddenSeedPrefix(efSeed))

        val zeroSecond4 = ByteArray(56).apply {
            this[0] = 0x11
            // bytes 4..7 remain 0
        }
        assertTrue(MtprotoObf2.isForbiddenSeedPrefix(zeroSecond4))

        val safe = MtprotoObf2.generateSafeSeed56(java.util.Random(42))
        assertEquals(56, safe.size)
        assertFalse(MtprotoObf2.isForbiddenSeedPrefix(safe))
    }

    @Test
    fun packetFramerRoundTripsAbridgedIntermediateAndPaddedIntermediate() {
        val sampleBody = ByteArray(40) { index -> (index + 1).toByte() } // 24 + 16 = 40 bytes (valid MTProto alignment)
        for (tag in MtprotoProtocolTag.entries) {
            val (wireInit, clientCiphers) = MtprotoObf2.buildClientInit(
                secretHex = secret,
                protocolTag = tag,
                dcIdx = -2,
                seed56 = deterministicSeed,
            )
            val (clientEncryptor, _) = clientCiphers
            val serverSession = (MtprotoObf2.parseClientInit(wireInit, secret) as Obf2HandshakeResult.Accepted).session

            val framedPlain = io.github.firstagentdev.byezapret.MtprotoPacketFramer.encodeReply(sampleBody, tag)
            val wireBytes = clientEncryptor.update(framedPlain)
            val decoded = io.github.firstagentdev.byezapret.MtprotoPacketFramer.readPacket(
                java.io.ByteArrayInputStream(wireBytes),
                serverSession.clientToServerDecryptor,
                tag,
            )
            assertArrayEquals("Roundtrip failed for $tag", sampleBody, decoded)
        }
    }
}
