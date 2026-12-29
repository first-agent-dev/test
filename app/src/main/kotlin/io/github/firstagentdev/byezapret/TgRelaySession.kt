package io.github.firstagentdev.byezapret

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct TCP fallback transport to official Telegram DC endpoints (CT-I04-2.2).
 */
class TgDirectTcpTransport(
    private val connectTimeoutMs: Int = 8_000,
) : TgUpstreamConnector {

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val host = resolveTcpHost(dcIdx)
        val socket = Socket()
        val (input, output) = try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, 443), connectTimeoutMs)
            socket.getInputStream() to socket.getOutputStream()
        } catch (failure: IOException) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            // CT-I04-6.1: carry the stage so the chain does not have to guess it from the message.
            // Only the DC index is named - never the resolved IP or any domain (INV3).
            throw TgDialFailure(
                message = "Direct TCP connect failed for dc$absDc: ${failure.message ?: failure.javaClass.simpleName}",
                // The budget belongs to socket.connect, so a timeout here is a TCP-phase failure - and
                // this is the one place where that is provable (CZ-24, item 1).
                attemptStage = classifyFailureStage(failure, timeoutStage = TgAttemptStage.TCP),
                attemptRoute = TgRouteClass.DC_TCP,
                cause = failure,
            )
        }

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.DIRECT_TCP
            override val label: String = "tcp:dc$absDc"
            override val route: TgRouteClass = TgRouteClass.DC_TCP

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
        // Upstream DC_DEFAULT_IPS parity (Flowseal/tg-ws-proxy proxy/utils.py:45-52, CT-I04-4.4e).
        private val DC_IPV4_HOSTS: Map<Int, String> = mapOf(
            1 to "149.154.175.50",
            2 to "149.154.167.51",
            3 to "149.154.175.100",
            4 to "149.154.167.91",
            5 to "149.154.171.5",
            203 to "91.105.192.100",
        )

        /**
         * Resolves TCP host honouring TelegramWsDns.DEFAULT_DC_IP_OVERRIDES (CT-I04-4.4d / E293)
         * before falling back to upstream DC_DEFAULT_IPS.
         */
        @Throws(IOException::class)
        fun resolveTcpHost(dcIdx: Int): String {
            val rawAbs = kotlin.math.abs(dcIdx)
            val normalizedDc = TgWsTransport.validateTelegramDc(dcIdx)
            TelegramWsDns.DEFAULT_DC_IP_OVERRIDES[rawAbs]?.let { return it }
            DC_IPV4_HOSTS[rawAbs]?.let { return it }
            TelegramWsDns.DEFAULT_DC_IP_OVERRIDES[normalizedDc]?.let { return it }
            return DC_IPV4_HOSTS[normalizedDc]
                ?: throw IOException("No TCP host for Telegram DC $dcIdx")
        }
    }
}

enum class TgSessionCloseCause {
    CLIENT_EOF,
    CLIENT_GONE,
    UPSTREAM_EOF,
    UPSTREAM_ERROR,
    LOCAL_CAPACITY,
    LOCAL_ERROR,
    HANDSHAKE_REJECTED,
    CANCELLED;

    /**
     * EOF-class causes are clean endings and carry no error; every other cause must report one
     * (CT-I04-4.1a). Used to let a late error outrank an EOF already recorded by the other pump.
     */
    fun isEofClass(): Boolean = this == CLIENT_EOF || this == UPSTREAM_EOF
}

/**
 * R-3 / CZ-23 witness: why a session died before any upstream dial. The journal writes this class
 * only - the raw text (which may name a domain or a secret) stays in logcat (INV3).
 */
enum class TgRejectReason {
    /** The client opened the socket and closed it before the 64-byte obf2 init arrived. */
    CLOSED_BEFORE_INIT,

    /** The init arrived but is not a valid obf2 frame for our secret (a stale link, another client, a scanner). */
    BAD_INIT,

