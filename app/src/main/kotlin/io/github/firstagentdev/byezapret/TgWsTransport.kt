package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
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
 */
class TgWsTransport(
    private val client: OkHttpClient = defaultClient(),
    private val connectTimeoutMs: Long = 8_000L,
) : TgUpstreamConnector {

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        val absDc = kotlin.math.abs(dcIdx).coerceIn(1, 5)
        val url = if (domain.isNullOrBlank()) {
            "wss://kws$absDc.web.telegram.org/apiws"
        } else {
            "wss://$domain/apiws?dc=$absDc"
        }
        val kind = if (domain.isNullOrBlank()) TgTransportKind.DIRECT_WS else TgTransportKind.CF_WS
        val label = if (domain.isNullOrBlank()) "ws:dc$absDc" else "cf-ws:dc$absDc"

        val openLatch = CountDownLatch(1)
        val openError = AtomicReference<Throwable?>(null)
        val incoming = LinkedBlockingQueue<ByteArray>()
        val closed = AtomicBoolean(false)

        val request = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "binary")
            .build()

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    openLatch.countDown()
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!closed.get()) {
                        incoming.offer(bytes.toByteArray())
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    closed.set(true)
                    incoming.offer(EOF_MARKER)
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.set(true)
                    incoming.offer(EOF_MARKER)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    openError.compareAndSet(null, t)
                    closed.set(true)
                    incoming.offer(EOF_MARKER)
                    openLatch.countDown()
                }
            },
        )

        val opened = openLatch.await(connectTimeoutMs, TimeUnit.MILLISECONDS)
        if (!opened) {
            ws.cancel()
            throw IOException("WebSocket connect timeout for $label")
        }
        openError.get()?.let { failure ->
            ws.cancel()
            throw IOException("WebSocket connect failed for $label: ${failure.message}", failure)
        }

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = kind
            override val label: String = label

            override fun send(data: ByteArray) {
                if (closed.get() || !ws.send(data.toByteString())) {
                    throw IOException("WebSocket send failed for $label")
                }
            }

            override fun receive(): ByteArray? {
                val chunk = try {
                    incoming.take()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                return if (chunk === EOF_MARKER) null else chunk
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    incoming.offer(EOF_MARKER)
                    ws.close(1000, "closed")
                }
            }
        }
    }

    companion object {
        private val EOF_MARKER = ByteArray(0)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
    }
}
