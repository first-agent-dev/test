package io.github.firstagentdev.byezapret

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * CT-I07-3.7 (INV11): one attempt of one strategy at one site. The relay and the engine copies are the
 * same code live traffic goes through, only on ports of their own and in the `:lab` process. Every way
 * leads through the strategy: the lab never sends an open request (Q70). One attempt at a time.
 */
internal class LabEngine(
    copies: List<EngineCopy>,
    tcpState: (InetAddress, Int) -> List<TcpSocketState>,
    network: () -> String,
    /** Every attempt, for the journal of the lab. */
    private val log: (ConnectionRecord) -> Unit,
    /** CT-I07-17.1 (CZ-11): the relay records queue — a seam so a test can land a late record before an attempt. */
    private val records: LinkedBlockingQueue<ConnectionRecord> = LinkedBlockingQueue(),
    /** How long one attempt waits for the server's first byte. */
    private val answerMs: Int = ANSWER_MS,
    /** Relay patience of this lab: derived from the answer timeout (answer minus the margin) unless set. */
    private val patienceMs: Long = (answerMs - LabSettings.PATIENCE_MARGIN_MS).toLong(),
    /** CT-I07-13.1 (INV9.12, B14): the same dial choice as the production relay. */
    private val dialAttempts: Int = Relay.DEFAULT_DIAL_ATTEMPTS,
    /** Shared with other lab lanes: copy starts are serialized process-wide (one libc getopt). */
    private val startGate: Any = Any(),
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val tls: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) : AutoCloseable {
    private val relay = Relay(
        log = object : ConnectionLog {
            override fun selected(record: ConnectionRecord) {
                records += record
            }
            override fun other(outcome: Outcome, up: Long, down: Long) = Unit
            override fun quicClosed() = Unit
        },
        network = network,
        tcpState = tcpState,
        resolve = resolve,
        patienceMs = patienceMs,
        dialAttempts = dialAttempts,
    )
    private val ports = EnginePorts(copies, relay::closeLinks, onExit = {}, startGate = startGate)
    private val relayPort = relay.open(0)
    private var started = false

    /** Null: this copy of the engine did not start, or the relay said nothing. It is no verdict on the strategy. */
    fun attempt(strategyId: String, line: List<String>, service: String, host: String): Attempt? =
        through(strategyId, line, service, host) { socket ->
            socket.getOutputStream().write(LabHello.of(host))
            socket.getInputStream().read()
        }

    /**
     * CT-I07-21.2 (INV11.27, A1-2): the direct baseline — the same own ClientHello as a treated
     * attempt, but over a direct socket, bypassing the engine entirely. One variable differs
     * (the path), so the answer is comparable to a treated one. A timeout is retried exactly
     * once: on LTE one timeout is transient, not an answer. Connect and read both use the lab
     * answer timeout, so the worst case per service stays bounded.
     */
    fun directAnswer(host: String, port: Int = HTTPS): Boolean {
        repeat(2) { attemptIndex ->
            try {
                Socket().use { socket ->
                    val address = resolve(host).firstOrNull() ?: return false
                    socket.connect(InetSocketAddress(address, port), answerMs)
                    socket.soTimeout = answerMs
                    socket.getOutputStream().write(LabHello.of(host))
                    return socket.getInputStream().read() >= 0
                }
            } catch (_: SocketTimeoutException) {
                if (attemptIndex == 1) return false
            } catch (_: IOException) {
                return false
            }
        }
        return false
    }

    /** A small page over HTTPS, null if it did not come. What has come counts, also when the server keeps the connection open. */
    fun fetch(strategyId: String, line: List<String>, service: String, host: String, path: String): String? {
        var page: String? = null
        through(strategyId, line, service, host) { socket ->
            val secure = tls.createSocket(socket, host, HTTPS, true) as SSLSocket
            secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            secure.outputStream.write("GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            val bytes = ByteArray(PAGE_BYTES)
            var size = 0
            while (size < bytes.size) {
                val count = secure.inputStream.read(bytes, size, bytes.size - size)
                if (count < 0) break
                size += count
                page = String(bytes, 0, size).takeIf { it.startsWith("HTTP/1.1 200") }?.substringAfter("\r\n\r\n", "")
            }
        }
        return page
    }

    private fun through(strategyId: String, line: List<String>, service: String, host: String, talk: (Socket) -> Unit): Attempt? {
        val engine = ports.open(strategyId, line) ?: return null
        val route = EngineRoute(engine, engine, ServiceHosts(mapOf(host to service)))
        if (started) relay.switchTo(route) else relay.start(route)
        started = true
        // CT-I07-17.1 (INV11.25, CZ-11): records of earlier attempts may still be landing here.
        // They belong in the journal (they happened), never in this attempt's answer.
        while (true) {
            val landed = records.poll() ?: break
            log(landed.copy(origin = ConnectionRecord.LAB))
        }
        val startedAt = System.currentTimeMillis()
        try {
            Socket().use { socket ->
                connect(socket, host)
                talk(socket)
            }
        } catch (_: IOException) {
            // The relay knows better what has happened, and says so in the record.
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RECORD_MS)
        while (true) {
            val record = records.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: return null
            // Every record is journalled exactly once, whoever it belongs to.
            log(record.copy(origin = ConnectionRecord.LAB))
            if (record.time < startedAt) continue
            if (record.host != host || record.attempts.last().strategy != strategyId) continue
            return record.attempts.last()
        }
    }

    private fun connect(socket: Socket, host: String) {
        val name = host.toByteArray(Charsets.US_ASCII)
        socket.connect(InetSocketAddress(Relay.LOOPBACK, relayPort), CONNECT_MS)
        socket.soTimeout = CONNECT_MS
        val input = DataInputStream(socket.getInputStream())
        socket.getOutputStream().write(byteArrayOf(5, 1, 0))
        input.readFully(ByteArray(2))
        socket.getOutputStream().write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((HTTPS shr 8).toByte(), HTTPS.toByte()))
        val answer = ByteArray(10).also(input::readFully)
        if (answer[1].toInt() != 0) throw IOException("no connection")
        socket.soTimeout = answerMs
    }

    override fun close() {
        relay.close()
        ports.close()
    }

    companion object {
        private const val HTTPS = 443
        /** The relay tries a second address after 2.6 s. */
        private const val CONNECT_MS = 8_000

        /**
         * 869 live answers took at most 1.05 s, half of them under 0.08 s; by 2026-12-25 some 1384 answers
         * still topped out at 1.046 s. The lab timeout must stay above the lab relay patience
         * ([LabSettings.PATIENCE_MARGIN_MS] below it): silence at the timeout is then the strategy's
         * failure, not a cancelled connection. Production patience stays 2 s in its own relay.
         */
        const val ANSWER_MS = 1_900
        private const val RECORD_MS = 2_000L
        private const val PAGE_BYTES = 16 * 1024
    }
}