    /**
     * The socket stayed silent for the whole init window: no frame, no close. A silent socket is a
     * different animal from a client that hung up - it holds a session thread and, before CZ-24, was
     * counted as a failed session instead of a reject.
     */
    INIT_TIMEOUT,

    /**
     * CZ-31: the client spoke TLS (a legacy `ee`/FakeTLS link from a release that handed those out, or
     * any TLS client). No obf2 secret could ever match it - the store must drop that proxy entry.
     */
    TLS_HELLO,

    /** CZ-31: a cleartext HTTP client hit the port - not Telegram at all. */
    HTTP_CLIENT,

    /** Rejected for a reason this build does not classify yet. */
    OTHER,
}

/**
 * Distinguishes benign abrupt client disconnects on the local loopback socket (Telegram closing
 * its socket mid-transfer: Broken pipe / Connection reset / SocketException) from genuine local
 * relay faults (CT-I04-5.2 / R6 / Q48).
 */
internal fun Throwable.isClientDisconnect(): Boolean {
    if (this is java.net.SocketException) return true
    val msg = message?.lowercase() ?: return false
    return msg.contains("broken pipe") ||
        msg.contains("connection reset") ||
        msg.contains("socket closed") ||
        msg.contains("connection aborted")
}

data class TgSessionSummary(
    val dcIdx: Int?,
    val transportKind: TgTransportKind?,
    val bytesClientToUpstream: Long,
    val bytesUpstreamToClient: Long,
    val error: String? = null,
    val closedBy: TgSessionCloseCause = if (error == null) TgSessionCloseCause.CLIENT_EOF else TgSessionCloseCause.UPSTREAM_ERROR,
    val setupMs: Long = 0L,
    /**
     * Every upstream dial made for this session, in order, with stage/elapsed/route (CT-I04-6.1).
     * Empty when the session never reached the transport chain (handshake rejected).
     */
    val attempts: List<TgTransportAttempt> = emptyList(),
    /**
     * R-3: set when the session never reached the transport chain. Without it the screen can only
     * subtract "failed" from "sessions" and mis-name a storm of rejects as healthy traffic.
     */
    val rejectReason: TgRejectReason? = null,
    /**
     * CZ-28: how long the session lived. Without it a journal cannot separate "the client gave up after
     * 40 ms" from "we held it for a minute" - the exact question the 2026-12-26 media wall asked.
     */
    val durationMs: Long = 0L,
) {
    companion object {
        /**
         * rc13: the shape of a session that died inside our own code rather than on the network.
         *
         * Such an exception used to escape the session task, where the default uncaught handler (rc11,
         * L6) ends the process - one bad socket, one dead relay. A fault is now a `session` line with
         * `closed:"LOCAL_ERROR"` and an `internal:` error, which is what the journal already knows how
         * to read; this factory exists so the shape is pinned by a JVM witness instead of living only
         * in the service, which the local gate cannot compile.
         */
        fun internal(kind: String, censoredText: String): TgSessionSummary = TgSessionSummary(
            dcIdx = null,
            transportKind = null,
            bytesClientToUpstream = 0,
            bytesUpstreamToClient = 0,
            error = if (censoredText.isBlank()) "internal: $kind" else "internal: $kind: $censoredText",
            closedBy = TgSessionCloseCause.LOCAL_ERROR,
            rejectReason = null,
        )
    }
}

/**
 * Records how a relay session ended (CT-I04-4.1a).
 *
 * The upstream->client and client->upstream pumps race, so cause and error are stored
 * independently: a genuine failure must not be discarded just because the other pump already
 * noted a clean EOF. Coupling them into a single compare-and-set reproduced exactly the
 * P1.1/P1.6 symptom this slice removes - a session logged as `close=CLIENT_EOF, error=null`
 * after a real upstream error. Rules: the first cause wins unless a later cause carries an
 * error and the recorded one is EOF-class; the first error text wins.
 */
internal class TgSessionTermination {
    private val cause = java.util.concurrent.atomic.AtomicReference<TgSessionCloseCause?>(null)
    private val error = java.util.concurrent.atomic.AtomicReference<String?>(null)

