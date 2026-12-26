package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * CZ-33: an in-app probe of the CF `/api` edge, independent of the relay.
 *
 * The relay can only report what its own chain saw. The rc6 LTE run left one question open: the edge
 * accepted every media POST and answered none of them, while the *preflight* (a `HEAD`) kept
 * succeeding. Telling "the operator blackholes POST" apart from "our transport frames POST badly"
 * needs a request that does not go through our transport at all - that is this class.
 *
 * Three probes per domain, each with a deadline, each recording the time to the first response byte:
 * `tls_post`, `plain_post`, `tls_head`. `tls_head` is the control: it reproduces the preflight, so a
 * fast `tls_head` next to a silent `tls_post` is the blackhole signature, while both failing means the
 * route itself is down.
 */
class TgNetProbe(
    private val client: OkHttpClient = defaultClient(),
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    data class Result(
        val probe: String,
        val status: Int?,
        val ttfbMs: Long,
        val totalMs: Long,
        val error: String?,
    ) {
        fun toJson(): JSONObject {
            val json = JSONObject().put("probe", probe).put("ttfb", ttfbMs).put("total", totalMs)
            status?.let { json.put("status", it) }
            error?.let { json.put("err", it.take(120)) }
            return json
        }

        fun describe(): String {
            val head = if (status != null) "HTTP $status" else "нет ответа"
            val tail = error?.let { " · $it" } ?: ""
            return "$probe: $head, первый байт ${ttfbMs}мс, всего ${totalMs}мс$tail"
        }
    }

    fun probe(domain: String): List<Result> {
        val d = domain.trim().lowercase()
        if (d.isEmpty()) return emptyList()
        return listOf(
            attempt("tls_post", "https://$d/api", head = false),
            attempt("plain_post", "http://$d/api", head = false),
            attempt("tls_head", "https://$d/api", head = true),
        )
    }

    private fun attempt(probe: String, url: String, head: Boolean): Result {
        val firstByte = java.util.concurrent.atomic.AtomicLong(0L)
        val listener = object : okhttp3.EventListener() {
            override fun responseHeadersStart(call: okhttp3.Call) {
                if (firstByte.compareAndSet(0L, System.nanoTime())) Unit
            }
        }
        val builder = Request.Builder().url(url).header("Origin", "https://web.telegram.org")
        if (head) {
            builder.head()
        } else {
            builder.post(BODY.toRequestBody(OCTET_STREAM))
        }
        val callClient = client.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .eventListener(listener)
            .build()
        val startedNs = System.nanoTime()
        return try {
            // The status is the whole answer: reading the body would multiply the probe's cost and tell
            // us nothing new - a fast 4xx still proves the edge answers POST instead of blackholing it.
            callClient.newCall(builder.build()).execute().use { response ->
                val totalMs = (System.nanoTime() - startedNs) / 1_000_000L
                val ttfb = firstByte.get().takeIf { it > 0L }?.let { (it - startedNs) / 1_000_000L } ?: totalMs
                Result(probe, response.code, ttfb, totalMs, null)
            }
        } catch (ioe: IOException) {
            val totalMs = (System.nanoTime() - startedNs) / 1_000_000L
            val ttfb = firstByte.get().takeIf { it > 0L }?.let { (it - startedNs) / 1_000_000L } ?: -1L
            Result(probe, null, ttfb, totalMs, ioe.message ?: ioe.javaClass.simpleName)
        }
    }

    companion object {
        const val TIMEOUT_MS = 6_000L
        private const val BODY_BYTES = 64
        private val OCTET_STREAM = "application/octet-stream".toMediaType()
        private val BODY = ByteArray(BODY_BYTES) { 0x01 }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        /** A JSON array of [Result.toJson] objects, ready for [TgJournal.recordNetCheck]. */
        fun probesJson(results: List<Result>): String {
            val array = JSONArray()
            results.forEach { array.put(it.toJson()) }
            return array.toString()
        }
    }
}
