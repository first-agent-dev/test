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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Where new connections go. Replaced as a whole, and only on the relay thread.
 * A connection captures the table it was accepted under and keeps deciding by it (B-lite, 2026-12-25):
 * a later switch never changes the routing or the service attribution of a connection already open.
 */
internal class EngineRoute(
    val strategy: EnginePort,
    val neutral: EnginePort,
    val services: ServiceHosts,
    /** Monotonic number of this table inside one relay; 0 until the relay stamps it. */
    val version: Long = 0,
) {
    /** [host] is null when only the address is known. Nothing selected: the strategy works for every site. */
    fun portFor(host: String?): EnginePort =
        if (services.isEmpty || host?.let(services::serviceOf) != null) strategy else neutral

    internal fun stamped(version: Long): EngineRoute =
        if (this.version == version) this else EngineRoute(strategy, neutral, services, version)
}

/** The routing table a connection lives by. The name the B-full table will grow from. */
internal typealias RouteTable = EngineRoute

/**
 * CT-I07-1.1 (INV9): the only way from HEV and from proxy apps to the engine. SOCKS5 on the
 * public local port, one engine connection per app connection. One thread moves all bytes;
 * names are resolved aside, so a slow DNS answer holds up only its own site.
 * It never retries another strategy.
 */
internal class Relay(
    val log: ConnectionLog,
    val network: () -> String,
    private val tcpState: (InetAddress, Int) -> List<TcpSocketState>,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val onLinkFailure: (Exception) -> Unit = {},
    private val onFailure: (Throwable) -> Unit = {},
    /**
     * Silence longer than this is the strategy's failure; shorter is our own giving up (cancelled).
     * Production keeps 2 s. The lab passes its derived value (answer timeout minus the margin), never above it.
     */
    val patienceMs: Long = DEFAULT_PATIENCE_MS,
    /**
     * CT-I07-13.1 (INV9.12, B14): how many addresses one connection may dial through, 1..3.
     * Two is the old ceiling; the lab passes the same owner setting as the production relay.
     */
    val dialAttempts: Int = DEFAULT_DIAL_ATTEMPTS,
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

    /** The current table. Connections capture it at accept (see [snapshot]); only the relay thread swaps it after start. */
    lateinit var route: EngineRoute
        private set
    private var versions = 0L

    /** The current table, captured by a connection at its first routing decision. Relay thread only. */
    internal fun snapshot(): RouteTable = route

    /** Takes the port or throws. Returns the port that was bound. Connections wait there until [start]. */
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
        return (listener.localAddress as InetSocketAddress).port
    }

    /** The engines behind [first] are ready. */
    fun start(first: EngineRoute) {
        route = first.stamped(++versions)
        thread.start()
    }

    /**
     * CT-I07-2.2: new connections go by [next]. A connection the server has answered stays where it is.
     * One without an answer is closed: the app would wait on it for up to 30 s and blame the new strategy.
     */
    fun switchTo(next: EngineRoute) = betweenTurns {
        val old = route.strategy
        route = next.stamped(++versions)
        if (old.port != next.strategy.port) links.toList().forEach { it.leave(old, unansweredOnly = true) }
    }

    /** The engine at [port] is about to go or has gone: its connections must end before their sockets break. */
    fun closeLinks(port: EnginePort) = betweenTurns {
        links.toList().forEach { it.leave(port, unansweredOnly = false) }
    }

    /** Closes the port and all connections, reports them, and waits for that. */
    override fun close() {
        closing = true
        selector.wakeup()
        if (!thread.isAlive) release() else if (Thread.currentThread() !== thread) thread.join(CLOSE_WAIT_MS)
    }

    /** Runs [action] on the relay thread and waits for it: the caller goes on to the engines themselves. */
    private fun betweenTurns(action: () -> Unit) {
        val done = CountDownLatch(1)
        tasks += {
            action()
            done.countDown()
        }
        if (closing) return
        selector.wakeup()
        done.await(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)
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
        const val DEFAULT_PATIENCE_MS = 2_000L
        private const val DNS_THREADS = 32
        private const val BACKLOG = 256
        private const val BUFFER_BYTES = 65_536
        private const val CLOSE_WAIT_MS = 1_000L

        const val DEFAULT_DIAL_ATTEMPTS = 2

        /**
         * Up to [limit] addresses for one connection: the first, then the first of the other family
         * (a broken IPv6 breaks all IPv6 addresses), then the rest in DNS order. CT-I07-13.1
         * (INV9.12, B14): the old fixed ceiling of two is now the owner's 1..3 choice, default two.
         */
        fun pickAddresses(all: List<InetAddress>, limit: Int = DEFAULT_DIAL_ATTEMPTS): List<InetAddress> {
            val first = all.firstOrNull() ?: return emptyList()
            if (limit <= 0) return emptyList()
            val picked = mutableListOf(first)
            all.firstOrNull { (it is Inet4Address) != (first is Inet4Address) }?.let { picked += it }
            for (address in all.drop(1)) {
                if (picked.size >= limit) break
                if (address !in picked) picked += address
            }
            return picked.take(limit)
        }
    }
}

internal interface RelayLink {
    /** The relay is closing: report the connection and close its sockets. */
    fun stop()

    /** Ends what goes through the engine at [port]. [unansweredOnly]: only if the server has not sent a byte. */
    fun leave(port: EnginePort, unansweredOnly: Boolean)
}