    fun record(newCause: TgSessionCloseCause, newError: String? = null) {
        cause.compareAndSet(null, newCause)
        if (newError != null) {
            error.compareAndSet(null, newError)
            cause.getAndUpdate { current ->
                if (current != null && current.isEofClass() && !newCause.isEofClass()) newCause else current
            }
        }
    }

    fun cause(): TgSessionCloseCause = cause.get() ?: TgSessionCloseCause.CLIENT_EOF

    fun error(): String? = error.get()
}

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
    private val stats: TgStats? = null,
    /** CT-I07-15.1 (INV15.1): finished sessions also land in the TG journal file. */
    private val journal: TgJournal? = null,
    private val drainTimeoutMs: Long = 2_000L,
    /** CZ-24: only the init read uses it; the test suite dials it down instead of waiting 10 s. */
    private val initTimeoutMs: Int = HANDSHAKE_TIMEOUT_MS,
    private val onOutcome: ((TgSessionSummary) -> Unit)? = null,
    /** CT-I07-23.10 (INV19): the storm cost policy, consulted at every verdict in [handle]. */
    private val stormPolicy: TgStormPolicy? = null,
    /**
     * CT-I07-23.10 (INV19): hands a verdict socket whose close the policy delayed to the
     * service's storm scheduler. True = the scheduler owns the close (the session `finally`
     * then leaves the socket alone); false = close immediately as before.
     */
    private val stormHold: ((Socket, Long) -> Boolean)? = null,
) {
    private fun emitOutcome(summary: TgSessionSummary): TgSessionSummary {
        stats?.recordOutcome(summary)
        journal?.record(summary)
        onOutcome?.invoke(summary)
        return summary
    }

    private fun censorError(raw: String): String = TgLogCensor.censor(
        raw,
        secrets = listOf(secretHex),
        sensitiveDomains = sensitiveDomains,
    )

    fun handle(clientSocket: Socket, onHandshake: () -> Unit = {}): TgSessionSummary {
        val startedAtMs = System.currentTimeMillis()

        // CT-I07-23.10 (INV19): true when the storm scheduler owns this socket's close.
        var handedOff = false

        /** CZ-28: every exit path records the session's own lifetime, not the caller's stopwatch. */
        fun emit(summary: TgSessionSummary): TgSessionSummary {
            val stamped = if (summary.durationMs > 0L) summary
            else summary.copy(durationMs = System.currentTimeMillis() - startedAtMs)
            // CT-I07-23.10 (INV19): the verdict point. The storm policy classifies this outcome
            // BEFORE any waiting (INV19.4 - counters are never masked by the delay), and a
            // holdable outcome releases the handshake gate first, then hands the socket to the
            // service's scheduler: this session neither waits out the delay nor closes it.
            val policy = stormPolicy
            if (policy != null) {
                val delayMs = policy.onOutcome(stamped)
                if (delayMs > 0L && !clientSocket.isClosed) {
                    onHandshake()
                    val hold = stormHold
                    handedOff = hold != null && hold(clientSocket, delayMs)
                }
            }
            return emitOutcome(stamped)
        }

        var dcIdx: Int? = null
        var transportKind: TgTransportKind? = null
        val c2uBytes = java.util.concurrent.atomic.AtomicLong(0L)
        val u2cBytes = java.util.concurrent.atomic.AtomicLong(0L)
        var setupMs = 0L
        // CT-I04-6.1: dials of this session, filled once the transport chain has run.
        var attempts: List<TgTransportAttempt> = emptyList()

        try {
            clientSocket.tcpNoDelay = true
            clientSocket.soTimeout = initTimeoutMs
            val clientIn = clientSocket.getInputStream()
            val clientOut = clientSocket.getOutputStream()

            var initTimedOut = false
            val initFrame = readExactly(clientIn, MtprotoObf2.INIT_SIZE) { initTimedOut = true }
                ?: return emit(
                    TgSessionSummary(
                        dcIdx = null,
                        transportKind = null,
                        bytesClientToUpstream = 0,
                        bytesUpstreamToClient = 0,
                        error = if (initTimedOut) {
                            "Client sent no obf2 init within $initTimeoutMs ms"
                        } else {
                            "Client closed before 64-byte obf2 init"
                        },
                        closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
                        rejectReason = if (initTimedOut) TgRejectReason.INIT_TIMEOUT else TgRejectReason.CLOSED_BEFORE_INIT,
                    ),
                )

            val handshake = MtprotoObf2.parseClientInit(initFrame, secretHex)
            if (handshake is Obf2HandshakeResult.Rejected) {
                return emit(
                    TgSessionSummary(
                        dcIdx = null,
                        transportKind = null,
                        bytesClientToUpstream = 0,
                        bytesUpstreamToClient = 0,
                        error = handshake.reason,
                        closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
                        // CZ-31: the first bytes decide *whose* link this is; BAD_INIT alone never could.
                        rejectReason = TgRejectShape.classify(initFrame),
                    ),
                )
            }
            val obf2 = (handshake as Obf2HandshakeResult.Accepted).session
            dcIdx = obf2.dcIdx
            // CZ-34: the handshake is over, so the gate permit goes back now - the transfer pumps of a
            // long-lived session must never hold a handshake slot.
            onHandshake()

            // Remove handshake read timeout for long-lived MTProto streams.
            clientSocket.soTimeout = 0

            val setupStartNs = System.nanoTime()
            val connectResult = transportChain.connect(
                dcIdx = obf2.dcIdx,
                isMediaDc = obf2.isMediaDc,
                h2MediaEnabled = h2MediaEnabled,
                isCancelled = { clientSocket.isClosed || clientSocket.isInputShutdown },
            )
            setupMs = (System.nanoTime() - setupStartNs) / 1_000_000L
            attempts = when (connectResult) {
                is TgConnectResult.Connected -> connectResult.attempts
                is TgConnectResult.Failed -> connectResult.attempts
            }
            if (connectResult is TgConnectResult.Failed) {
                val cause = if (connectResult.cancelled) {
                    TgSessionCloseCause.CANCELLED
                } else {
                    TgSessionCloseCause.UPSTREAM_ERROR
                }
                return emit(
                    TgSessionSummary(
                        dcIdx = dcIdx,
                        transportKind = null,
                        bytesClientToUpstream = 0,
                        bytesUpstreamToClient = 0,
                        error = censorError(connectResult.reason),
                        closedBy = cause,
                        setupMs = setupMs,
                        attempts = attempts,
                    ),
                )
            }
            val upstream = (connectResult as TgConnectResult.Connected).connection
            transportKind = upstream.kind

            val tornDown = AtomicBoolean(false)
            val termination = TgSessionTermination()

            fun recordTermination(cause: TgSessionCloseCause, err: String? = null) =
                termination.record(cause, err)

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

            /**
             * rc17 (RC14-07): the pump submission is part of the run's ownership, not a fire-and-forget.
             *
             * The production pool is bounded with a `SynchronousQueue`, so `submit` rejects when the
             * pool is saturated or already shut down - exactly the case a stop during connect produces.
             * Before this, the rejection escaped with the upstream already connected, and the outer
             * `finally` closes only the client: a `DIRECT_TCP` upstream (a raw socket that is not owned
             * by [TgTransportResources]) stayed open, outliving the session whose client had gone.
             */
            fun submitPump(pump: () -> Unit): Future<*> = try {
                relayExecutor.submit(pump)
            } catch (rejected: RejectedExecutionException) {
                tearDownBoth()
                throw rejected
            }

            if (upstream.kind == TgTransportKind.H2_MEDIA) {
                // HTTP/2 POST /api transport exchanges unframed MTProto packets (no outbound obf2).
                val u2cFuture = submitPump {
                    try {
                        while (!tornDown.get()) {
                            val replyBody = try {
                                upstream.receive()
                            } catch (failure: Exception) {
                                if (!tornDown.get()) {
                                    recordTermination(
                                        TgSessionCloseCause.UPSTREAM_ERROR,
                                        "u2c: ${failure.message ?: failure.javaClass.simpleName}",
                                    )
                                }
                                break
                            }
                            if (replyBody == null) {
                                recordTermination(TgSessionCloseCause.UPSTREAM_EOF)
                                break
                            }
                            if (replyBody.isEmpty()) continue
                            val framed = MtprotoPacketFramer.encodeReply(replyBody, obf2.protocolTag)
                            val clientWire = obf2.serverToClientEncryptor.update(framed)
                            try {
                                clientOut.write(clientWire)
                                clientOut.flush()
                            } catch (failure: IOException) {
                                if (!tornDown.get()) {
                                    val cause = if (failure.isClientDisconnect()) {
                                        TgSessionCloseCause.CLIENT_GONE
                                    } else {
                                        TgSessionCloseCause.LOCAL_ERROR
                                    }
                                    recordTermination(
                                        cause,
                                        "u2c-local: ${failure.message ?: failure.javaClass.simpleName}",
                                    )
                                }
                                break
                            }
                            u2cBytes.addAndGet(replyBody.size.toLong())
                        }
                    } finally {
                        tearDownBoth()
                    }
                }

                try {
                    while (!tornDown.get()) {
                        val packet = try {
                            MtprotoPacketFramer.readPacket(
                                clientIn,
                                obf2.clientToServerDecryptor,
                                obf2.protocolTag,
                            )
                        } catch (failure: Exception) {
                            if (!tornDown.get()) {
                                val cause = if (failure.isClientDisconnect()) {
                                    TgSessionCloseCause.CLIENT_GONE
                                } else {
                                    TgSessionCloseCause.LOCAL_ERROR
                                }
                                recordTermination(
                                    cause,
                                    "c2u-local: ${failure.message ?: failure.javaClass.simpleName}",
                                )
                            }
                            break
                        }
                        if (packet == null) {
                            recordTermination(TgSessionCloseCause.CLIENT_EOF)
                            break
                        }
                        try {
                            upstream.send(packet)
                        } catch (failure: Exception) {
                            if (!tornDown.get()) {
                                val cause = if (failure is H2MediaSlotTimeoutException) {
                                    TgSessionCloseCause.LOCAL_CAPACITY
                                } else {
                                    TgSessionCloseCause.UPSTREAM_ERROR
                                }
                                recordTermination(
                                    cause,
                                    "c2u: ${failure.message ?: failure.javaClass.simpleName}",
                                )
                            }
                            break
                        }
                        c2uBytes.addAndGet(packet.size.toLong())
                    }
                } finally {
                    tearDownBoth()
                }

                try {
                    u2cFuture.get(drainTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: java.util.concurrent.TimeoutException) {
                    u2cFuture.cancel(true)
                } catch (_: Exception) {
                }

                val finalCause = termination.cause()
                if (finalCause == TgSessionCloseCause.UPSTREAM_ERROR) {
                    // CT-I04-4.3d / P0.7 as revised by the code review: a genuine in-session
                    // H2_MEDIA -> CF_WS switch needs a framing change (unframed POST /api vs raw
                    // obf2 stream plus a fresh buildPlainUpstreamInit) and replay of un-acked
                    // requests - upstream's REPLAY_* engine, deferred as P2.10. Recovery is
                    // therefore per session: the failed (dc, domain) is already cooled in h2Health
                    // by onRouteFailure, so Telegram's reconnect lands on CF_WS. Dialling CF_WS
                    // here only to close it burned a real TLS+WS handshake per failed media
                    // session and let a throwaway probe rewrite cfBalancer health (the P0.8 class
                    // of pollution). Product decision tracked as Q39 in open-questions.md.
                    stats?.increment("h2_media_failed_recovery_deferred_to_next_session")
                }
                val finalErr = termination.error()?.let { censorError(it) }
                    ?: if (finalCause != TgSessionCloseCause.CLIENT_EOF && finalCause != TgSessionCloseCause.UPSTREAM_EOF) {
                        finalCause.name
                    } else {
                        null
                    }
                return emit(
                    TgSessionSummary(
                        dcIdx = dcIdx,
                        transportKind = transportKind,
                        bytesClientToUpstream = c2uBytes.get(),
                        bytesUpstreamToClient = u2cBytes.get(),
                        error = finalErr,
                        closedBy = finalCause,
                        setupMs = setupMs,
                        attempts = attempts,
                    ),
                )
            }

            // Stream transports (WS / CF-WS / TCP): re-encrypt outbound with plain MTProto obf2.
            val outboundObf2 = MtprotoObf2.buildPlainUpstreamInit(
                protocolTag = obf2.protocolTag,
                dcIdx = obf2.dcIdx,
            )
            try {
                upstream.send(outboundObf2.wireInit)
            } catch (failure: IOException) {
                tearDownBoth()
                return emit(
                    TgSessionSummary(
                        dcIdx = dcIdx,
                        transportKind = transportKind,
                        bytesClientToUpstream = 0L,
                        bytesUpstreamToClient = 0L,
                        error = censorError("init: ${failure.message ?: failure.javaClass.simpleName}"),
                        closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
                        setupMs = setupMs,
                        attempts = attempts,
                    ),
                )
            }

            // Pump upstream -> client on a worker thread.
            val u2cFuture = submitPump {
                try {
                    while (!tornDown.get()) {
                        val upstreamWireChunk = try {
                            upstream.receive()
                        } catch (failure: IOException) {
                            if (!tornDown.get()) {
                                recordTermination(
                                    TgSessionCloseCause.UPSTREAM_ERROR,
                                    "u2c: ${failure.message ?: failure.javaClass.simpleName}",
                                )
                            }
                            break
                        }
                        if (upstreamWireChunk == null) {
                            recordTermination(TgSessionCloseCause.UPSTREAM_EOF)
                            break
                        }
                        if (upstreamWireChunk.isEmpty()) continue
                        val plainChunk = outboundObf2.upstreamDecryptor.update(upstreamWireChunk)
                        val clientWireChunk = obf2.serverToClientEncryptor.update(plainChunk)
                        try {
                            clientOut.write(clientWireChunk)
                            clientOut.flush()
                        } catch (failure: IOException) {
                            if (!tornDown.get()) {
                                val cause = if (failure.isClientDisconnect()) {
                                    TgSessionCloseCause.CLIENT_GONE
                                } else {
                                    TgSessionCloseCause.LOCAL_ERROR
                                }
                                recordTermination(
                                    cause,
                                    "u2c-local: ${failure.message ?: failure.javaClass.simpleName}",
                                )
                            }
                            break
                        }
                        u2cBytes.addAndGet(plainChunk.size.toLong())
                    }
                } finally {
                    tearDownBoth()
                }
            }

            // Pump client -> upstream on the current session thread.
            // Mirror upstream Flowseal/tg-ws-proxy MsgSplitter: split TCP chunks into individual
            // MTProto packets on WebSocket transports (DIRECT_WS / CF_WS) so each packet is sent
            // as its own WS binary frame.
            val msgSplitter = if (
                upstream.kind == TgTransportKind.DIRECT_WS || upstream.kind == TgTransportKind.CF_WS
            ) {
                MtprotoMsgSplitter(obf2.protocolTag)
            } else {
                null
            }
            try {
                val buf = ByteArray(16 * 1024)
                while (!tornDown.get()) {
                    val read = try {
                        clientIn.read(buf)
                    } catch (failure: IOException) {
                        if (!tornDown.get()) {
                            val cause = if (failure.isClientDisconnect()) {
                                TgSessionCloseCause.CLIENT_GONE
                            } else {
                                TgSessionCloseCause.LOCAL_ERROR
                            }
                            recordTermination(
                                cause,
                                "c2u-local: ${failure.message ?: failure.javaClass.simpleName}",
                            )
                        }
                        break
                    }
                    if (read <= 0) {
                        if (msgSplitter != null) {
                            for (tail in msgSplitter.flush()) {
                                try {
                                    upstream.send(tail)
                                } catch (_: IOException) {
                                    break
                                }
                            }
                        }
                        recordTermination(TgSessionCloseCause.CLIENT_EOF)
                        break
                    }
                    val plainChunk = obf2.clientToServerDecryptor.update(buf, 0, read)
                    if (plainChunk.isNotEmpty()) {
                        val upstreamWireChunk = outboundObf2.upstreamEncryptor.update(plainChunk)
                        val frames = msgSplitter?.split(upstreamWireChunk, plainChunk) ?: listOf(upstreamWireChunk)
                        var sendFailed = false
                        for (frame in frames) {
                            try {
                                upstream.send(frame)
                                c2uBytes.addAndGet(frame.size.toLong())
                            } catch (failure: IOException) {
                                if (!tornDown.get()) {
                                    recordTermination(
                                        TgSessionCloseCause.UPSTREAM_ERROR,
                                        "c2u: ${failure.message ?: failure.javaClass.simpleName}",
                                    )
                                }
                                sendFailed = true
                                break
                            }
                        }
                        if (sendFailed) break
                    }
                }
            } finally {
                tearDownBoth()
            }

            try {
                u2cFuture.get(drainTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                u2cFuture.cancel(true)
            } catch (_: Exception) {
            }

            val finalCause = termination.cause()
            val finalErr = termination.error()?.let { censorError(it) }
                ?: if (finalCause != TgSessionCloseCause.CLIENT_EOF && finalCause != TgSessionCloseCause.UPSTREAM_EOF) {
                    finalCause.name
                } else {
                    null
                }
            return emit(
                TgSessionSummary(
                    dcIdx = dcIdx,
                    transportKind = transportKind,
                    bytesClientToUpstream = c2uBytes.get(),
                    bytesUpstreamToClient = u2cBytes.get(),
                    error = finalErr,
                    closedBy = finalCause,
                    setupMs = setupMs,
                    attempts = attempts,
                ),
            )
        } catch (failure: Exception) {
            val safeError = censorError(failure.message ?: failure.javaClass.simpleName)
            return emit(
                TgSessionSummary(
                    dcIdx = dcIdx,
                    transportKind = transportKind,
                    bytesClientToUpstream = c2uBytes.get(),
                    bytesUpstreamToClient = u2cBytes.get(),
                    error = safeError,
                    closedBy = TgSessionCloseCause.LOCAL_ERROR,
                    setupMs = setupMs,
                    attempts = attempts,
                ),
            )
        } finally {
            // CT-I07-23.10 (INV19): a socket handed to the storm scheduler is closed by the
            // scheduler (or by run teardown), never here - closing it would defeat the delay
            // the policy just chose.
            if (!handedOff) {
                try {
                    clientSocket.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun readExactly(input: InputStream, count: Int, onTimeout: () -> Unit = {}): ByteArray? {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = try {
                input.read(out, offset, count - offset)
            } catch (_: java.net.SocketTimeoutException) {
                // CZ-24: a silent socket is a reject with its own reason, not a broken session.
                onTimeout()
                return null
            } catch (_: EOFException) {
                return null
            }
            if (read <= 0) return null
            offset += read
        }
        return out
    }

    companion object {
        /**
         * CZ-24: the init window stays at 10 s - shortening it would only classify a slow client as
         * an error sooner, and the owner rightly refused behavioural drift. Silent sockets are bounded
         * by [TgHandshakeGate] (24 concurrent handshakes) and now end as a reject with
         * [TgRejectReason.INIT_TIMEOUT] instead of a failed session.
         */
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
