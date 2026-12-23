package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ConnectionLog
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Relay
import io.github.firstagentdev.byezapret.ServiceHosts
import io.github.firstagentdev.byezapret.TcpSocketState
import java.io.DataInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal val LOCAL: InetAddress = InetAddress.getByName("127.0.0.1")

/** Real sockets, a real relay, and a stand-in for ByeDPI whose behaviour is chosen per server address. */
internal class RelayBench(
    private val dns: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("192.0.2.1")) },
    private val sockets: (InetAddress) -> List<TcpSocketState> = { emptyList() },
) : ConnectionLog, AutoCloseable {
    val engine = FakeEngine()
    val records = LinkedBlockingQueue<ConnectionRecord>()
    val others = LinkedBlockingQueue<Triple<Outcome, Long, Long>>()
    val failures = CopyOnWriteArrayList<Throwable>()
    private val relay = Relay(
        enginePort = engine.port,
        strategy = "pool-11",
        services = ServiceHosts(mapOf("googlevideo.com" to "youtube")),
        log = this,
        network = { "wifi" },
        tcpState = { address, _ -> sockets(address) },
        resolve = { dns(it) },
        onLinkFailure = { failures += it },
        onFailure = { failures += it },
    )
    val port = relay.open(0)

    override fun selected(record: ConnectionRecord) { records += record }
    override fun other(outcome: Outcome, up: Long, down: Long) { others += Triple(outcome, up, down) }
    override fun close() {
        relay.close()
        engine.close()
    }

    fun record(): ConnectionRecord = records.poll(10, TimeUnit.SECONDS) ?: error("no record")

    fun greet(): Socket = Socket().apply {
        connect(InetSocketAddress(LOCAL, this@RelayBench.port), 2_000)
        soTimeout = 10_000
        getOutputStream().write(byteArrayOf(5, 1, 0))
    }

    /** SOCKS5 client: returns the connected socket or the refusal code. */
    fun connect(host: String, port: Int = 443): Pair<Socket, Int> {
        val socket = greet()
        val input = DataInputStream(socket.getInputStream())
        check(input.readUnsignedShort() == 0x0500)
        socket.getOutputStream().write(byteArrayOf(5, 1, 0, 3, host.length.toByte()) + host.toByteArray() + byteArrayOf((port shr 8).toByte(), port.toByte()))
        val answer = ByteArray(10).also(input::readFully)
        return socket to answer[1].toInt()
    }

    companion object {
        /** A minimal but valid ClientHello record with a server name. */
        fun hello(name: String, padding: Int = 300): ByteArray {
            fun short(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
            val sni = short(name.length + 3) + byteArrayOf(0) + short(name.length) + name.toByteArray()
            val extensions = short(21) + short(padding) + ByteArray(padding) + short(0) + short(sni.size) + sni
            val body = byteArrayOf(3, 3) + ByteArray(32) + byteArrayOf(0) + short(2) + byteArrayOf(0x13, 1) +
                byteArrayOf(1, 0) + short(extensions.size) + extensions
            val handshake = byteArrayOf(1, 0) + short(body.size) + body
            return byteArrayOf(22, 3, 1) + short(handshake.size) + handshake
        }

        fun record(type: Int, size: Int): ByteArray =
            byteArrayOf(type.toByte(), 3, 3, (size shr 8).toByte(), size.toByte()) + ByteArray(size) { it.toByte() }
    }
}

internal class FakeEngine : AutoCloseable {
    /** What to do with a connection to this address. The default answers with a TLS record. */
    val refuse: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val cut: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val silent: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val answers = ConcurrentHashMap<String, ByteArray>()
    @Volatile var hung = false
    @Volatile var cutDelayMs = 0L

    /** First bytes of every connection exactly as the engine's first `recv` sees them. */
    val firstReads = LinkedBlockingQueue<Pair<String, ByteArray>>()
    val udpDestinations: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val listener = ServerSocket(0, 50, LOCAL)
    val port = listener.localPort

    init {
        thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use(::serve) } }
            }
        }
    }

    override fun close() = listener.close()

    private fun serve(socket: Socket) {
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        input.readFully(ByteArray(3))
        if (hung) return Thread.sleep(20_000)
        output.write(byteArrayOf(5, 0))
        input.readUnsignedByte()
        val command = input.readUnsignedByte()
        input.readUnsignedByte()
        check(input.readUnsignedByte() == 1) { "the relay must send an address, not a name" }
        val ip = InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress.orEmpty()
        input.readUnsignedShort()
        if (command == 3) return associate(socket)
        output.write(byteArrayOf(5, if (ip in refuse) 5 else 0, 0, 1, 0, 0, 0, 0, 0, 0))
        if (ip in refuse) return
        val buffer = ByteArray(65_536)
        val count = input.read(buffer)
        if (count < 0) return
        firstReads += ip to buffer.copyOf(count)
        if (ip in cut) return Thread.sleep(cutDelayMs)
        if (ip !in silent) output.write(answers[ip] ?: RelayBench.record(22, 100))
        while (input.read(buffer) >= 0) { /* the app closes */ }
    }

    /** Like ByeDPI: the first destination receives everything of one association. */
    private fun associate(control: Socket) = DatagramSocket(0, LOCAL).use { udp ->
        thread(isDaemon = true) {
            runCatching {
                var destination: ByteArray? = null
                while (true) {
                    val packet = DatagramPacket(ByteArray(65_535), 65_535).also(udp::receive)
                    val head = packet.data.copyOf(10)
                    val to = destination ?: head.also { destination = it }
                    udpDestinations += InetAddress.getByAddress(to.copyOfRange(4, 8)).hostAddress.orEmpty()
                    val answer = to + packet.data.copyOfRange(10, packet.length)
                    udp.send(DatagramPacket(answer, answer.size, packet.socketAddress))
                }
            }
        }
        val port = udp.localPort
        control.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, (port shr 8).toByte(), port.toByte()))
        control.getInputStream().read()
        Unit
    }
}
