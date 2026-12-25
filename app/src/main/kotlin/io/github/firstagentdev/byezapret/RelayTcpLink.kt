package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.SocketChannel

/**
 * One app connection and the engine connection behind it.
 *
 * The app's greeting is answered only after the engine has answered ours, so a hung engine is
 * visible to every health check on the public port. Until the server says a byte, the relay
 * also asks the kernel what happened to the request (CT-I07-1.4).
 */
internal class RelayTcpLink(private val relay: Relay, channel: SocketChannel) : RelayLink {
    private val app: RelayWire = relay.wire(channel, ::onApp).apply { want(SelectionKey.OP_READ) }
    /** The copy this connection goes through. It stays the same when the user switches. */
    private var via = relay.snapshot().strategy

    /**
     * The routing table of this connection, captured at its first routing decision (the SOCKS request,
     * or the ClientHello for an address-only request) and used for every port choice of this connection.
     * Until then there is no decision to freeze: a greeting-only connection that survives a switch is
     * routed by the new table, as before (B-lite). Service attribution at reporting time stays with the
     * then-current table, exactly as before. Relay thread only.
     */
    private var table: RouteTable? = null
    private fun routing(): RouteTable = table ?: relay.snapshot().also { table = it }
    private var engine: RelayWire = dial()
    private var engineSide = EngineSide.DIALING
    private var greeted = false
    private var appAnswered = false
    private var closed = false

    /** Bytes the app has sent that are not in the engine yet. */
    private var inbox = ByteArray(0)
    private var engineInbox = ByteArray(0)
    private var target: SocksAddress? = null
    private var addresses: List<InetAddress> = emptyList()
    private var addressIndex = 0

    private val openedAt = relay.now()
    private val time = System.currentTimeMillis()
    private val network = relay.network()
    private var requestedAt = openedAt
    private var attemptAt = openedAt
    private var hello: ByteArray? = null
    private var helloSince: Long? = null
    private var moreThanHello = false
    private var probe = 0
    private var lastSockets: List<TcpSocketState> = emptyList()
    private val attempts = ArrayList<Attempt>()
    private var firstByteAt: Long? = null
    private var up = 0L
    private var down = 0L
    private var stall: StallDetector? = null
    /** The other side has closed: the rest goes to the app, then the connection ends. */
    private var draining: ConnectionEnd? = null

    private enum class EngineSide { DIALING, GREETING, READY, REQUESTED, OPEN }

    init {
        relay.after(Relay.HANDSHAKE_MS) { if (target == null) finish(ConnectionEnd.APP) }
    }

    override fun stop() = giveUp(ConnectionEnd.STOPPED)

    /** A health check has sent only a greeting: it has no request to lose. */
    override fun leave(port: EnginePort, unansweredOnly: Boolean) {
        if (via.port != port.port || unansweredOnly && (target == null || firstByteAt != null)) return
        giveUp(ConnectionEnd.STOPPED)
    }

    // ---- app side ----

    private fun onApp(key: SelectionKey) = guard {
        if (key.isWritable && app.flush()) {
            draining?.let { return@guard finish(it) }
            stall?.appReads(true, relay.now())
            engine.want(SelectionKey.OP_READ)
        }
        if (key.isValid && key.isReadable) readApp()
    }

    private fun readApp() {
        repeat(READS_PER_TURN) {
            val bytes = relay.buffer.apply { clear() }
            val count = try {
                app.channel.read(bytes)
            } catch (_: IOException) {
                -1
            }
            if (count < 0) return appClosed()
            if (count == 0) return
            bytes.flip()
            if (engineSide == EngineSide.OPEN && hello != null) {
                moreThanHello = true
                up += count
                stall?.fromApp(bytes, relay.now())
                engine.write(bytes)
                if (engine.blocked) return app.want(SelectionKey.OP_READ, false)
            } else {
                inbox += ByteArray(count).also(bytes::get)
                if (inbox.size > ClientHello.MAX_BYTES) app.want(SelectionKey.OP_READ, false)
                advance()
                if (closed) return
            }
        }
    }

    /** Moves the handshake as far as the received bytes allow. */
    private fun advance() {
        if (!greeted) {
            if (engineSide != EngineSide.READY || !takeGreeting()) return
            app.write(byteArrayOf(5, 0))
            greeted = true
        }
        if (target == null && !takeRequest()) return
        if (engineSide == EngineSide.OPEN) sendHello()
    }

