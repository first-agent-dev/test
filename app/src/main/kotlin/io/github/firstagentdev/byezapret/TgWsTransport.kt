package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * OkHttp 4.12.0 RFC 6455 WebSocket upstream transport for Telegram DCs and CF-proxy domains
 * (ARCH-TG-3 / CT-I04-2.2).
 *
 * Safeguards:
 * - Strict Telegram DC validation (abs(dcIdx) in 1..5).
 * - Bounded incoming frame queue (prevents OOM during large media downloads).
 * - Propagates post-open stream failures as IOException from receive() instead of silent EOF.
 */
/**
 * Owns a single shared OkHttpClient (Dispatcher + ConnectionPool) for the lifetime of a
 * TgRelayService run and releases all pools/threads deterministically on close() (C6).
 */
class TgTransportResources(
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
        .dns(TelegramWsDns())
        .dispatcher(
            okhttp3.Dispatcher().apply {
                // Upstream MAX_LANE_REQUESTS=64 (cf_h2.py:28). Per-host gate does not throttle
                // WebSocket calls (Dispatcher.kt:120-122), whereas global maxRequests counts
                // every live WebSocket (RealWebSocket.kt:194 loopReader() holds the AsyncCall
                // slot for its whole lifetime). 64/128 prevents semaphore-vs-dispatcher deadlock.
                maxRequestsPerHost = 64
                maxRequests = 128
            },
        )
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        // No pingInterval: upstream tg-ws-proxy never sends an unsolicited PING to Telegram -
        // proxy/raw_websocket.py builds only OP_BINARY (:204/:213), OP_CLOSE (:227) and OP_PONG
        // as a reply to a server PING (:234-241), so parity says stay silent. An earlier device log
        // was read as "the kws endpoint cuts the flow at ~+25 s"; two later runs carrying the dur=
        // field contradict that periodicity (cuts at 0.56-6.4 s, healthy sessions 1.2-39 s, no
        // clustering), and every cut names EOFException, i.e. the peer's TCP ended without a Close
        // frame. Still true and still unmeasured: with readTimeout(0) and no ping, a silently
        // dropped socket is no longer noticed in ~2 ping intervals (RealWebSocket.kt:551-573) -
        // Q43; the route-policy half of the same evidence is Q42/Q45.
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) : java.io.Closeable {
    /**
     * Derived HTTP/H2 client sharing the same Dispatcher and ConnectionPool (OkHttpClient.kt:502-503),
     * with per-operation read/write timeouts matching upstream REQUEST_TIMEOUT=65s / SETUP_TIMEOUT=8s
     * (cf_h2.py:635 + httpcore per-read/write semantics, CT-I04-5.1 / Q47). Deliberately omits
     * callTimeout so legitimate slow >=5 MB downloads/uploads are never aborted by a whole-call cap.
     * Inherits followRedirects(false)/followSslRedirects(false) from httpClient so 301 never rewrites
     * MTProto POST into bodyless GET or tricks ws:// fallback (CT-I04-4.2a / P0.1 / P0.5).
     */
    val h2HttpClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(65, TimeUnit.SECONDS)
        .writeTimeout(65, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.MILLISECONDS)
        .build()

    override fun close() {
        httpClient.dispatcher.cancelAll()
        httpClient.connectionPool.evictAll()
        httpClient.dispatcher.executorService.shutdown()
    }
}

/**
 * Mirrors default tg-ws-proxy DC->IP overrides (2:149.154.167.220, 4:149.154.167.220)
 * while preserving TLS SNI and Host header for kws*.web.telegram.org.
 */
