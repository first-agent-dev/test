package io.github.firstagentdev.byezapret

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel

/**
 * SOCKS5 UDP association of one app socket. The engine sends everything of one association to
 * its first destination, so every destination gets an engine association of its own.
 */
internal class RelayUdpLink(private val relay: Relay, private val app: RelayWire) : RelayLink {
    private val appSide = DatagramChannel.open().apply { bind(InetSocketAddress(Relay.LOOPBACK, 0)) }
    private var appAddress: SocketAddress? = null
    private var closed = false

    /** Least recently used first. */
    private val flows = LinkedHashMap<SocksAddress, Flow>(16, 0.75f, true)
    private val closedQuic = HashSet<SocksAddress>()

    init {
        relay.select(appSide, ::onAppDatagram)
        app.handOver { onControl() }
        val port = (appSide.localAddress as InetSocketAddress).port
        app.write(byteArrayOf(5, 0, 0) + SocksAddress.bytes(Relay.LOOPBACK, port))
        sweepLater()
    }

    override fun stop() = close(ConnectionEnd.STOPPED)

    /** The next datagram to the same destination opens it again, through the copy in use then. */
    override fun leave(port: EnginePort, unansweredOnly: Boolean) =
        flows.values.filter { it.via.port == port.port && !(unansweredOnly && it.answered) }.forEach { drop(it, ConnectionEnd.STOPPED) }

    /** The association lives as long as its TCP connection. The app sends nothing over it. */
    private fun onControl() {
        val bytes = relay.buffer.apply { clear() }
        val count = runCatching { app.channel.read(bytes) }.getOrDefault(-1)
        if (count < 0) close(ConnectionEnd.APP)
    }

    private fun onAppDatagram(key: SelectionKey) {
        repeat(DATAGRAMS_PER_TURN) {
            val bytes = relay.buffer.apply { clear() }
            val from = runCatching { appSide.receive(bytes) }.getOrNull() ?: return
            if (appAddress == null) appAddress = from
            bytes.flip()
            if (from != appAddress || bytes.remaining() < 4 || bytes.get(2).toInt() != 0) return@repeat // a stranger or a fragment
            bytes.position(3)
            val to = runCatching { SocksAddress.read(bytes) }.getOrNull() ?: return@repeat
            flow(to)?.send(ByteArray(bytes.remaining()).also(bytes::get))
        }
    }

    private fun flow(to: SocksAddress): Flow? {
        flows[to]?.let { if (!it.mayRetry()) return it else flows -= to }
        // A new destination is decided by the table current now; a flow already open keeps its own.
        val table = relay.snapshot()
        if (to.port == HTTPS && to.isName && table.services.serviceOf(to.host) != null) {
            // CT-I07-2.3: the strategies of the list do nothing for QUIC. Without an answer the app turns to TCP.
            if (closedQuic.add(to)) relay.log.quicClosed()
            return null
        }
        if (flows.size >= MAX_DESTINATIONS) drop(flows.values.first())
        return runCatching { Flow(to, table) }.getOrNull()?.also { flows[to] = it }
    }

    private fun drop(flow: Flow, end: ConnectionEnd = ConnectionEnd.APP) {
        flow.close(end)
        flows -= flow.to
    }

    private fun sweepLater(): Unit = relay.after(IDLE_MS / 2) {
        if (!closed) {
            flows.values.filter { relay.now() - it.lastUsed >= IDLE_MS }.forEach { drop(it) }
            sweepLater()
        }
    }

    private fun close(end: ConnectionEnd) {
        if (closed) return
        closed = true
        flows.values.toList().forEach { it.close(end) }
        runCatching { appSide.close() }
        app.close()
        relay.forget(this)
    }

