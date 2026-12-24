package io.github.firstagentdev.byezapret

import kotlin.random.Random

/**
 * CT-I07-3.7 (INV11): the ClientHello the lab sends by itself, so a check needs no app and no traffic.
 * It has the shape our phone logs show for YouTube: TLS 1.3 with a post-quantum key, about 1550 bytes
 * (two TCP segments), extensions in random order. Nobody has the private keys: the lab only waits for
 * the first answer of the server and goes no further.
 */
internal object LabHello {
    private const val X25519 = 0x001d
    private const val X25519_MLKEM768 = 0x11ec

    /** What Chrome's network stack (Cronet), which the YouTube app uses, offers. */
    private val CIPHERS = listOf(
        0x1301, 0x1302, 0x1303, 0xc02b, 0xc02f, 0xc02c, 0xc030, 0xcca9, 0xcca8, 0xc013, 0xc014, 0x009c, 0x009d, 0x002f, 0x0035,
    )
    private val SIGNATURES = listOf(0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501, 0x0806, 0x0601)

    fun of(host: String, random: Random = Random.Default): ByteArray {
        // Meaningless values servers must skip (RFC 8701). Two extensions may not share a type.
        val grease = (0..15).map { it * 0x1010 + 0x0a0a }.shuffled(random)
        val name = host.toByteArray(Charsets.US_ASCII)
        val extensions = listOf(
            extension(0x0000, block(byteArrayOf(0) + block(name))),
            extension(0x0017),
            extension(0xff01, byteArrayOf(0)),
            extension(0x000a, block(shorts(listOf(grease[0], X25519_MLKEM768, X25519, 0x0017, 0x0018)))),
            extension(0x000b, byteArrayOf(1, 0)),
            extension(0x0023),
            extension(0x0010, block(protocol("h2") + protocol("http/1.1"))),
            extension(0x0005, byteArrayOf(1, 0, 0, 0, 0)),
            extension(0x000d, block(shorts(SIGNATURES))),
            extension(0x0012),
            extension(
                0x0033,
                block(
                    short(grease[0]) + block(ByteArray(1)) +
                        short(X25519_MLKEM768) + block(mlKemKey(random) + random.nextBytes(32)) +
                        short(X25519) + block(random.nextBytes(32)),
                ),
            ),
            extension(0x002d, byteArrayOf(1, 1)),
            extension(0x002b, short(grease[1]).let { byteArrayOf(6) + it + short(0x0304) + short(0x0303) }),
            extension(0x001b, byteArrayOf(2, 0, 2)),
        ).shuffled(random)
        val body = short(0x0303) + random.nextBytes(32) +
            byteArrayOf(32) + random.nextBytes(32) +
            block(shorts(listOf(grease[2]) + CIPHERS)) +
            byteArrayOf(1, 0) +
            block(extension(grease[3]) + extensions.reduce(ByteArray::plus) + extension(grease[4], ByteArray(1)))
        val handshake = byteArrayOf(1, 0) + block(body)
        return byteArrayOf(22, 3, 1) + block(handshake)
    }

    /**
     * An ML-KEM-768 public key: 768 numbers below 3329, 12 bits each, and 32 bytes. A server checks
     * the numbers and refuses a key of plain random bytes.
     */
    private fun mlKemKey(random: Random): ByteArray {
        val numbers = ByteArray(1152)
        for (at in numbers.indices step 3) {
            val first = random.nextInt(3329)
            val second = random.nextInt(3329)
            numbers[at] = first.toByte()
            numbers[at + 1] = (first shr 8 or (second and 0xf shl 4)).toByte()
            numbers[at + 2] = (second shr 4).toByte()
        }
        return numbers + random.nextBytes(32)
    }

    private fun extension(type: Int, value: ByteArray = ByteArray(0)) = short(type) + block(value)
    private fun protocol(name: String) = byteArrayOf(name.length.toByte()) + name.toByteArray(Charsets.US_ASCII)
    private fun block(value: ByteArray) = short(value.size) + value
    private fun shorts(values: List<Int>) = values.map(::short).reduce(ByteArray::plus)
    private fun short(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
}
