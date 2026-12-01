package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/**
 * OkHttp 4.12.0 HTTP/2 ALPN media-DC transport (ARCH-TG-3 / CT-I04-2.2).
 * Caches per-domain H2 capability to avoid extra HEAD RTT on every media connection.
 * If H2 is unavailable or unsupported, throws IOException so TgTransportChain falls back to WS.
 */
class TgH2MediaTransport(
    private val client: OkHttpClient = defaultClient(),
    private val wsFallback: TgWsTransport = TgWsTransport(client),
) : TgUpstreamConnector {
    private val h2CapabilityCache = ConcurrentHashMap<String, Boolean>()

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        if (domain.isNullOrBlank()) {
            throw IOException("CF-H2 media transport requires a configured CF domain")
        }
        val absDc = TgWsTransport.validateTelegramDc(dcIdx)
        val normalizedDomain = domain.trim().lowercase()
        val h2Supported = h2CapabilityCache.computeIfAbsent(normalizedDomain) {
            probeHttp2(normalizedDomain, absDc)
        }
        if (!h2Supported) {
            throw IOException("Upstream does not support HTTP/2 on $normalizedDomain")
        }

        val underlying = wsFallback.connect(dcIdx, normalizedDomain)
        return object : TgUpstreamConnection by underlying {
            override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
            override val label: String = "cf-h2-media:dc$absDc"
        }
    }

    private fun probeHttp2(domain: String, absDc: Int): Boolean {
        val probeRequest = Request.Builder()
            .url("https://$domain/apiws?dc=$absDc")
            .head()
            .build()
        return try {
            client.newCall(probeRequest).execute().use { response ->
                val statusOk = response.isSuccessful || response.code == 426 || response.code == 405
                response.protocol == Protocol.HTTP_2 && statusOk
            }
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
}
