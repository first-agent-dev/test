package io.github.firstagentdev.byezapret

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom

/**
 * Pure-Kotlin MTProto transport packet framer (ABRIDGED / INTERMEDIATE / PADDED_INTERMEDIATE)
 * matching Flowseal/tg-ws-proxy `cf_h2.py` `_read_packet` / `_encode_reply`.
 */
object MtprotoPacketFramer {
    const val MAX_PACKET_BYTES: Int = 4 * 1024 * 1024
    private const val MAX_PLAIN_PADDING: Int = 256
    private val random = SecureRandom()

    @Throws(IOException::class)
    fun readPacket(
        input: InputStream,
        decryptor: Obf2StreamCipher,
        protocolTag: MtprotoProtocolTag,
    ): ByteArray? {
        fun readPlain(count: Int): ByteArray? {
            val raw = readExactly(input, count) ?: return null
            return decryptor.update(raw)
        }

        val length: Int = when (protocolTag) {
            MtprotoProtocolTag.ABRIDGED -> {
                val firstBuf = readPlain(1) ?: return null
                val first = firstBuf[0].toInt() and 0xFF
                val words = if ((first and 0x7F) == 0x7F) {
                    val len3 = readPlain(3) ?: return null
                    (len3[0].toInt() and 0xFF) or
                        ((len3[1].toInt() and 0xFF) shl 8) or
                        ((len3[2].toInt() and 0xFF) shl 16)
                } else {
                    first and 0x7F
                }
                words * 4
            }
            MtprotoProtocolTag.INTERMEDIATE,
            MtprotoProtocolTag.PADDED_INTERMEDIATE -> {
                val len4 = readPlain(4) ?: return null
                val value = (len4[0].toInt() and 0xFF) or
                    ((len4[1].toInt() and 0xFF) shl 8) or
                    ((len4[2].toInt() and 0xFF) shl 16) or
                    ((len4[3].toInt() and 0xFF) shl 24)
                value and 0x7FFFFFFF
            }
        }

        val maxAllowed = MAX_PACKET_BYTES + if (protocolTag == MtprotoProtocolTag.PADDED_INTERMEDIATE) MAX_PLAIN_PADDING else 0
        if (length < 4 || length > maxAllowed) {
            throw IOException("MTProto packet length out of range: $length")
        }

        val body = readPlain(length) ?: return null
        val unpadded = if (protocolTag == MtprotoProtocolTag.PADDED_INTERMEDIATE && length >= 24) {
            val isUnencrypted = (0 until 8).all { body[it] == 0.toByte() }
            val packetLength = if (isUnencrypted) {
                val msgLen = (body[16].toInt() and 0xFF) or
                    ((body[17].toInt() and 0xFF) shl 8) or
                    ((body[18].toInt() and 0xFF) shl 16) or
                    ((body[19].toInt() and 0xFF) shl 24)
                20 + msgLen
            } else {
                24 + ((length - 24) / 16) * 16
            }
            val padding = length - packetLength
            val maxPadding = if (isUnencrypted) MAX_PLAIN_PADDING else 15
            if (packetLength in 24..length && padding in 0..maxPadding) {
                body.copyOf(packetLength)
            } else {
                body
            }
        } else {
            body
        }

        if (unpadded.isEmpty() || unpadded.size % 4 != 0 || unpadded.size > MAX_PACKET_BYTES) {
            throw IOException("Invalid MTProto packet alignment or size: ${unpadded.size}")
        }
        return unpadded
    }

    fun encodeReply(body: ByteArray, protocolTag: MtprotoProtocolTag): ByteArray {
        require(body.isNotEmpty() && body.size % 4 == 0 && body.size <= MAX_PACKET_BYTES) {
            "Invalid MTProto reply length: ${body.size}"
        }
        return when (protocolTag) {
            MtprotoProtocolTag.ABRIDGED -> {
                val words = body.size / 4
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
                header + body
            }
            MtprotoProtocolTag.INTERMEDIATE -> {
                val len = body.size
                val header = byteArrayOf(
                    (len and 0xFF).toByte(),
                    ((len shr 8) and 0xFF).toByte(),
                    ((len shr 16) and 0xFF).toByte(),
                    ((len shr 24) and 0xFF).toByte(),
                )
                header + body
            }
            MtprotoProtocolTag.PADDED_INTERMEDIATE -> {
                val padLen = random.nextInt(4)
                val pad = ByteArray(padLen).also { if (padLen > 0) random.nextBytes(it) }
                val total = body.size + padLen
                val header = byteArrayOf(
                    (total and 0xFF).toByte(),
                    ((total shr 8) and 0xFF).toByte(),
                    ((total shr 16) and 0xFF).toByte(),
                    ((total shr 24) and 0xFF).toByte(),
                )
                header + body + pad
            }
        }
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray? {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = try {
                input.read(out, offset, count - offset)
            } catch (_: EOFException) {
                return null
            }
            if (read <= 0) return null
            offset += read
        }
        return out
    }
}
