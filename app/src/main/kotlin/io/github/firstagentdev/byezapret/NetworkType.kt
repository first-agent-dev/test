package io.github.firstagentdev.byezapret

/**
 * CT-I05-3.1 profile network classification: a pure function over transport
 * lists, JVM-tested. While a VPN is active the caller classifies by the
 * *underlying* transports (the VPN transport itself never classifies); an
 * empty/unknown list falls back to [OTHER].
 */
internal enum class NetworkType {
    WIFI,
    CELLULAR,
    OTHER;

    companion object {
        /** Pure transport-list classification: wifi wins, else cellular, else [OTHER]. */
        fun classify(transports: List<String>): NetworkType = when {
            transports.isEmpty() -> OTHER
            "cellular" in transports -> CELLULAR
            "wifi" in transports -> WIFI
            else -> OTHER
        }
    }
}