    private fun takeGreeting(): Boolean {
        if (inbox.isNotEmpty() && inbox[0].toInt() != 5) throw RelayProtocolException("not SOCKS5")
        if (inbox.size < 2 || inbox.size < 2 + (inbox[1].toInt() and 0xff)) return false
        val methods = inbox.copyOfRange(2, 2 + (inbox[1].toInt() and 0xff))
        if (0.toByte() !in methods) {
            app.write(byteArrayOf(5, -1))
            throw RelayProtocolException("no supported SOCKS5 method")
        }
        inbox = inbox.copyOfRange(2 + methods.size, inbox.size)
        return true
    }

    private fun takeRequest(): Boolean {
        if (inbox.size < 4) return false
        val request = ByteBuffer.wrap(inbox, 3, inbox.size - 3)
        val address = SocksAddress.read(request) ?: return false
        val command = inbox[1].toInt()
        inbox = inbox.copyOfRange(request.position(), inbox.size)
        when (command) {
            CONNECT -> {
                target = address
                requestedAt = relay.now()
                goThrough(routing().portFor(address.host.takeIf { address.isName }))
                if (address.ip != null) resolved(listOf(address.ip)) else relay.lookup(address.host, ::resolved)
            }
            UDP_ASSOCIATE -> {
                relay.replace(this, RelayUdpLink(relay, app))
                closed = true
                engine.close()
            }
            else -> {
                app.write(reply(COMMAND_NOT_SUPPORTED))
                throw RelayProtocolException("unsupported SOCKS5 command $command")
            }
        }
        return !closed
    }

    private fun resolved(found: List<InetAddress>) = guard {
        if (closed) return@guard
        addresses = Relay.pickAddresses(found, relay.dialAttempts)
        attemptAt = relay.now()
        if (addresses.isEmpty()) {
            attempted(Outcome.DNS)
            app.write(reply(HOST_UNREACHABLE))
            return@guard finish(ConnectionEnd.SERVER)
        }
        connect()
    }

    /** The rest of the answer has nobody to read it. */
    private fun appClosed() = giveUp(draining ?: ConnectionEnd.APP)

    /** Our side ends the connection. What the request has come to is known only now. */
    private fun giveUp(end: ConnectionEnd) {
        if (firstByteAt == null && target != null && attempts.lastOrNull()?.outcome != Outcome.DNS) {
            val waited = relay.now() - attemptAt
            val sent = hello
            attempted(
                when {
                    waited < relay.patienceMs -> Outcome.CANCELLED
                    lastSockets.isNotEmpty() && lastSockets.all { it.connecting } -> Outcome.NO_TCP
                    sent == null -> Outcome.CANCELLED
                    !ClientHello.isTls(sent) -> Outcome.UNKNOWN
                    else -> when (TcpState.fate(lastSockets, sent.size)) {
                        HelloFate.LOST -> Outcome.HELLO_LOST
                        HelloFate.DELIVERED -> Outcome.SILENT
                        HelloFate.NO_TCP -> Outcome.NO_TCP
                        null -> Outcome.NO_REPLY
                    }
                },
            )
        }
        finish(end)
    }

    // ---- engine side ----

    private fun dial(): RelayWire {
        val channel = SocketChannel.open()
        return try {
            relay.wire(channel, ::onEngine).also { wire ->
                wire.want(if (channel.connect(InetSocketAddress(Relay.LOOPBACK, via.port))) SelectionKey.OP_WRITE else SelectionKey.OP_CONNECT)
            }
        } catch (failure: IOException) {
            channel.close()
            throw failure
        }
    }

    /** Another copy instead of this one. Only while no server has received anything through it. */
    private fun goThrough(port: EnginePort) {
        if (port.port == via.port) return
        via = port
        redial()
    }

    private fun redial() {
        engine.close()
        engineInbox = ByteArray(0)
        engineSide = EngineSide.DIALING
        engine = dial()
        probe++
    }

    private fun onEngine(key: SelectionKey) = guard {
        if (engineSide == EngineSide.DIALING) {
            engine.channel.finishConnect()
            engine.want(SelectionKey.OP_CONNECT or SelectionKey.OP_WRITE, false)
            engine.want(SelectionKey.OP_READ)
            engine.write(byteArrayOf(5, 1, 0))
            engineSide = EngineSide.GREETING
            return@guard
        }
        if (key.isWritable && engine.flush()) app.want(SelectionKey.OP_READ)
        if (key.isValid && key.isReadable) readEngine()
    }