internal class TelegramWsDns(
    private val dcIpOverrides: Map<Int, String> = DEFAULT_DC_IP_OVERRIDES,
    private val fallback: Dns = Dns.SYSTEM,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val lower = hostname.lowercase()
        val match = KWS_HOST_REGEX.matchEntire(lower)
        if (match != null) {
            val dc = match.groupValues[1].toIntOrNull()
            val overrideIp = dc?.let { dcIpOverrides[it] }
            if (overrideIp != null) {
                return listOf(InetAddress.getByName(overrideIp))
            }
        }
        return prioritizeIpv4(fallback.lookup(hostname))
    }

    companion object {
        private val KWS_HOST_REGEX = Regex("^kws([1-5])(?:-1)?\\.web\\.telegram\\.org$")
        val DEFAULT_DC_IP_OVERRIDES: Map<Int, String> = mapOf(
            2 to "149.154.167.220",
            4 to "149.154.167.220",
        )

        /**
         * Sorts DNS results IPv4-first to avoid hanging IPv6 routes on Android Wi-Fi/cellular
         * (Flowseal/tg-ws-proxy#1695).
         */
        fun prioritizeIpv4(addresses: List<InetAddress>): List<InetAddress> {
            val ipv4 = addresses.filterIsInstance<java.net.Inet4Address>()
            if (ipv4.isEmpty() || ipv4.size == addresses.size) return addresses
            val others = addresses.filterNot { it is java.net.Inet4Address }
            return ipv4 + others
        }
    }
}

