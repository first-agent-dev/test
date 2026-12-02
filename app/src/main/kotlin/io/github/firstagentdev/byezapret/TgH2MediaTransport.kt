package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * OkHttp 4.12.0 multiplexed HTTP/2 (with HTTP/1.1 fallback) POST `/api` media transport
 * matching Flowseal/tg-ws-proxy `cf_h2.py` (ARCH-TG-3 / CT-I04-2.2).
 *
 * Safeguards:
 * - True multiplexed async `enqueue()` with bounded concurrency (MAX_IN_FLIGHT_PER_CHANNEL = 8).
 * - Cached preflight per (dc, domain) to eliminate extra HEAD RTT on every media socket.
 * - Deterministic cancellation of all in-flight OkHttp Calls on close().
 */
class TgH2MediaTransport(
    private val client: OkHttpClient,
    private val stats: TgStats? = null,
) : TgUpstreamConnector {
    private val prefersTls = AtomicBoolean(true)
    private val verifiedApiUrls = ConcurrentHashMap<String, String>()

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        if (domain.isNullOrBlank()) {
            throw IOException("CF-H2 media transport requires a configured CF domain")
        }
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val normalizedDomain = domain.trim().lowercase()
        val cacheKey = "$absDc:$normalizedDomain"

        val activeUrl = verifiedApiUrls[cacheKey] ?: resolveAndPreflight(absDc, normalizedDomain).also {
            verifiedApiUrls[cacheKey] = it
        }

        val incoming = LinkedBlockingQueue<ByteArray>(MAX_QUEUE_REPLIES)
        val inFlightSlots = Semaphore(MAX_IN_FLIGHT_PER_CHANNEL)
        val inFlightCalls = ConcurrentHashMap.newKeySet<Call>()
        val closed = AtomicBoolean(false)
        val streamError = AtomicReference<Throwable?>(null)
        val label = "cf-h2-media:dc$absDc"

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
            override val label: String = label

            override fun send(data: ByteArray) {
                if (closed.get()) throw IOException("H2 media channel closed")
                try {
                    inFlightSlots.acquire()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted waiting for H2 media slot")
                }
                if (closed.get()) {
                    inFlightSlots.release()
                    throw IOException("H2 media channel closed")
                }

                val request = Request.Builder()
                    .url(activeUrl)
                    .header("Origin", "https://web.telegram.org")
                    .post(data.toRequestBody(OCTET_STREAM))
                    .build()
                val call = client.newCall(request)
                inFlightCalls.add(call)
                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            inFlightCalls.remove(call)
                            inFlightSlots.release()
                            if (!closed.get()) {
                                verifiedApiUrls.remove(cacheKey)
                                streamError.compareAndSet(null, e)
                                close()
                            }
                        }

                        override fun onResponse(call: Call, response: Response) {
                            inFlightCalls.remove(call)
                            try {
                                response.use { res ->
                                    if (!res.isSuccessful) {
                                        if (!closed.get()) {
                                            verifiedApiUrls.remove(cacheKey)
                                            streamError.compareAndSet(null, IOException("CF /api HTTP ${res.code}"))
                                            close()
                                        }
                                        return
                                    }
                                    val bodyBytes = res.body?.bytes() ?: ByteArray(0)
                                    if (bodyBytes.isNotEmpty() && !closed.get()) {
                                        if (!incoming.offer(bodyBytes)) {
                                            stats?.increment("h2_reply_queue_overflows")
                                            streamError.compareAndSet(null, IOException("H2 media reply queue overflow"))
                                            close()
                                        }
                                    }
                                }
                            } catch (ioe: IOException) {
                                if (!closed.get()) {
                                    streamError.compareAndSet(null, ioe)
                                    close()
                                }
                            } finally {
                                inFlightSlots.release()
                            }
                        }
                    },
                )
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
                    for (call in inFlightCalls.toList()) {
                        call.cancel()
                    }
                    inFlightCalls.clear()
                    incoming.clear()
                    incoming.offer(EOF_MARKER)
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun resolveAndPreflight(absDc: Int, normalizedDomain: String): String {
        val firstSecure = prefersTls.get()
        return try {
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
        private const val MAX_IN_FLIGHT_PER_CHANNEL = 8
        private const val MAX_QUEUE_REPLIES = 64
        private val EOF_MARKER = ByteArray(0)

        fun buildApiUrl(absDc: Int, domain: String, secure: Boolean = true): String {
            val scheme = if (secure) "https" else "http"
            return "$scheme://kws$absDc.${domain.trim().lowercase()}/api"
        }
    }
}