    private fun readEngine() {
        repeat(READS_PER_TURN) {
            val bytes = relay.buffer.apply { clear() }
            val count = try {
                engine.channel.read(bytes)
            } catch (_: IOException) {
                return engineClosed(reset = true)
            }
            if (count < 0) return engineClosed(reset = false)
            if (count == 0) return
            bytes.flip()
            if (engineSide != EngineSide.OPEN) {
                engineInbox += ByteArray(count).also(bytes::get)
                engineAnswered()
                if (closed || engineInbox.isEmpty() || engineSide != EngineSide.OPEN) return
                fromServer(ByteBuffer.wrap(engineInbox))
                engineInbox = ByteArray(0)
            } else {
                fromServer(bytes)
            }
            if (closed || app.blocked) return
        }
    }

    /** The engine's own SOCKS5 answers: first to the greeting, then to the request. */
    private fun engineAnswered() {
        if (engineSide == EngineSide.GREETING) {
            if (engineInbox.size < 2) return
            if (engineInbox[0].toInt() != 5 || engineInbox[1].toInt() != 0) throw RelayProtocolException("the engine refused the greeting")
            engineInbox = engineInbox.copyOfRange(2, engineInbox.size)
            engineSide = EngineSide.READY
            if (addresses.isNotEmpty()) connect() else advance()
            return
        }
        if (engineInbox.size < 4) return
        val answer = ByteBuffer.wrap(engineInbox, 3, engineInbox.size - 3)
        SocksAddress.read(answer) ?: return
        val code = engineInbox[1].toInt()
        engineInbox = engineInbox.copyOfRange(answer.position(), engineInbox.size)
        // CT-I07-6.1 (INV10.11, B3/P4): the engine answered itself with a refusal — its own event,
        // recorded with the code, told apart from a TCP connect that never happened.
        if (code != 0) return attemptFailed(Outcome.ENGINE_REFUSED, code) { app.write(reply(code)) }
        engineSide = EngineSide.OPEN
        if (!appAnswered) app.write(reply(0))
        appAnswered = true
        sendHello()
    }

    private fun connect() {
        if (engineSide != EngineSide.READY) return // the engine has not answered the greeting yet
        attemptAt = relay.now()
        engineSide = EngineSide.REQUESTED
        engine.write(byteArrayOf(5, 1, 0) + SocksAddress.bytes(addresses[addressIndex], target!!.port))
        watchSockets()
    }

    /** The first message goes to the engine in one piece: strategies count positions inside it. */
    private fun sendHello() {
        if (inbox.isEmpty()) return
        if (hello == null && !ClientHello.isWhole(inbox)) {
            if (helloSince == null) {
                helloSince = relay.now()
                relay.after(HELLO_WAIT_MS) { guard { if (!closed && hello == null && engineSide == EngineSide.OPEN) forwardHello() } }
            } else if (relay.now() - helloSince!! >= HELLO_WAIT_MS) {
                forwardHello()
            }
            return
        }
        forwardHello()
    }

    private fun forwardHello() {
        if (inbox.isEmpty()) return
        if (hello == null && !target!!.isName) {
            // An address says nothing about the service, the ClientHello does (CT-I07-2.4).
            goThrough(routing().portFor(ClientHello.serverName(inbox)))
            if (engineSide != EngineSide.OPEN) return // comes back here when the other copy has connected
        }
        hello = inbox
        inbox = ByteArray(0)
        up += hello!!.size
        attemptAt = relay.now()
        engine.write(hello!!)
        app.want(SelectionKey.OP_READ, !engine.blocked)
        if (firstByteAt == null) watchSockets()
    }

    private fun fromServer(bytes: ByteBuffer) {
        val now = relay.now()
        if (firstByteAt == null) {
            firstByteAt = now
            stall = StallDetector(now)
            val first = bytes.get(bytes.position()).toInt()
            attempted(
                when {
                    hello?.let(ClientHello::isTls) != true -> Outcome.UNKNOWN
                    first == TLS_HANDSHAKE -> Outcome.OK
                    first == TLS_ALERT -> Outcome.ALERT
                    else -> Outcome.NOT_TLS
                },
            )
        }
        down += bytes.remaining()
        stall?.fromServer(bytes, now)
        app.write(bytes)
        if (app.blocked) {
            stall?.appReads(false, now)
            engine.want(SelectionKey.OP_READ, false)
        }
    }

    private fun engineClosed(reset: Boolean) {
        if (engineSide == EngineSide.DIALING || engineSide == EngineSide.GREETING) return finish(ConnectionEnd.CUT)
        if (firstByteAt != null) {
            val end = if (reset || stall?.recordUnfinished == true) ConnectionEnd.CUT else ConnectionEnd.SERVER
            if (!app.blocked) return finish(end, reset)
            engine.close()
            draining = end
            return
        }
        val connected = lastSockets.any { !it.connecting }
        when {
            lastSockets.isNotEmpty() && !connected -> attemptFailed(Outcome.NO_TCP) { app.write(reply(HOST_UNREACHABLE)) }
            connected && hello?.let(ClientHello::isTls) == true -> attemptFailed(Outcome.RESET) {}
            else -> attemptFailed(Outcome.UNKNOWN) {}
        }
    }

