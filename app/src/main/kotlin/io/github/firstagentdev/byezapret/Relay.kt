package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * CT-I07-1.1 (INV9): the only way from HEV and from proxy apps to the engine. SOCKS5 on the
 * public local port, one engine connection per app connection. One thread moves all bytes;
 * names are resolved aside, so a slow DNS answer holds up only its own site.
 * It never retries another strategy.
 */
internal class Relay(
    private val enginePort: Int,
    val strategy: String,
    val services: ServiceHosts,
    val log: ConnectionLog,
    val network: () -> String,
    private val tcpState: (InetAddress, Int) -> List<TcpSocketState>,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val onLinkFailure: (Exception) -> Unit = {},
    private val onFailure: (Throwable) -> Unit = {},
) : AutoCloseable {
    private val selector = Selector.open()
    private val listener = ServerSocketChannel.open()
    private val tasks = ConcurrentLinkedQueue<() -> Unit>()
    private val timers = PriorityQueue<Timer>(compareBy { it.at })
    private val links = LinkedHashSet<RelayLink>()
    private val lookups = HashMap<String, MutableList<(List<InetAddress>) -> Unit>>()
    private val dns = ThreadPoolExecutor(DNS_THREADS, DNS_THREADS, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
        Thread(task, "relay-dns").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private val thread = Thread(::run, "relay").apply { isDaemon = true }
    @Volatile private var closing = false

    /** Shared by all connections: only the relay thread touches it. */
    val buffer: ByteBuffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
    val engine: InetSocketAddress get() = InetSocketAddress(LOOPBACK, enginePort)

    /** Takes the port or throws. Returns the port that was bound. */
    fun open(port: Int): Int {
        try {
            listener.setOption(StandardSocketOptions.SO_REUSEADDR, true)
            listener.bind(InetSocketAddress(LOOPBACK, port), BACKLOG)
            listener.configureBlocking(false)
            val accept: (SelectionKey) -> Unit = { accept() }
            listener.register(selector, SelectionKey.OP_ACCEPT, accept)
        } catch (failure: IOException) {
            release()
            throw failure
        }
        thread.start()
        return (listener.localAddress as InetSocketAddress).port
    }

    /** Closes the port and all connections, reports them, and waits for that. */
    override fun close() {
        closing = true
        selector.wakeup()
        if (thread.isAlive && Thread.currentThread() !== thread) thread.join(CLOSE_WAIT_MS)
    }

    fun now(): Long = System.nanoTime() / 1_000_000

    fun wire(channel: SocketChannel, onReady: (SelectionKey) -> Unit): RelayWire {
        channel.configureBlocking(false)
        channel.setOption(StandardSocketOptions.TCP_NODELAY, true)
        return RelayWire(channel, selector, onReady)
    }

    fun select(channel: DatagramChannel, onReady: (SelectionKey) -> Unit) {
        channel.configureBlocking(false)
        channel.register(selector, SelectionKey.OP_READ, onReady)
    }

    /** Runs [action] on the relay thread after [delayMs]. The link checks itself whether it still matters. */
    fun after(delayMs: Long, action: () -> Unit) {
        timers += Timer(now() + delayMs, action)
    }

    /** Resolves off the relay thread, answers on it. Requests for the same name share one lookup. */
    fun lookup(host: String, answer: (List<InetAddress>) -> Unit) {
        lookups[host]?.let { it += answer; return }
        lookups[host] = mutableListOf(answer)
        dns.execute {
            val addresses = runCatching { resolve(host) }.getOrDefault(emptyList())
            tasks += { lookups.remove(host).orEmpty().forEach { it(addresses) } }
            selector.wakeup()
        }
    }

    fun sockets(address: InetAddress, port: Int): List<TcpSocketState> = tcpState(address, port)

    fun replace(old: RelayLink, new: RelayLink) {
        links -= old
        links += new
    }

    /** Network errors are an ordinary end of a connection. Anything else is our bug: report it, lose one connection. */
    fun linkFailed(failure: Exception) {
        if (failure !is IOException) onLinkFailure(failure)
    }

    fun forget(link: RelayLink) {
        links -= link
    }

    private fun run() {
        try {
            while (!closing) {
                val wait = timers.peek()?.let { (it.at - now()).coerceAtLeast(1) } ?: 0
                if (tasks.isEmpty()) selector.select(wait) else selector.selectNow()
                while (true) (tasks.poll() ?: break)()
                val ready = selector.selectedKeys().iterator()
                while (ready.hasNext()) {
                    val key = ready.next()
                    ready.remove()
                    @Suppress("UNCHECKED_CAST")
                    if (key.isValid) (key.attachment() as (SelectionKey) -> Unit)(key)
                }
                while ((timers.peek()?.at ?: Long.MAX_VALUE) <= now()) timers.poll()?.action?.invoke()
            }
        } catch (failure: Throwable) {
            if (!closing) onFailure(failure)
        } finally {
            links.toList().forEach { it.stop() }
            release()
        }
    }

    private fun accept() {
        val channel = try {
            listener.accept() ?: return
        } catch (_: IOException) {
            return // the app gave up before it was accepted, or no descriptors are left
        }
        try {
            links += RelayTcpLink(this, channel)
        } catch (_: IOException) {
            runCatching { channel.close() }
        }
    }

    private fun release() {
        dns.shutdownNow()
        runCatching { listener.close() }
        runCatching { selector.close() }
    }

    private class Timer(val at: Long, val action: () -> Unit)

    companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        const val HANDSHAKE_MS = 10_000L
        private const val DNS_THREADS = 32
        private const val BACKLOG = 256
        private const val BUFFER_BYTES = 65_536
        private const val CLOSE_WAIT_MS = 1_000L

        /** The first address, then the first one of the other family: a broken IPv6 breaks all IPv6 addresses. */
        fun pickAddresses(all: List<InetAddress>): List<InetAddress> {
            val first = all.firstOrNull() ?: return emptyList()
            val second = all.firstOrNull { (it is Inet4Address) != (first is Inet4Address) } ?: all.getOrNull(1)
            return listOfNotNull(first, second)
        }
    }
}

internal interface RelayLink {
    /** The relay is closing: report the connection and close its sockets. */
    fun stop()
}
