package io.github.firstagentdev.byezapret

import java.io.ByteArrayOutputStream

/**
 * Pure-Kotlin MTProto WebSocket frame splitter matching upstream `Flowseal/tg-ws-proxy`
 * `proxy/bridge.py` (`MsgSplitter`).
 *
 * Splits an outbound client->Telegram TCP stream into individual MTProto transport packets
 * (ABRIDGED / INTERMEDIATE / PADDED_INTERMEDIATE) so each packet is sent as a separate
 * WebSocket binary frame on `DIRECT_WS` / `CF_WS`.
 *
 * Safeguards:
 * - Fast-path avoids `ByteArrayOutputStream` allocation when no partial packet is buffered.
 * - Rejects `payloadLen <= 0` or `payloadLen > MAX_PACKET_BYTES` (16 MiB), disabling the
 *   splitter and passing remaining/future bytes through verbatim so a malformed header can
 *   never cause unbounded memory growth or integer overflow.
 */
class MtprotoMsgSplitter(
    private val protocolTag: MtprotoProtocolTag,
) {
    private val cipherBuf = ByteArrayOutputStream()
    private val plainBuf = ByteArrayOutputStream()
    private var disabled = false

    val isDisabled: Boolean
        get() = disabled

    fun split(cipherChunk: ByteArray, plainChunk: ByteArray): List<ByteArray> {
        require(cipherChunk.size == plainChunk.size) {
            "cipherChunk (${cipherChunk.size}) and plainChunk (${plainChunk.size}) must have equal length"
        }
        if (cipherChunk.isEmpty()) return emptyList()
        if (disabled) return listOf(cipherChunk)

        val cipherBytes: ByteArray
        val plainBytes: ByteArray
        val hadBuffered = cipherBuf.size() > 0
        if (!hadBuffered) {
            cipherBytes = cipherChunk
            plainBytes = plainChunk
        } else {
            cipherBuf.write(cipherChunk)
            plainBuf.write(plainChunk)
            cipherBytes = cipherBuf.toByteArray()
            plainBytes = plainBuf.toByteArray()
        }
        val totalLen = cipherBytes.size

        val parts = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < totalLen) {
            val packetLen = nextPacketLen(plainBytes, offset, totalLen - offset) ?: break
            if (packetLen <= 0) {
                parts += if (offset == 0) cipherBytes else cipherBytes.copyOfRange(offset, totalLen)
                offset = totalLen
                disabled = true
                break
            }
            parts += if (offset == 0 && packetLen == totalLen) {
                cipherBytes
            } else {
                cipherBytes.copyOfRange(offset, offset + packetLen)
            }
            offset += packetLen
        }

        if (hadBuffered) {
            if (offset > 0) {
                cipherBuf.reset()
                plainBuf.reset()
                if (offset < totalLen) {
                    cipherBuf.write(cipherBytes, offset, totalLen - offset)
                    plainBuf.write(plainBytes, offset, totalLen - offset)
                }
            }
        } else if (offset < totalLen) {
            cipherBuf.write(cipherBytes, offset, totalLen - offset)
            plainBuf.write(plainBytes, offset, totalLen - offset)
        }
        return parts
    }

    fun flush(): List<ByteArray> {
        if (cipherBuf.size() == 0) return emptyList()
        val tail = cipherBuf.toByteArray()
        cipherBuf.reset()
        plainBuf.reset()
        return listOf(tail)
    }

    private fun nextPacketLen(plain: ByteArray, offset: Int, avail: Int): Int? {
        if (avail <= 0) return null
        return when (protocolTag) {
            MtprotoProtocolTag.ABRIDGED -> nextAbridgedLen(plain, offset, avail)
            MtprotoProtocolTag.INTERMEDIATE,
            MtprotoProtocolTag.PADDED_INTERMEDIATE -> nextIntermediateLen(plain, offset, avail)
        }
    }

    private fun nextAbridgedLen(plain: ByteArray, offset: Int, avail: Int): Int? {
        val first = plain[offset].toInt() and 0xFF
        val headerLen: Int
        val payloadLen: Int
        if (first == 0x7F || first == 0xFF) {
            if (avail < 4) return null
            val words = (plain[offset + 1].toInt() and 0xFF) or
                ((plain[offset + 2].toInt() and 0xFF) shl 8) or
                ((plain[offset + 3].toInt() and 0xFF) shl 16)
            payloadLen = words * 4
            headerLen = 4
        } else {
            payloadLen = (first and 0x7F) * 4
            headerLen = 1
        }
        if (payloadLen <= 0 || payloadLen > MAX_PACKET_BYTES) return 0
        val packetLen = headerLen + payloadLen
        return if (avail < packetLen) null else packetLen
    }

    private fun nextIntermediateLen(plain: ByteArray, offset: Int, avail: Int): Int? {
        if (avail < 4) return null
        val payloadLen = ((plain[offset].toInt() and 0xFF) or
            ((plain[offset + 1].toInt() and 0xFF) shl 8) or
            ((plain[offset + 2].toInt() and 0xFF) shl 16) or
            ((plain[offset + 3].toInt() and 0xFF) shl 24)) and 0x7FFFFFFF
        if (payloadLen <= 0 || payloadLen > MAX_PACKET_BYTES) return 0
        val packetLen = 4 + payloadLen
        return if (avail < packetLen) null else packetLen
    }

    companion object {
        const val MAX_PACKET_BYTES: Int = 16 * 1024 * 1024
    }
}
