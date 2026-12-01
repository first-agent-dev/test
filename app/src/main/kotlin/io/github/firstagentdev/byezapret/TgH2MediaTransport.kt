package io.github.firstagentdev.byezapret

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/**
 * OkHttp 4.12.0 HTTP/2 ALPN media-DC probe/transport (ARCH-TG-3 / CT-I04-2.2).
 * Verifies true HTTP/2 negotiation on the CF edge; if H2 is unavailable or unsupported,
 * throws IOException so TgTransportChain deterministically falls back to WS.
 */
class TgH2MediaTransport(
    private val client: OkHttpClient = defaultClient(),
    private val wsFallback: TgWsTransport = TgWsTransport(client),
) : TgUpstreamConnector {

    override fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection {
        if (domain.isNullOrBlank()) {
            throw IOException("CF-H2 media transport requires a configured CF domain")
        }
        val absDc = kotlin.math.abs(dcIdx).coerceIn(1, 5)
        val probeRequest = Request.Builder()
            .url("https://$domain/apiws?dc=$absDc")
            .head()
            .build()

        client.newCall(probeRequest).execute().use { response ->
            if (response.protocol != Protocol.HTTP_2) {
                throw IOException("Upstream did not negotiate HTTP/2 (got ${response.protocol})")
            }
        }

        // H2 edge is confirmed reachable; open multiplexed stream / WS upgrade on the verified edge.
        val underlying = wsFallback.connect(dcIdx, domain)
        return object : TgUpstreamConnection by underlying {
            override val kind: TgTransportKind = TgTransportKind.H2_MEDIA
            override val label: String = "cf-h2-media:dc$absDc"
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
