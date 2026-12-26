package io.github.firstagentdev.byezapret

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Callback
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Typed local-capacity exception thrown when H2 in-flight slot admission times out (CT-I04-5.1 / A-1).
 * Classified by TgRelaySession as LOCAL_CAPACITY (never UPSTREAM_ERROR) and never cools route health.
 */
class H2MediaSlotTimeoutException(message: String) : IOException(message)

/**
 * Typed HTTP/H2 `/api` outcome (CT-I04-4.2d / P1.8 / P2.6):
 * separates answered HTTP statuses from TLS/route transport failures.
 */
sealed interface TgApiReply {
    data class Ok(
        val body: ByteArray,
        val protocol: Protocol,
        val contentType: String?,
    ) : TgApiReply

    data class HttpStatus(
        val code: Int,
        val contentType: String?,
    ) : TgApiReply

    data class TransportFailure(
        val cause: IOException,
        val tlsClass: Boolean,
    ) : TgApiReply
}

/**
 * OkHttp 4.12.0 multiplexed HTTP/2 (with HTTP/1.1 plain-HTTP fallback preserved for Wi-Fi networks
 * blocking outbound 443) POST `/api` media transport (ARCH-TG-3 / CT-I04-2.2 / CT-I04-4.2).
 */
class TgH2MediaTransport(
    private val client: OkHttpClient,
    private val stats: TgStats? = null,
    private val slotAcquireTimeoutMs: Long = DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS,
    private val onRouteFailure: ((dcIdx: Int, domain: String) -> Unit)? = null,
    private val schemePreference: TgSchemePreference = TgSchemePreference(),
    /**
     * CZ-32: how long one `/api` POST may stay unanswered before it counts as a failed transfer.
     * The edge accepts the POST and sends nothing; without this deadline the only bound was OkHttp's
     * 65 s idle timeout, i.e. we learned about the blackhole long after Telegram had given up (the
     * rc6 LTE run: 83 sessions with down=0 and no fault of ours at all).
     */
    private val firstByteTimeoutMs: Long = DEFAULT_FIRST_BYTE_TIMEOUT_MS,
    /** CZ-32: consults the (dc, domain) cooldown so a cooled route is not re-entered blindly. */
    private val routeAvailable: ((dcIdx: Int, domain: String) -> Boolean)? = null,
) : TgUpstreamConnector {
    private data class VerifiedEndpoint(val url: String, val secure: Boolean)

    private data class PreflightAttempt(val reply: TgApiReply, val attempt: TgTransportAttempt)

    private data class PreflightOutcome(val endpoint: VerifiedEndpoint, val attempts: List<TgTransportAttempt>)

    private val verifiedApiUrls = ConcurrentHashMap<String, VerifiedEndpoint>()

    fun clearVerifiedUrls() {
        verifiedApiUrls.clear()
    }

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        if (domain.isNullOrBlank()) {
            throw IOException("CF-H2 media transport requires a configured CF domain")
        }
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val normalizedDomain = domain.trim().lowercase()
        val cacheKey = "$absDc:$normalizedDomain"
        if (routeAvailable?.invoke(dcIdx, normalizedDomain) == false) {
            throw TgDialFailure(
                message = "CF-H2 media route cooling for dc$absDc",
                attemptStage = TgAttemptStage.UNKNOWN,
                attemptRoute = null,
            )
        }

        // CT-I04-6.1: a cached endpoint costs no I/O, so the attempt list stays empty and the chain
        // records a ~0 ms READY attempt; a fresh endpoint records one attempt per preflight dial.
        val cached = verifiedApiUrls[cacheKey]
        val endpoint: VerifiedEndpoint
        val priorAttempts: List<TgTransportAttempt>
        if (cached != null) {
            endpoint = cached
            priorAttempts = emptyList()
        } else {
            val resolved = resolveAndPreflight(absDc, normalizedDomain)
            endpoint = resolved.endpoint
            priorAttempts = resolved.attempts
            verifiedApiUrls[cacheKey] = endpoint
        }
        return openChannel(
            absDc = absDc,
            dcIdx = dcIdx,
            normalizedDomain = normalizedDomain,
            cacheKey = cacheKey,
            activeUrl = endpoint.url,
            routeClass = if (endpoint.secure) TgRouteClass.CF_TLS else TgRouteClass.CF_PLAIN,
            prior = priorAttempts,
        )
    }

    /**
     * Direct-URL channel opener used by JVM loopback validation tests (TEST-I04-4.2) and
     * internal connect() after preflight resolution.
     */
    internal fun openChannel(
        absDc: Int,
        dcIdx: Int,
        normalizedDomain: String,
        cacheKey: String,
        activeUrl: String,
        routeClass: TgRouteClass? = null,
        prior: List<TgTransportAttempt> = emptyList(),
    ): TgUpstreamConnection {
        val incoming = LinkedBlockingQueue<ByteArray>(MAX_QUEUE_REPLIES)
        val inFlightSlots = Semaphore(MAX_IN_FLIGHT_PER_CHANNEL)
        val inFlightCalls = ConcurrentHashMap.newKeySet<Call>()
        val closed = AtomicBoolean(false)
        val streamError = AtomicReference<Throwable?>(null)
        val label = "cf-h2-media:dc$absDc"

        return object : TgUpstreamConnection {
            override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
            override val label: String = label
            override val route: TgRouteClass? = routeClass
            override val priorAttempts: List<TgTransportAttempt> = prior

            override fun send(data: ByteArray) {
                if (closed.get()) throw IOException("H2 media channel closed")
                val acquired = try {
                    inFlightSlots.tryAcquire(slotAcquireTimeoutMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted waiting for H2 media slot")
                }
                if (!acquired) {
                    stats?.increment("h2_slot_timeouts")
                    throw H2MediaSlotTimeoutException("H2 media slot timeout")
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
                val answered = java.util.concurrent.atomic.AtomicBoolean(false)
                val watchdog =
                    java.util.concurrent.atomic.AtomicReference<
                        java.util.concurrent.ScheduledFuture<*>?,
                    >(null)
                call.enqueue(
                    object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            answered.set(true)
                            watchdog.get()?.cancel(false)
                            inFlightCalls.remove(call)
                            inFlightSlots.release()
                            if (!closed.get()) {
                                verifiedApiUrls.remove(cacheKey)
                                onRouteFailure?.invoke(dcIdx, normalizedDomain)
                                streamError.compareAndSet(null, e)
                                close()
                            }
                        }

                        override fun onResponse(call: Call, response: Response) {
                            answered.set(true)
                            watchdog.get()?.cancel(false)
                            inFlightCalls.remove(call)
                            try {
                                response.use { res ->
                                    handlePostResponse(
                                        res = res,
                                        dcIdx = dcIdx,
                                        normalizedDomain = normalizedDomain,
                                        cacheKey = cacheKey,
                                        incoming = incoming,
                                        closed = closed,
                                        streamError = streamError,
                                        closeChannel = { close() },
                                    )
                                }
                            } catch (ioe: IOException) {
                                if (!closed.get()) {
                                    verifiedApiUrls.remove(cacheKey)
                                    // Reading the body is the common mid-transfer failure (reset,
                                    // stall, partial frame). Upstream cools the domain on OSError
                                    // (cf_h2.py:799-801); without this the next session would
                                    // retry the very route that just failed mid-download.
                                    onRouteFailure?.invoke(dcIdx, normalizedDomain)
                                    streamError.compareAndSet(null, ioe)
                                    close()
                                }
                            } finally {
                                inFlightSlots.release()
                            }
                        }
                    },
                )
                // CZ-32: silence is a failure, not patience. Fires only when no response headers arrived.
                if (firstByteTimeoutMs > 0) {
                    watchdog.set(
                        WATCHDOG.schedule(
                            {
                                if (answered.compareAndSet(false, true)) {
                                    call.cancel()
                                    if (!closed.get()) {
                                        verifiedApiUrls.remove(cacheKey)
                                        onRouteFailure?.invoke(dcIdx, normalizedDomain)
                                        stats?.increment("h2_post_silent")
                                        streamError.compareAndSet(
                                            null,
                                            java.net.SocketTimeoutException(
                                                "no reply to CF /api POST within ${firstByteTimeoutMs}ms",
                                            ),
                                        )
                                        close()
                                    }
                                }
                            },
                            firstByteTimeoutMs,
                            TimeUnit.MILLISECONDS,
                        ),
                    )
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

    private fun handlePostResponse(
        res: Response,
        dcIdx: Int,
        normalizedDomain: String,
        cacheKey: String,
        incoming: LinkedBlockingQueue<ByteArray>,
        closed: AtomicBoolean,
        streamError: AtomicReference<Throwable?>,
        closeChannel: () -> Unit,
    ) {
        val code = res.code
        if (code in NATIVE_ERROR_HTTP_CODES) {
            // CT-I04-4.2e: surface native negative 4-byte MTProto error to Telegram; no domain cooldown.
            stats?.increment("h2_native_http_$code")
            val nativeErr = encodeNegativeMtprotoError(-code)
            if (!closed.get() && !incoming.offer(nativeErr)) {
                stats?.increment("h2_reply_queue_overflows")
                streamError.compareAndSet(null, IOException("H2 media reply queue overflow"))
                closeChannel()
            }
            return
        }

        if (code in 300..399) {
            // CT-I04-4.2e: 3xx is terminal with redirects disabled; invalidate cache and fail channel.
            stats?.increment("h2_redirect_rejected")
            if (!closed.get()) {
                verifiedApiUrls.remove(cacheKey)
                streamError.compareAndSet(null, IOException("CF /api unexpected redirect HTTP $code"))
                closeChannel()
            }
            return
        }

        if (!res.isSuccessful) {
            if (!closed.get()) {
                verifiedApiUrls.remove(cacheKey)
                onRouteFailure?.invoke(dcIdx, normalizedDomain)
                streamError.compareAndSet(null, IOException("CF /api HTTP $code"))
                closeChannel()
            }
            return
        }

        // CT-I04-4.2f: count HTTP/1.1 downgrades without rejecting the device-proven http:// path.
        if (res.protocol != Protocol.HTTP_2) {
            stats?.increment("h2_downgraded_replies")
        }

        val contentType = res.header("Content-Type")?.lowercase()
        if (contentType != null && contentType.contains("text/html")) {
            stats?.increment("h2_html_rejected")
            if (!closed.get()) {
                verifiedApiUrls.remove(cacheKey)
                onRouteFailure?.invoke(dcIdx, normalizedDomain)
                streamError.compareAndSet(null, IOException("CF /api returned HTML instead of MTProto"))
                closeChannel()
            }
            return
        }

        val declaredLength = res.body?.contentLength() ?: -1L
        if (declaredLength > MAX_PACKET_BYTES) {
            stats?.increment("h2_oversize_rejected")
            if (!closed.get()) {
                verifiedApiUrls.remove(cacheKey)
                // Upstream cools the domain on BufferError (cf_h2.py:747-748 + :799-801): an edge
                // that declares an oversized body is not speaking MTProto.
                onRouteFailure?.invoke(dcIdx, normalizedDomain)
                streamError.compareAndSet(null, IOException("CF /api Content-Length exceeds $MAX_PACKET_BYTES: $declaredLength"))
                closeChannel()
            }
            return
        }

        val bodyBytes = readBoundedBody(res)
        if (bodyBytes.isEmpty()) return

        if (bodyBytes.size % 4 != 0) {
            stats?.increment("h2_misaligned_rejected")
            if (!closed.get()) {
                verifiedApiUrls.remove(cacheKey)
                // Upstream cools the domain on this ValueError (cf_h2.py:767-768 + :799-801).
                onRouteFailure?.invoke(dcIdx, normalizedDomain)
                streamError.compareAndSet(null, IOException("CF /api misaligned MTProto reply: ${bodyBytes.size}"))
                closeChannel()
            }
            return
        }

        if (bodyBytes.size == 4) {
            val mtprotoCode = ByteBuffer.wrap(bodyBytes).order(ByteOrder.LITTLE_ENDIAN).int
            if (mtprotoCode < 0) {
                stats?.increment("h2_mtproto_transport_error")
                if (!closed.get()) {
                    streamError.compareAndSet(null, IOException("MTProto transport error $mtprotoCode"))
                    closeChannel()
                }
                return
            }
        }

        if (!closed.get()) {
            if (!incoming.offer(bodyBytes)) {
                stats?.increment("h2_reply_queue_overflows")
                streamError.compareAndSet(null, IOException("H2 media reply queue overflow"))
                closeChannel()
            }
        }
    }

    @Throws(IOException::class)
    private fun readBoundedBody(res: Response): ByteArray {
        val body = res.body ?: return ByteArray(0)
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_PACKET_BYTES) {
                stats?.increment("h2_oversize_rejected")
                throw IOException("CF /api body exceeded $MAX_PACKET_BYTES bytes")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @Throws(IOException::class)
    private fun resolveAndPreflight(absDc: Int, normalizedDomain: String): PreflightOutcome {
        val attempts = mutableListOf<TgTransportAttempt>()
        val firstSecure = schemePreference.prefersTls()
        val firstUrl = buildApiUrl(absDc, normalizedDomain, firstSecure)
        val first = preflightAttempt(firstUrl, firstSecure)
        val firstReply = first.reply
        attempts += first.attempt
        if (isPreflightAccepted(firstReply)) {
            return PreflightOutcome(VerifiedEndpoint(firstUrl, firstSecure), attempts)
        }

        // Only try the opposite scheme on TLS/route failure or 3xx scheme mismatch;
        // answered 4xx/5xx (e.g. 520) already proved the edge was reached on this scheme.
        val shouldTryOpposite = firstReply is TgApiReply.TransportFailure ||
            (firstReply is TgApiReply.HttpStatus && firstReply.code in 300..399)
        if (!shouldTryOpposite) {
            val statusCode = (firstReply as? TgApiReply.HttpStatus)?.code
            throw TgDialFailure(
                message = "CF /api preflight HTTP $statusCode",
                attemptStage = first.attempt.stage,
                attemptRoute = first.attempt.route,
                subAttempts = attempts,
            )
        }

        val secondSecure = !firstSecure
        val secondUrl = buildApiUrl(absDc, normalizedDomain, secondSecure)
        val second = preflightAttempt(secondUrl, secondSecure)
        val secondReply = second.reply
        attempts += second.attempt
        if (isPreflightAccepted(secondReply)) {
            if (firstReply is TgApiReply.TransportFailure) {
                schemePreference.onTransportFailure(failedSecure = firstSecure, tlsClass = firstReply.tlsClass)
            }
            return PreflightOutcome(VerifiedEndpoint(secondUrl, secondSecure), attempts)
        }
        val err = when (secondReply) {
            is TgApiReply.HttpStatus -> "CF /api preflight HTTP ${secondReply.code}"
            is TgApiReply.TransportFailure -> secondReply.cause.message ?: "CF /api preflight failed"
            is TgApiReply.Ok -> "CF /api preflight unexpected"
        }
        throw TgDialFailure(
            message = err,
            attemptStage = second.attempt.stage,
            attemptRoute = second.attempt.route,
            subAttempts = attempts,
        )
    }

    /**
     * One preflight dial with its stage/elapsed/route recorded (CT-I04-6.1).
     *
     * The stage comes from a real OkHttp `EventListener`: unlike WebSocket calls, `newCall` keeps
     * the listener installed on the derived client, so DNS / TCP / TLS / response-header stages
     * are observed instead of guessed.
     */
    private fun preflightAttempt(url: String, secure: Boolean): PreflightAttempt {
        val tracker = TgHttpStageTracker()
        val startedNs = System.nanoTime()
        val reply = preflightReply(url, tracker)
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        val failure = (reply as? TgApiReply.TransportFailure)?.cause
        val stage = tracker.stage().takeIf { it != TgAttemptStage.UNKNOWN }
            ?: if (failure != null && failure.isDnsResolutionFailure()) TgAttemptStage.DNS else TgAttemptStage.UNKNOWN
        val attempt = TgTransportAttempt(
            kind = TgTransportKind.H2_MEDIA,
            succeeded = isPreflightAccepted(reply),
            error = failure?.let { it.message ?: it.javaClass.simpleName }
                ?: (reply as? TgApiReply.HttpStatus)?.takeUnless { isPreflightAccepted(it) }?.let { "CF /api preflight HTTP ${it.code}" },
            elapsedMs = elapsedMs,
            stage = stage,
            route = if (secure) TgRouteClass.CF_TLS else TgRouteClass.CF_PLAIN,
        )
        return PreflightAttempt(reply, attempt)
    }

    internal fun preflightReply(url: String, stageTracker: EventListener? = null): TgApiReply {
        val probe = Request.Builder()
            .url(url)
            .head()
            .build()
        val builder = client.newBuilder()
            .callTimeout(PREFLIGHT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PREFLIGHT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        if (stageTracker != null) {
            builder.eventListener(stageTracker)
        }
        return try {
            builder.build()
                .newCall(probe)
                .execute()
                .use { response ->
                    TgApiReply.HttpStatus(
                        code = response.code,
                        contentType = response.header("Content-Type"),
                    )
                }
        } catch (ioe: IOException) {
            // CT-I04-4.3c: only a TLS/route-class failure may flip the shared scheme preference.
            // A DNS failure cannot be fixed by switching scheme (see isDnsResolutionFailure).
            TgApiReply.TransportFailure(cause = ioe, tlsClass = !ioe.isDnsResolutionFailure())
        }
    }

    companion object {
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private val NATIVE_ERROR_HTTP_CODES = setOf(403, 404, 429, 444)
        const val MAX_IN_FLIGHT_PER_CHANNEL = 8
        const val MAX_QUEUE_REPLIES = 64
        const val MAX_PACKET_BYTES = 4 * 1024 * 1024
        /**
         * Parity with upstream `REQUEST_TIMEOUT=65s`, and deliberately NOT lowered by CZ-32: a full slot
         * table blocking the client->upstream pump is real backpressure, and the rc6 run showed the table
         * saturate once in 213 sessions (`LOCAL_CAPACITY`). Lowering it on suspicion would trade a proven
         * flow-control bound for an unproven one - revisit only if a journal shows a `dur~65s` stall.
         */
        const val DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS = 65_000L
        const val DEFAULT_FIRST_BYTE_TIMEOUT_MS = 6_000L

        /** One daemon thread for every channel's POST watchdog; cancelled work costs no thread. */
        private val WATCHDOG: java.util.concurrent.ScheduledExecutorService =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "tg-h2-ttfb").apply { isDaemon = true }
            }
        const val PREFLIGHT_TIMEOUT_MS = 4_000L
        private val EOF_MARKER = ByteArray(0)

        fun isPreflightAccepted(reply: TgApiReply): Boolean = when (reply) {
            is TgApiReply.Ok -> true
            is TgApiReply.HttpStatus -> reply.code in 200..299 || reply.code == 405 || reply.code == 501
            is TgApiReply.TransportFailure -> false
        }

        fun encodeNegativeMtprotoError(negativeCode: Int): ByteArray =
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(negativeCode).array()

        fun buildApiUrl(absDc: Int, domain: String, secure: Boolean = true): String {
            val scheme = if (secure) "https" else "http"
            return "$scheme://kws$absDc.${domain.trim().lowercase()}/api"
        }
    }
}
