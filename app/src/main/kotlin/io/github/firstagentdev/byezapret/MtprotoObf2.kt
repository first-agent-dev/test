package io.github.firstagentdev.byezapret

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class MtprotoProtocolTag(val bytes: ByteArray) {
    ABRIDGED(byteArrayOf(0xef.toByte(), 0xef.toByte(), 0xef.toByte(), 0xef.toByte())),
    INTERMEDIATE(byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte())),
    PADDED_INTERMEDIATE(byteArrayOf(0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte()));

    companion object {
        fun fromSlice(buffer: ByteArray, offset: Int): MtprotoProtocolTag? {
            if (offset + 4 > buffer.size) return null
            return entries.firstOrNull { tag ->
                tag.bytes[0] == buffer[offset] &&
                    tag.bytes[1] == buffer[offset + 1] &&
                    tag.bytes[2] == buffer[offset + 2] &&
                    tag.bytes[3] == buffer[offset + 3]
            }
        }
    }
}

class Obf2StreamCipher internal constructor(
    private val cipher: Cipher,
) {
    fun update(input: ByteArray, offset: Int = 0, length: Int = input.size - offset): ByteArray {
        require(offset >= 0 && length >= 0 && offset + length <= input.size) {
            "Invalid slice: offset=$offset length=$length size=${input.size}"
        }
        if (length == 0) return ByteArray(0)
        return cipher.update(input, offset, length) ?: ByteArray(0)
    }
}

data class Obf2Session(
    val protocolTag: MtprotoProtocolTag,
    val dcIdx: Int,
    val isMediaDc: Boolean,
    val clientToServerDecryptor: Obf2StreamCipher,
    val serverToClientEncryptor: Obf2StreamCipher,
)

data class Obf2OutboundInit(
    val wireInit: ByteArray,
    val upstreamEncryptor: Obf2StreamCipher,
    val upstreamDecryptor: Obf2StreamCipher,
)

sealed interface Obf2HandshakeResult {
    data class Accepted(val session: Obf2Session) : Obf2HandshakeResult
    data class Rejected(val reason: String) : Obf2HandshakeResult
}

object MtprotoObf2 {
    const val INIT_SIZE = 64
    private const val KEY_OFFSET = 8
    private const val KEY_LENGTH = 32
    private const val IV_OFFSET = 40
    private const val IV_LENGTH = 16
    private const val REV_LENGTH = 48
    private const val PROTO_TAG_OFFSET = 56
    private const val DC_IDX_OFFSET = 60

    fun parseClientInit(init: ByteArray, secretHex: String): Obf2HandshakeResult {
        if (init.size != INIT_SIZE) {
            return Obf2HandshakeResult.Rejected("Handshake must be exactly $INIT_SIZE bytes")
        }
        val secretBytes = decodeSecretBytes(secretHex)
            ?: return Obf2HandshakeResult.Rejected("Invalid 32-char hex secret")

        val decryptKey = sha256(init.copyOfRange(KEY_OFFSET, KEY_OFFSET + KEY_LENGTH), secretBytes)
        val decryptIv = init.copyOfRange(IV_OFFSET, IV_OFFSET + IV_LENGTH)

        val reversed = init.copyOfRange(KEY_OFFSET, KEY_OFFSET + REV_LENGTH).reversedArray()
        val encryptKey = sha256(reversed.copyOfRange(0, KEY_LENGTH), secretBytes)
        val encryptIv = reversed.copyOfRange(KEY_LENGTH, KEY_LENGTH + IV_LENGTH)

        val decryptCipher = createAesCtrCipher(decryptKey, decryptIv)
        val decryptedInit = decryptCipher.update(init) ?: ByteArray(0)
        if (decryptedInit.size != INIT_SIZE) {
            return Obf2HandshakeResult.Rejected("Unexpected AES-CTR output length")
        }

        val protocolTag = MtprotoProtocolTag.fromSlice(decryptedInit, PROTO_TAG_OFFSET)
            ?: return Obf2HandshakeResult.Rejected("Unsupported MTProto protocol tag")

        val low = decryptedInit[DC_IDX_OFFSET].toInt() and 0xFF
        val high = decryptedInit[DC_IDX_OFFSET + 1].toInt()
        val dcIdx = (high shl 8) or low
        if (dcIdx == 0) {
            return Obf2HandshakeResult.Rejected("Invalid DC index 0")
        }

        val encryptCipher = createAesCtrCipher(encryptKey, encryptIv)
        return Obf2HandshakeResult.Accepted(
            Obf2Session(
                protocolTag = protocolTag,
                dcIdx = dcIdx,
                isMediaDc = dcIdx < 0,
                clientToServerDecryptor = Obf2StreamCipher(decryptCipher),
                serverToClientEncryptor = Obf2StreamCipher(encryptCipher),
            ),
        )
    }

