package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.InetAddress
import java.net.StandardSocketOptions
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

/** SOCKS5 address. [ip] is null when the client sent a site name. */
internal data class SocksAddress(val host: String, val ip: InetAddress?, val port: Int) {
    /** Some clients send an address as text in the name field. */
    val isName: Boolean get() = ip == null && ':' !in host && host.any(Char::isLetter)

    companion object {
        /** Reads type, address and port at the buffer's position. Null: more bytes are needed. */
        fun read(bytes: ByteBuffer): SocksAddress? = try {
            when (val type = bytes.get().toInt()) {
                1, 4 -> InetAddress.getByAddress(ByteArray(if (type == 1) 4 else 16).also(bytes::get))
                    .let { SocksAddress(it.hostAddress.orEmpty().substringBefore('%'), it, port(bytes)) }
                3 -> String(ByteArray(bytes.get().toInt() and 0xff).also(bytes::get), Charsets.ISO_8859_1)
                    .let { SocksAddress(it.trimEnd('.').lowercase(), null, port(bytes)) }
                else -> throw RelayProtocolException("unknown SOCKS address type $type")
            }
        } catch (_: BufferUnderflowException) {
            null
        }

        fun bytes(ip: InetAddress, port: Int): ByteArray =
            byteArrayOf(if (ip.address.size == 4) 1 else 4) + ip.address + byteArrayOf((port shr 8).toByte(), port.toByte())

        private fun port(bytes: ByteBuffer) = bytes.getShort().toInt() and 0xffff
    }
}

internal class RelayProtocolException(message: String) : IOException(message)

internal object ClientHello {
    const val MAX_BYTES = 16 * 1024

    fun isTls(bytes: ByteArray): Boolean = bytes.isNotEmpty() && bytes[0].toInt() == 22

    /** True when nothing more belongs to the first message, so it may go to the engine in one piece. */
    fun isWhole(bytes: ByteArray): Boolean = when {
        bytes.isEmpty() -> false
        !isTls(bytes) || bytes.size >= MAX_BYTES -> true
        bytes.size < 5 -> false
        else -> bytes.size >= 5 + ((bytes[3].toInt() and 0xff shl 8) or (bytes[4].toInt() and 0xff))
    }

    /** Open server name of a ClientHello, or null if there is none. */
    fun serverName(bytes: ByteArray): String? = try {
        val hello = ByteBuffer.wrap(bytes)
        fun skip(count: Int) { hello.position(hello.position() + count) }
        skip(RECORD_AND_HANDSHAKE + VERSION_AND_RANDOM)
        skip(hello.get().toInt() and 0xff) // session id
        skip(hello.getShort().toInt() and 0xffff) // cipher suites
        skip(hello.get().toInt() and 0xff) // compression
        skip(2)
        var name: String? = null
        while (isTls(bytes) && name == null && hello.remaining() >= 4) {
            val type = hello.getShort().toInt()
            val size = hello.getShort().toInt() and 0xffff
            if (type == 0) {
                skip(3)
                name = String(ByteArray(hello.getShort().toInt() and 0xffff).also(hello::get), Charsets.ISO_8859_1).lowercase()
            } else {
                skip(size)
            }
        }
        name
    } catch (_: RuntimeException) { // a cut or malformed hello has no readable name
        null
    }

    private const val RECORD_AND_HANDSHAKE = 5 + 4
    private const val VERSION_AND_RANDOM = 2 + 32
}

/**
 * One non-blocking socket. What the peer does not take yet is kept, and its source must not be read
 * meanwhile. A failed write only drops the bytes: the next read reports that the peer is gone.
 */
internal class RelayWire(val channel: SocketChannel, selector: Selector, onReady: (SelectionKey) -> Unit) {
    private val key: SelectionKey = channel.register(selector, 0, onReady)
    private var pending: ByteBuffer? = null
    val blocked: Boolean get() = pending != null

    fun want(operation: Int, on: Boolean = true) {
        if (key.isValid) key.interestOps(if (on) key.interestOps() or operation else key.interestOps() and operation.inv())
    }

    fun write(bytes: ByteArray) = write(ByteBuffer.wrap(bytes))

    fun write(bytes: ByteBuffer) {
        if (pending == null && !send(bytes)) return
        if (!bytes.hasRemaining()) return
        val kept = pending
        pending = ByteBuffer.allocate((kept?.remaining() ?: 0) + bytes.remaining()).apply {
            kept?.let(::put)
            put(bytes)
            flip()
        }
        want(SelectionKey.OP_WRITE)
    }

    /** Returns true once nothing is kept. */
    fun flush(): Boolean {
        pending?.let { kept ->
            if (send(kept) && kept.hasRemaining()) return false
        }
        pending = null
        want(SelectionKey.OP_WRITE, false)
        return true
    }

    private fun send(bytes: ByteBuffer): Boolean = try {
        channel.write(bytes)
        true
    } catch (_: IOException) {
        want(SelectionKey.OP_READ)
        false
    }

    fun handOver(onReady: (SelectionKey) -> Unit) {
        key.attach(onReady)
    }

    /** [reset]: tell the peer that the connection broke, as the other side told us. */
    fun close(reset: Boolean = false) {
        runCatching { if (reset) channel.setOption(StandardSocketOptions.SO_LINGER, 0) }
        runCatching { channel.close() }
    }
}