    /** One destination: a control connection to the engine and the engine's UDP port. */
    private inner class Flow(val to: SocksAddress, val table: RouteTable) {
        val via = table.portFor(to.host.takeIf { to.isName })
        val answered: Boolean get() = firstByteAt != null
        private val time = System.currentTimeMillis()
        private val network = relay.network()
        private val openedAt = relay.now()
        private val control: RelayWire
        private val engineSide = DatagramChannel.open()
        private var stage = 0
        private var controlInbox = ByteArray(0)
        private var header: ByteArray? = null
        private var ip: InetAddress? = null
        private var ready = false
        private val waiting = ArrayDeque<ByteArray>()
        private var firstByteAt: Long? = null
        private var up = 0L
        private var down = 0L
        private var ended = false
        var lastUsed = openedAt
            private set

        init {
            val channel = SocketChannel.open()
            control = relay.wire(channel, ::onControlReady)
            control.want(if (channel.connect(InetSocketAddress(Relay.LOOPBACK, via.port))) SelectionKey.OP_WRITE else SelectionKey.OP_CONNECT)
            if (to.ip != null) resolved(listOf(to.ip)) else relay.lookup(to.host, ::resolved)
        }

        /** A failed destination stays silent for a while: a dead name must not cost a lookup per datagram. */
        fun mayRetry(): Boolean = ended && relay.now() - lastUsed >= RETRY_MS

        fun send(payload: ByteArray) {
            if (ended) return
            lastUsed = relay.now()
            up += payload.size
            if (ready) forward(payload) else if (waiting.size < MAX_WAITING) waiting += payload
        }

        fun close(end: ConnectionEnd) {
            if (ended) return
            ended = true
            control.close()
            runCatching { engineSide.close() }
            val service = relay.snapshot().services.serviceOf(to.host) ?: return relay.log.other(Outcome.UNKNOWN, up, down)
            relay.log.selected(
                ConnectionRecord(
                    time = time,
                    network = network,
                    service = service,
                    host = to.host,
                    proto = "udp",
                    helloBytes = 0,
                    attempts = listOf(
                        Attempt(via.strategyId, ip?.hostAddress.orEmpty(), if (ip == null) Outcome.DNS else Outcome.UNKNOWN, relay.now() - openedAt),
                    ),
                    firstByteMs = firstByteAt?.let { it - openedAt },
                    up = up,
                    down = down,
                    stall = null,
                    pauseMs = 0,
                    end = end,
                ),
            )
        }

        private fun resolved(found: List<InetAddress>) {
            if (ended) return
            val address = found.firstOrNull() ?: return close(ConnectionEnd.SERVER)
            ip = address
            header = byteArrayOf(0, 0, 0) + SocksAddress.bytes(address, to.port)
            flush()
        }

        private fun onControlReady(key: SelectionKey) {
            try {
                if (stage == 0) {
                    control.channel.finishConnect()
                    control.want(SelectionKey.OP_CONNECT or SelectionKey.OP_WRITE, false)
                    control.want(SelectionKey.OP_READ)
                    control.write(byteArrayOf(5, 1, 0))
                    stage = 1
                    return
                }
                if (key.isWritable) control.flush()
                val bytes = relay.buffer.apply { clear() }
                if (control.channel.read(bytes) < 0) return close(ConnectionEnd.SERVER)
                bytes.flip()
                controlInbox += ByteArray(bytes.remaining()).also(bytes::get)
                if (stage == 1 && controlInbox.size >= 2) {
                    controlInbox = controlInbox.copyOfRange(2, controlInbox.size)
                    control.write(byteArrayOf(5, UDP_ASSOCIATE, 0, 1, 0, 0, 0, 0, 0, 0))
                    stage = 2
                }
                if (stage == 2 && controlInbox.size >= 4) {
                    val address = SocksAddress.read(ByteBuffer.wrap(controlInbox, 3, controlInbox.size - 3)) ?: return
                    if (controlInbox[1].toInt() != 0) return close(ConnectionEnd.SERVER)
                    engineSide.connect(InetSocketAddress(Relay.LOOPBACK, address.port))
                    relay.select(engineSide) { onEngineDatagram() }
                    stage = 3
                    flush()
                }
            } catch (failure: Exception) {
                relay.linkFailed(failure)
                close(ConnectionEnd.CUT)
            }
        }

        private fun flush() {
            if (stage != 3 || header == null) return
            ready = true
            while (waiting.isNotEmpty()) forward(waiting.removeFirst())
        }

        /** A datagram that does not fit is lost, as on any network. */
        private fun forward(payload: ByteArray) {
            runCatching { engineSide.write(ByteBuffer.wrap(header!! + payload)) }
        }

        /** The engine has already put the real address in front, so the datagram goes back unchanged. */
        private fun onEngineDatagram() {
            repeat(DATAGRAMS_PER_TURN) {
                val bytes = relay.buffer.apply { clear() }
                val count = runCatching { engineSide.read(bytes) }.getOrDefault(0)
                if (count <= 0) return
                bytes.flip()
                bytes.position(3)
                if (runCatching { SocksAddress.read(bytes) }.getOrNull() == null) return@repeat
                lastUsed = relay.now()
                if (firstByteAt == null) firstByteAt = lastUsed
                down += bytes.remaining()
                bytes.position(0)
                runCatching { appSide.send(bytes, appAddress) }
            }
        }
    }

    private companion object {
        const val UDP_ASSOCIATE: Byte = 3
        const val HTTPS = 443
        const val DATAGRAMS_PER_TURN = 32
        const val MAX_DESTINATIONS = 32
        const val MAX_WAITING = 64

        /** HEV closes a silent UDP session after the same minute. */
        const val IDLE_MS = 60_000L
        const val RETRY_MS = 5_000L
    }
}
