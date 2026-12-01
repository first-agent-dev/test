package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * OkHttp 4.12.0 HTTP/2 (with HTTP/1.1 fallback) POST `/api` media transport matching
 * Flowseal/tg-ws-proxy `cf_h2.py` (ARCH-TG-3 / CT-I04-2.2).
 *
 * Each `send(packet)` posts one unframed MTProto packet to `https://kws{dc}.{domain}/api`
 * (or `http://...` if TLS is blocked on the current network) and enqueues the response body
 * for `receive()`.
 */
class TgH2MediaTransport(
    private val client: OkHttpClient,
) : TgUpstreamConnector {
    private val prefersTls = AtomicBoolean(true)

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        if (domain.isNullOrBlank()) {
            throw IOException("CF-H2 media transport requires a configured CF domain")
        }
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val normalizedDomain = domain.trim().lowercase()
        val firstSecure = prefersTls.get()

        val activeUrl = try {
            val url = buildApiUrl(absDc, normalizedDomain, firstSecure)
            preflight(url)
            url
        } catch (_: IOException) {
            val secondSecure = !firstSecure
            val url = buildApiUrl(absDc, normalizedDomain, secondSecure)
            preflight(url)
            prefersTls.set(secondSecure)
            url
        }

        val incoming = LinkedBlockingQueue<ByteArray>(MAX_QUEUE_REPLIES)
        val closed = AtomicBoolean(false)
        val streamError = AtomicReference<Throwable?>(null)
        val label = "cf-h2-media:dc$absDc"

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
            override val label: String = label

            override fun send(data: ByteArray) {
                if (closed.get()) throw IOException("H2 media channel closed")
                val request = Request.Builder()
                    .url(activeUrl)
                    .header("Origin", "https://web.telegram.org")
                    .post(data.toRequestBody(OCTET_STREAM))
                    .build()
                try {
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw IOException("CF /api HTTP ${response.code}")
                        }
                        val bodyBytes = response.body?.bytes() ?: ByteArray(0)
                        if (bodyBytes.isNotEmpty() && !closed.get()) {
                            if (!incoming.offer(bodyBytes)) {
                                streamError.compareAndSet(null, IOException("H2 media reply queue overflow"))
                                close()
                            }
                        }
                    }
                } catch (failure: IOException) {
                    streamError.compareAndSet(null, failure)
                    close()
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
                        throw IOException("H2 media stream failed: ${failure.message}", failure)
                    }
                    return null
                }
                return chunk
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    incoming.offer(EOF_MARKER)
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun preflight(url: String) {
        val probe = Request.Builder()
            .url(url)
            .head()
            .build()
        client.newCall(probe).execute().use { response ->
            val ok = response.isSuccessful || response.code == 405 || response.code == 501
            if (!ok) {
                throw IOException("CF /api preflight HTTP ${response.code}")
            }
        }
    }

    companion object {
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private const val MAX_QUEUE_REPLIES = 64
        private val EOF_MARKER = ByteArray(0)

        fun buildApiUrl(absDc: Int, domain: String, secure: Boolean = true): String {
            val scheme = if (secure) "https" else "http"
            return "$scheme://kws$absDc.${domain.trim().lowercase()}/api"
        }
    }
}
