package io.github.firstagentdev.byezapret

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct TCP fallback transport to official Telegram DC endpoints (CT-I04-2.2).
 */
class TgDirectTcpTransport(
    private val connectTimeoutMs: Int = 8_000,
) : TgUpstreamConnector {

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val host = DC_IPV4_HOSTS[absDc] ?: throw IOException("No TCP host for Telegram DC $absDc")
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, 443), connectTimeoutMs)
        val input = socket.getInputStream()
        val output = socket.getOutputStream()

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.DIRECT_TCP
            override val label: String = "tcp:dc$absDc"

            override fun send(data: ByteArray) {
                output.write(data)
                output.flush()
            }

            override fun receive(): ByteArray? {
                val buf = ByteArray(16 * 1024)
                val read = input.read(buf)
                if (read <= 0) return null
                return buf.copyOf(read)
            }

            override fun close() {
                try {
                    socket.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    companion object {
        // Official Telegram production DC IPv4 addresses (DC 1..5).
        private val DC_IPV4_HOSTS: Map<Int, String> = mapOf(
            1 to "149.154.175.53",
            2 to "149.154.167.51",
            3 to "149.154.175.100",
            4 to "149.154.167.91",
            5 to "91.108.56.130",
        )
    }
}

data class TgSessionSummary(
    val dcIdx: Int?,
    val transportKind: TgTransportKind?,
    val bytesClientToUpstream: Long,
    val bytesUpstreamToClient: Long,
    val error: String? = null,
)

/**
 * Pure-Kotlin per-connection MTProto obf2 <-> upstream bidirectional relay session (CT-I04-2.3).
 *
 * Lifecycle guarantees:
 * - Reads exact 64-byte obf2 init frame; rejects malformed frames cleanly without throwing.
 * - Connects upstream via TgTransportChain (H2/WS/CF-WS/TCP).
 * - Pumps client->upstream (decrypted MTProto stream) and upstream->client (re-encrypted MTProto stream)
 *   concurrently, tearing down BOTH sides deterministically when either side closes or errors.
 */
class TgRelaySession(
    private val secretHex: String,
    private val h2MediaEnabled: Boolean,
    private val transportChain: TgTransportChain,
    private val relayExecutor: ExecutorService,
    private val sensitiveDomains: Collection<String> = emptyList(),
) {
    fun handle(clientSocket: Socket): TgSessionSummary {
        var dcIdx: Int? = null
        var transportKind: TgTransportKind? = null
        var c2uBytes = 0L
        var u2cBytes = 0L

        try {
            clientSocket.tcpNoDelay = true
            clientSocket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val clientIn = clientSocket.getInputStream()
            val clientOut = clientSocket.getOutputStream()

            val initFrame = readExactly(clientIn, MtprotoObf2.INIT_SIZE)
                ?: return TgSessionSummary(null, null, 0, 0, "Client closed before 64-byte obf2 init")

            val handshake = MtprotoObf2.parseClientInit(initFrame, secretHex)
            if (handshake is Obf2HandshakeResult.Rejected) {
                return TgSessionSummary(null, null, 0, 0, handshake.reason)
            }
            val obf2 = (handshake as Obf2HandshakeResult.Accepted).session
            dcIdx = obf2.dcIdx

            // Remove handshake read timeout for long-lived MTProto streams.
            clientSocket.soTimeout = 0

            val connectResult = transportChain.connect(
                dcIdx = obf2.dcIdx,
                isMediaDc = obf2.isMediaDc,
                h2MediaEnabled = h2MediaEnabled,
            )
            if (connectResult is TgConnectResult.Failed) {
                return TgSessionSummary(dcIdx, null, 0, 0, connectResult.reason)
            }
            val upstream = (connectResult as TgConnectResult.Connected).connection
            transportKind = upstream.kind

            val tornDown = AtomicBoolean(false)
            fun tearDownBoth() {
                if (tornDown.compareAndSet(false, true)) {
                    try {
                        upstream.close()
                    } catch (_: IOException) {
                    }
                    try {
                        clientSocket.close()
                    } catch (_: IOException) {
                    }
                }
            }

            if (upstream.kind == TgTransportKind.H2_MEDIA) {
                // HTTP/2 POST /api transport exchanges unframed MTProto packets (no outbound obf2).
                val h2Error = java.util.concurrent.atomic.AtomicReference<String?>(null)
                val u2cFuture = relayExecutor.submit<Long> {
                    var total = 0L
                    try {
                        while (!tornDown.get()) {
                            val replyBody = upstream.receive() ?: break
                            if (replyBody.isEmpty()) continue
                            val framed = MtprotoPacketFramer.encodeReply(replyBody, obf2.protocolTag)
                            val clientWire = obf2.serverToClientEncryptor.update(framed)
                            clientOut.write(clientWire)
                            clientOut.flush()
                            total += replyBody.size
                        }
                    } catch (failure: Exception) {
                        if (!tornDown.get()) {
                            h2Error.compareAndSet(null, "u2c: ${failure.message ?: failure.javaClass.simpleName}")
                        }
                    } finally {
                        tearDownBoth()
                    }
                    total
                }

                try {
                    while (!tornDown.get()) {
                        val packet = MtprotoPacketFramer.readPacket(
                            clientIn,
                            obf2.clientToServerDecryptor,
                            obf2.protocolTag,
                        ) ?: break
                        upstream.send(packet)
                        c2uBytes += packet.size
                    }
                } catch (failure: Exception) {
                    if (!tornDown.get()) {
                        h2Error.compareAndSet(null, "c2u: ${failure.message ?: failure.javaClass.simpleName}")
                    }
                } finally {
                    tearDownBoth()
                }

                u2cBytes = try {
                    u2cFuture.get(2, java.util.concurrent.TimeUnit.SECONDS)
                } catch (_: java.util.concurrent.TimeoutException) {
                    u2cFuture.cancel(true)
                    0L
                } catch (_: Exception) {
                    0L
                }
                val safeH2Err = h2Error.get()?.let {
                    TgLogCensor.censor(it, secrets = listOf(secretHex), sensitiveDomains = sensitiveDomains)
                }
                return TgSessionSummary(dcIdx, transportKind, c2uBytes, u2cBytes, safeH2Err)
            }

            // Stream transports (WS / CF-WS / TCP): re-encrypt outbound with plain MTProto obf2.
            val outboundObf2 = MtprotoObf2.buildPlainUpstreamInit(
                protocolTag = obf2.protocolTag,
                dcIdx = obf2.dcIdx,
            )
            upstream.send(outboundObf2.wireInit)

            // Pump upstream -> client on a worker thread.
            val u2cFuture = relayExecutor.submit<Long> {
                var total = 0L
                try {
                    while (!tornDown.get()) {
                        val upstreamWireChunk = upstream.receive() ?: break
                        if (upstreamWireChunk.isEmpty()) continue
                        val plainChunk = outboundObf2.upstreamDecryptor.update(upstreamWireChunk)
                        val clientWireChunk = obf2.serverToClientEncryptor.update(plainChunk)
                        clientOut.write(clientWireChunk)
                        clientOut.flush()
                        total += plainChunk.size
                    }
                } catch (_: IOException) {
                    // Expected on teardown or peer reset.
                } finally {
                    tearDownBoth()
                }
                total
            }

            // Pump client -> upstream on the current session thread.
            try {
                val buf = ByteArray(16 * 1024)
                while (!tornDown.get()) {
                    val read = clientIn.read(buf)
                    if (read <= 0) break
                    val plainChunk = obf2.clientToServerDecryptor.update(buf, 0, read)
                    if (plainChunk.isNotEmpty()) {
                        val upstreamWireChunk = outboundObf2.upstreamEncryptor.update(plainChunk)
                        upstream.send(upstreamWireChunk)
                        c2uBytes += plainChunk.size
                    }
                }
            } catch (_: IOException) {
                // Expected on teardown or peer reset.
            } finally {
                tearDownBoth()
            }

            u2cBytes = try {
                u2cFuture.get(2, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                u2cFuture.cancel(true)
                0L
            } catch (_: Exception) {
                0L
            }
            return TgSessionSummary(dcIdx, transportKind, c2uBytes, u2cBytes, null)
        } catch (failure: Exception) {
            val safeError = TgLogCensor.censor(
                failure.message ?: failure.javaClass.simpleName,
                secrets = listOf(secretHex),
                sensitiveDomains = sensitiveDomains,
            )
            return TgSessionSummary(dcIdx, transportKind, c2uBytes, u2cBytes, safeError)
        } finally {
            try {
                clientSocket.close()
            } catch (_: IOException) {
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

    companion object {
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
