package io.github.firstagentdev.byezapret

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** A small loopback-only SOCKS5 CONNECT proxy for the app's explicit Proxy mode. */
internal class Socks5ProxyServer(
    private val port: Int = DEFAULT_PORT,
    private val maxClients: Int = DEFAULT_MAX_CLIENTS,
) : Closeable {
    init {
        require(maxClients > 0) { "maxClients must be positive" }
    }

    private val listener = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName(LOOPBACK), port))
    }
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val rejectedClients = AtomicLong()
    @Volatile private var running = true

    /** The actually-bound loopback port (differs from [port] when 0 was requested). */
    val boundPort: Int get() = listener.localPort

    /** Connections rejected by the concurrency cap (R4-02). */
    val rejectedClientCount: Long get() = rejectedClients.get()

    /** Currently admitted client sockets holding a concurrency slot. */
    val activeClientCount: Int get() = clients.size

    fun start() {
        thread(name = "socks5-accept", isDaemon = true) {
            while (running) {
                try {
                    val client = listener.accept()
                    if (clients.size >= maxClients) {
                        // R4-02: thread-per-connection is bounded by this hard slot cap —
                        // beyond it the socket is accepted and closed at once (prompt EOF).
                        rejectedClients.incrementAndGet()
                        closeQuietly(client)
                        continue
                    }
                    clients += client
                    thread(name = "socks5-client", isDaemon = true) { handle(client) }
                } catch (_: SocketException) {
                    if (running) close()
                } catch (_: IOException) {
                    if (running) close()
                }
            }
        }
    }

    private fun handle(client: Socket) {
        var upstream: Socket? = null
        try {
            client.use { downstream ->
                downstream.soTimeout = IO_TIMEOUT_MS
                val input = DataInputStream(downstream.getInputStream())
                val output = downstream.getOutputStream()

                if (input.readUnsignedByte() != SOCKS_VERSION) throw IOException("Unsupported SOCKS version")
                val methodCount = input.readUnsignedByte()
                var noAuthOffered = false
                repeat(methodCount) {
                    if (input.readUnsignedByte() == NO_AUTH) noAuthOffered = true
                }
                output.write(byteArrayOf(SOCKS_VERSION.toByte(), if (noAuthOffered) NO_AUTH.toByte() else NO_ACCEPTABLE.toByte()))
                output.flush()
                if (!noAuthOffered) return

                val version = input.readUnsignedByte()
                val command = input.readUnsignedByte()
                input.readUnsignedByte() // reserved
                val addressType = input.readUnsignedByte()
                if (version != SOCKS_VERSION || command != CONNECT) {
                    writeReply(output, GENERAL_FAILURE)
                    return
                }

                val host = when (addressType) {
                    IPV4 -> InetAddress.getByAddress(ByteArray(4) { input.readUnsignedByte().toByte() }).hostAddress
                    DOMAIN -> {
                        val length = input.readUnsignedByte()
                        String(ByteArray(length) { input.readUnsignedByte().toByte() }, Charsets.US_ASCII)
                    }
                    IPV6 -> InetAddress.getByAddress(ByteArray(16) { input.readUnsignedByte().toByte() }).hostAddress
                    else -> {
                        writeReply(output, ADDRESS_UNSUPPORTED)
                        return
                    }
                }
                val destinationPort = (input.readUnsignedByte() shl 8) or input.readUnsignedByte()

                val remote = try {
                    Socket().apply {
                        connect(InetSocketAddress(host, destinationPort), CONNECT_TIMEOUT_MS)
                        soTimeout = IO_TIMEOUT_MS
                    }
                } catch (_: IOException) {
                    writeReply(output, CONNECTION_REFUSED)
                    return
                }
                upstream = remote
                writeReply(output, SUCCEEDED)

                val remoteToClient = thread(name = "socks5-downstream", isDaemon = true) {
                    try {
                        remote.getInputStream().copyTo(downstream.getOutputStream())
                        downstream.getOutputStream().flush()
                    } catch (_: IOException) {
                        // The peer closed or timed out; close both directions below.
                    } finally {
                        closeQuietly(downstream)
                        closeQuietly(remote)
                    }
                }
                try {
                    downstream.getInputStream().copyTo(remote.getOutputStream())
                    remote.getOutputStream().flush()
                } catch (_: IOException) {
                    // The peer closed or timed out.
                } finally {
                    closeQuietly(downstream)
                    closeQuietly(remote)
                    remoteToClient.join(IO_TIMEOUT_MS.toLong())
                }
            }
        } catch (_: IOException) {
            // Malformed client handshake or a disconnected peer; isolate it to this connection.
        } finally {
            clients.remove(client)
            closeQuietly(upstream)
            closeQuietly(client)
        }
    }

    private fun writeReply(output: java.io.OutputStream, status: Int) {
        // 0.0.0.0:0 is valid as the bound-address placeholder for this local CONNECT proxy.
        output.write(byteArrayOf(SOCKS_VERSION.toByte(), status.toByte(), 0, IPV4.toByte(), 0, 0, 0, 0, 0, 0))
        output.flush()
    }

    override fun close() {
        if (!running) return
        running = false
        closeQuietly(listener)
        clients.forEach(::closeQuietly)
        clients.clear()
    }

    private fun closeQuietly(closeable: Closeable?) {
        try {
            closeable?.close()
        } catch (_: IOException) {
            // Best-effort shutdown.
        }
    }

    companion object {
        const val DEFAULT_PORT = 1080
        const val DEFAULT_MAX_CLIENTS = 64
        private const val LOOPBACK = "127.0.0.1"
        private const val SOCKS_VERSION = 5
        private const val NO_AUTH = 0
        private const val NO_ACCEPTABLE = 0xff
        private const val CONNECT = 1
        private const val IPV4 = 1
        private const val DOMAIN = 3
        private const val IPV6 = 4
        private const val SUCCEEDED = 0
        private const val GENERAL_FAILURE = 1
        private const val CONNECTION_REFUSED = 5
        private const val ADDRESS_UNSUPPORTED = 8
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val IO_TIMEOUT_MS = 30_000
    }
}