    /**
     * Builds a valid 64-byte obfuscated MTProto client init frame plus the client-side
     * paired ciphers (encryptor advanced past the 64-byte init, decryptor at offset 0).
     */
    fun buildClientInit(
        secretHex: String,
        protocolTag: MtprotoProtocolTag,
        dcIdx: Int,
        seed56: ByteArray,
    ): Pair<ByteArray, Pair<Obf2StreamCipher, Obf2StreamCipher>> {
        require(seed56.size == PROTO_TAG_OFFSET) { "seed56 must be $PROTO_TAG_OFFSET bytes" }
        require(dcIdx != 0) { "dcIdx must be non-zero" }
        val secretBytes = decodeSecretBytes(secretHex)
            ?: throw IllegalArgumentException("Invalid 32-char hex secret")

        val plainInit = ByteArray(INIT_SIZE)
        System.arraycopy(seed56, 0, plainInit, 0, PROTO_TAG_OFFSET)
        System.arraycopy(protocolTag.bytes, 0, plainInit, PROTO_TAG_OFFSET, 4)
        plainInit[DC_IDX_OFFSET] = (dcIdx and 0xFF).toByte()
        plainInit[DC_IDX_OFFSET + 1] = ((dcIdx shr 8) and 0xFF).toByte()

        val encryptKey = sha256(plainInit.copyOfRange(KEY_OFFSET, KEY_OFFSET + KEY_LENGTH), secretBytes)
        val encryptIv = plainInit.copyOfRange(IV_OFFSET, IV_OFFSET + IV_LENGTH)

        val reversed = plainInit.copyOfRange(KEY_OFFSET, KEY_OFFSET + REV_LENGTH).reversedArray()
        val decryptKey = sha256(reversed.copyOfRange(0, KEY_LENGTH), secretBytes)
        val decryptIv = reversed.copyOfRange(KEY_LENGTH, KEY_LENGTH + IV_LENGTH)

        val clientEncryptCipher = createAesCtrCipher(encryptKey, encryptIv)
        val encryptedFull = clientEncryptCipher.update(plainInit) ?: ByteArray(INIT_SIZE)

        // Bytes 0..55 remain plaintext (they carry the key/IV material); bytes 56..63 are encrypted.
        val wireInit = ByteArray(INIT_SIZE)
        System.arraycopy(plainInit, 0, wireInit, 0, PROTO_TAG_OFFSET)
        System.arraycopy(encryptedFull, PROTO_TAG_OFFSET, wireInit, PROTO_TAG_OFFSET, INIT_SIZE - PROTO_TAG_OFFSET)

        val clientDecryptCipher = createAesCtrCipher(decryptKey, decryptIv)
        return wireInit to (Obf2StreamCipher(clientEncryptCipher) to Obf2StreamCipher(clientDecryptCipher))
    }

    /**
     * Builds a 64-byte plain MTProto obf2 init frame (no proxy secret; key = init[8..40])
     * required by official Telegram DC endpoints (wss://kws*.web.telegram.org/apiws and DC:443).
     */
    fun buildPlainUpstreamInit(
        protocolTag: MtprotoProtocolTag,
        dcIdx: Int,
        seed56: ByteArray = generateSafeSeed56(),
    ): Obf2OutboundInit {
        require(seed56.size == PROTO_TAG_OFFSET) { "seed56 must be $PROTO_TAG_OFFSET bytes" }
        require(dcIdx != 0) { "dcIdx must be non-zero" }

        val plainInit = ByteArray(INIT_SIZE)
        System.arraycopy(seed56, 0, plainInit, 0, PROTO_TAG_OFFSET)
        System.arraycopy(protocolTag.bytes, 0, plainInit, PROTO_TAG_OFFSET, 4)
        plainInit[DC_IDX_OFFSET] = (dcIdx and 0xFF).toByte()
        plainInit[DC_IDX_OFFSET + 1] = ((dcIdx shr 8) and 0xFF).toByte()

        val encryptKey = plainInit.copyOfRange(KEY_OFFSET, KEY_OFFSET + KEY_LENGTH)
        val encryptIv = plainInit.copyOfRange(IV_OFFSET, IV_OFFSET + IV_LENGTH)

        val reversed = plainInit.copyOfRange(KEY_OFFSET, KEY_OFFSET + REV_LENGTH).reversedArray()
        val decryptKey = reversed.copyOfRange(0, KEY_LENGTH)
        val decryptIv = reversed.copyOfRange(KEY_LENGTH, KEY_LENGTH + IV_LENGTH)

        val upstreamEncryptCipher = createAesCtrCipher(encryptKey, encryptIv)
        val encryptedFull = upstreamEncryptCipher.update(plainInit) ?: ByteArray(INIT_SIZE)

        val wireInit = ByteArray(INIT_SIZE)
        System.arraycopy(plainInit, 0, wireInit, 0, PROTO_TAG_OFFSET)
        System.arraycopy(encryptedFull, PROTO_TAG_OFFSET, wireInit, PROTO_TAG_OFFSET, INIT_SIZE - PROTO_TAG_OFFSET)

        val upstreamDecryptCipher = createAesCtrCipher(decryptKey, decryptIv)
        return Obf2OutboundInit(
            wireInit = wireInit,
            upstreamEncryptor = Obf2StreamCipher(upstreamEncryptCipher),
            upstreamDecryptor = Obf2StreamCipher(upstreamDecryptCipher),
        )
    }