class TgWsTransport(
    private val client: OkHttpClient,
    private val connectTimeoutMs: Long = 2_500L,
    private val maxQueueFrames: Int = DEFAULT_MAX_QUEUE_FRAMES,
    private val schemePreference: TgSchemePreference = TgSchemePreference(),
) : TgUpstreamConnector {
    private class WsConnectFailure(
        message: String,
        val tlsClass: Boolean,
        val responseCode: Int? = null,
        cause: Throwable? = null,
    ) : IOException(message, cause)

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        val absDc = validateTelegramDc(dcIdx)
        val isMedia = dcIdx < 0
        val kind = if (domain.isNullOrBlank()) TgTransportKind.DIRECT_WS else TgTransportKind.CF_WS
        val label = if (domain.isNullOrBlank()) "ws:dc$dcIdx" else "cf-ws:dc$dcIdx"

        if (domain.isNullOrBlank()) {
            if (!isMedia) {
                return connectSingle(buildEndpointUrl(absDc, false, null, secure = true), kind, label)
            }
            // CT-I04-4.4f / P2.1: try kws{dc}-1 then kws{dc} on direct Telegram media route.
            val hosts = directWsMediaHosts(absDc)
            var lastErr: IOException? = null
            for (host in hosts) {
                try {
                    return connectSingle("wss://$host/apiws", kind, label)
                } catch (ioe: IOException) {
                    lastErr = ioe
                }
            }
            throw lastErr ?: IOException("Direct media WS connect failed for $label")
        }

        // Single generation-scoped scheme preference shared with H2 (CT-I04-4.3c / P2.2).
        val firstSecure = schemePreference.prefersTls()
        val firstLabel = if (firstSecure) label else "$label:plain"
        return try {
            connectSingle(buildEndpointUrl(absDc, isMedia, domain, secure = firstSecure), kind, firstLabel)
        } catch (firstErr: IOException) {
            val wsFail = firstErr as? WsConnectFailure
            val isTlsClass = wsFail?.tlsClass ?: true
            val isRedirect = wsFail?.responseCode in 300..399
            if (!isTlsClass && !isRedirect) {
                throw firstErr
            }
            val secondSecure = !firstSecure
            val secondLabel = if (secondSecure) label else "$label:plain"
            val conn = connectSingle(buildEndpointUrl(absDc, isMedia, domain, secure = secondSecure), kind, secondLabel)
            schemePreference.onTransportFailure(failedSecure = firstSecure, tlsClass = isTlsClass)
            conn
        }
    }

    private fun connectSingle(
        url: String,
        kind: TgTransportKind,
        label: String,
    ): TgUpstreamConnection {
        val openLatch = CountDownLatch(1)
        val openError = AtomicReference<Throwable?>(null)
        val openErrorTlsClass = AtomicBoolean(true)
        val openErrorCode = AtomicReference<Int?>(null)
        val streamError = AtomicReference<Throwable?>(null)
        val incoming = LinkedBlockingQueue<ByteArray>(maxQueueFrames)
        val closed = AtomicBoolean(false)

        val request = Request.Builder()
            .url(url)
            .header("Origin", "https://web.telegram.org")
            .header("Sec-WebSocket-Protocol", "binary")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
            .build()

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    openLatch.countDown()
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (closed.get()) return
                    if (!incoming.offer(bytes.toByteArray())) {
                        streamError.compareAndSet(null, IOException("WebSocket incoming queue overflow for $label"))
                        if (closed.compareAndSet(false, true)) {
                            incoming.clear()
                            incoming.offer(EOF_MARKER)
                            webSocket.cancel()
                        }
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    if (closed.compareAndSet(false, true)) {
                        incoming.clear()
                        incoming.offer(EOF_MARKER)
                    }
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (closed.compareAndSet(false, true)) {
                        incoming.clear()
                        incoming.offer(EOF_MARKER)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (openError.compareAndSet(null, t)) {
                        // response == null means the edge never answered (TLS/route-class failure).
                        // A DNS failure is excluded: switching scheme cannot repair name resolution.
                        openErrorTlsClass.set(response == null && !t.isDnsResolutionFailure())
                        openErrorCode.set(response?.code)
                    }
                    streamError.compareAndSet(null, t)
                    if (closed.compareAndSet(false, true)) {
                        incoming.clear()
                        incoming.offer(EOF_MARKER)
                    }
                    openLatch.countDown()
                }
            },
        )

        val opened = openLatch.await(connectTimeoutMs, TimeUnit.MILLISECONDS)
        if (!opened) {
            ws.cancel()
            throw WsConnectFailure("WebSocket connect timeout for $label", tlsClass = true)
        }
        openError.get()?.let { failure ->
            ws.cancel()
            throw WsConnectFailure(
                "WebSocket connect failed for $label: ${describeWsFailure(failure)}",
                tlsClass = openErrorTlsClass.get(),
                responseCode = openErrorCode.get(),
                cause = failure,
            )
        }

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = kind
            override val label: String = label

            override fun send(data: ByteArray) {
                if (closed.get() || !ws.send(data.toByteString())) {
                    val failure = IOException("WebSocket send failed for $label")
                    streamError.compareAndSet(null, failure)
                    if (closed.compareAndSet(false, true)) {
                        incoming.clear()
                        incoming.offer(EOF_MARKER)
                        ws.cancel()
                    }
                    throw failure
                }
            }

            override fun receive(): ByteArray? {
                val chunk = try {
                    incoming.take()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                if (chunk === EOF_MARKER) {
                    streamError.get()?.let { failure ->
                        throw IOException("WebSocket stream failed for $label: ${describeWsFailure(failure)}", failure)
                    }
                    return null
                }
                return chunk
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    incoming.clear()
                    incoming.offer(EOF_MARKER)
                    ws.close(1000, "closed")
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_FRAMES: Int = 256
        private val EOF_MARKER = ByteArray(0)

        @Throws(IOException::class)
        fun validateTelegramDc(dcIdx: Int): Int {
            val absDc = kotlin.math.abs(dcIdx)
            if (absDc == 203) return 2
            if (absDc !in 1..5) {
                throw IOException("Unsupported Telegram DC index: $dcIdx")
            }
            return absDc
        }

        fun directWsMediaHosts(absDc: Int): List<String> = listOf(
            "kws$absDc-1.web.telegram.org",
            "kws$absDc.web.telegram.org",
        )

        fun buildEndpointUrl(
            absDc: Int,
            isMedia: Boolean,
            cfDomain: String?,
            secure: Boolean = true,
        ): String {
            val scheme = if (secure) "wss" else "ws"
            val isDirectTelegram = cfDomain.isNullOrBlank()
            val hostPrefix = if (isDirectTelegram && isMedia) "kws$absDc-1" else "kws$absDc"
            val baseDomain = if (isDirectTelegram) "web.telegram.org" else cfDomain!!.trim().lowercase()
            return "$scheme://$hostPrefix.$baseDomain/apiws"
        }
    }
}

/**
 * Names the exception class alongside its message.
 *
 * The failures that matter most here carry `message == null`: OkHttp surfaces a bare
 * `EOFException` when the peer or a middlebox cuts the TCP flow without a WebSocket Close
 * frame, so the device log read "WebSocket stream failed for ws:dc2: null" and could not
 * distinguish a mid-flow cut (EOFException) from a reset (SocketException) or a TLS failure
 * (SSLException) - which is exactly the distinction that decides whether the route or the
 * scheme is at fault. Class names carry no domain or secret, so INV3 is unaffected.
 */
internal fun describeWsFailure(failure: Throwable?): String {
    if (failure == null) return "no-error"
    val name = failure.javaClass.simpleName
    val message = failure.message
    return if (message.isNullOrBlank()) name else "$name: $message"
}