    // ---- attempts ----

    /** While there is no answer: 10, 20, 40 … 5120 ms after the request. Later the engine closes the socket. */
    private fun watchSockets() {
        val watched = ++probe
        lastSockets = emptyList()
        fun ask(at: Long) {
            relay.after(attemptAt + at - relay.now()) {
                if (closed || probe != watched || firstByteAt != null) return@after
                guard {
                    lastSockets = relay.sockets(addresses[addressIndex], target!!.port).filter { it.received == 0L }
                    val refused = lastSockets.isNotEmpty() && lastSockets.all { it.connecting }
                    if (at >= NEXT_ADDRESS_MS && refused && canTryNextAddress()) attemptFailed(Outcome.NO_TCP) {}
                    else if (at < LAST_PROBE_MS) ask(at * 2)
                }
            }
        }
        ask(FIRST_PROBE_MS)
    }

    /** Only when nothing could have reached a server: TCP was never established, and only a whole TLS hello is repeated. */
    private fun canTryNextAddress(): Boolean =
        addressIndex + 1 < addresses.size && !moreThanHello && hello?.let(ClientHello::isTls) != false

    private fun attemptFailed(outcome: Outcome, engineCode: Int? = null, tellApp: () -> Unit) {
        val next = (outcome == Outcome.NO_TCP || outcome == Outcome.ENGINE_REFUSED) && canTryNextAddress()
        attempted(outcome, engineCode)
        if (!next) {
            if (!appAnswered) tellApp()
            return finish(ConnectionEnd.SERVER)
        }
        hello?.let {
            inbox = it + inbox
            up -= it.size
            hello = null
        }
        addressIndex++
        redial()
    }

    private fun attempted(outcome: Outcome, engineCode: Int? = null) {
        val ms = relay.now() - attemptAt
        attempts += Attempt(
            strategy = via.strategyId,
            ip = addresses.getOrNull(addressIndex)?.hostAddress.orEmpty().substringBefore('%'),
            outcome = outcome,
            ms = ms,
            tcp = if (outcome == Outcome.OK || outcome == Outcome.CANCELLED) emptyList() else lastSockets,
            engineCode = engineCode,
        )
        val host = host()
        val service = relay.snapshot().services.serviceOf(host)
        relay.log.decided(service, if (service == null) "" else host, via.strategyId, network, outcome, ms)
    }

    private fun host(): String = target!!.let { if (it.isName) it.host else hello?.let(ClientHello::serverName) ?: it.host }

    private fun finish(end: ConnectionEnd, reset: Boolean = false) {
        if (closed) return
        closed = true
        stall?.finish(relay.now())
        app.close(reset)
        engine.close()
        relay.forget(this)
        if (target == null) return // a health check: a greeting and nothing else
        if (attempts.isEmpty()) attempted(Outcome.UNKNOWN)
        val host = host()
        val service = relay.snapshot().services.serviceOf(host)
            ?: return relay.log.other(attempts.last().outcome, up, down)
        relay.log.selected(
            ConnectionRecord(
                time = time,
                network = network,
                service = service,
                host = host,
                proto = "tcp",
                helloBytes = hello?.size ?: 0,
                attempts = attempts,
                firstByteMs = firstByteAt?.let { it - requestedAt },
                up = up,
                down = down,
                stall = stall?.stall,
                pauseMs = stall?.pauseMs ?: 0,
                end = end,
            ),
        )
    }

    private inline fun guard(action: () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            relay.linkFailed(failure)
            finish(ConnectionEnd.CUT)
        }
    }

    private companion object {
        const val CONNECT = 1
        const val UDP_ASSOCIATE = 3
        const val HOST_UNREACHABLE = 4
        const val COMMAND_NOT_SUPPORTED = 7
        const val TLS_ALERT = 21
        const val TLS_HANDSHAKE = 22
        const val READS_PER_TURN = 4
        const val HELLO_WAIT_MS = 300L
        const val FIRST_PROBE_MS = 10L
        const val NEXT_ADDRESS_MS = 2_560L
        const val LAST_PROBE_MS = 5_120L

        fun reply(code: Int) = byteArrayOf(5, code.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)
    }
}