    /**
     * Parses a 64-byte plain MTProto obf2 init frame (no proxy secret) — mirrors Telegram DC server side.
     */
    fun parsePlainUpstreamInit(init: ByteArray): Obf2HandshakeResult {
        if (init.size != INIT_SIZE) {
            return Obf2HandshakeResult.Rejected("Handshake must be exactly $INIT_SIZE bytes")
        }
        val decryptKey = init.copyOfRange(KEY_OFFSET, KEY_OFFSET + KEY_LENGTH)
        val decryptIv = init.copyOfRange(IV_OFFSET, IV_OFFSET + IV_LENGTH)

        val reversed = init.copyOfRange(KEY_OFFSET, KEY_OFFSET + REV_LENGTH).reversedArray()
        val encryptKey = reversed.copyOfRange(0, KEY_LENGTH)
        val encryptIv = reversed.copyOfRange(KEY_LENGTH, KEY_LENGTH + IV_LENGTH)

        val decryptCipher = createAesCtrCipher(decryptKey, decryptIv)
        val decryptedInit = decryptCipher.update(init) ?: ByteArray(0)
        if (decryptedInit.size != INIT_SIZE) {
            return Obf2HandshakeResult.Rejected("Unexpected AES-CTR output length")
        }
        val protocolTag = MtprotoProtocolTag.fromSlice(decryptedInit, PROTO_TAG_OFFSET)
            ?: return Obf2HandshakeResult.Rejected("Unsupported MTProto protocol tag")
        val low = decryptedInit[DC_IDX_OFFSET].toInt() and 0xFF
        val high = decryptedInit[DC_IDX_OFFSET + 1].toInt()
        val dcIdx = (high shl 8) or low
        if (dcIdx == 0) {
            return Obf2HandshakeResult.Rejected("Invalid DC index 0")
        }
        val encryptCipher = createAesCtrCipher(encryptKey, encryptIv)
        return Obf2HandshakeResult.Accepted(
            Obf2Session(
                protocolTag = protocolTag,
                dcIdx = dcIdx,
                isMediaDc = dcIdx < 0,
                clientToServerDecryptor = Obf2StreamCipher(decryptCipher),
                serverToClientEncryptor = Obf2StreamCipher(encryptCipher),
            ),
        )
    }

    fun isForbiddenSeedPrefix(seed56: ByteArray): Boolean {
        if (seed56.size < 8) return true
        if (seed56[0] == 0xef.toByte()) return true
        val first4 = ((seed56[0].toInt() and 0xFF) shl 24) or
            ((seed56[1].toInt() and 0xFF) shl 16) or
            ((seed56[2].toInt() and 0xFF) shl 8) or
            (seed56[3].toInt() and 0xFF)
        if (first4 == 0x48454144 || // HEAD
            first4 == 0x504f5354 || // POST
            first4 == 0x47455420 || // GET+space
            first4 == 0xeeeeeeee.toInt() ||
            first4 == 0xdddddddd.toInt()
        ) {
            return true
        }
        val second4 = ((seed56[4].toInt() and 0xFF) shl 24) or
            ((seed56[5].toInt() and 0xFF) shl 16) or
            ((seed56[6].toInt() and 0xFF) shl 8) or
            (seed56[7].toInt() and 0xFF)
        return second4 == 0
    }

    fun generateSafeSeed56(random: java.util.Random = java.security.SecureRandom()): ByteArray {
        val seed = ByteArray(PROTO_TAG_OFFSET)
        do {
            random.nextBytes(seed)
        } while (isForbiddenSeedPrefix(seed))
        return seed
    }

    private fun createAesCtrCipher(key: ByteArray, iv: ByteArray): Cipher {
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher
    }

    private fun sha256(part1: ByteArray, part2: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(part1)
        md.update(part2)
        return md.digest()
    }

    private fun decodeSecretBytes(secretHex: String): ByteArray? {
        val normalized = secretHex.trim().lowercase()
        if (normalized.length != 32 || !normalized.all { it in '0'..'9' || it in 'a'..'f' }) {
            return null
        }
        return ByteArray(16) { index ->
            normalized.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
