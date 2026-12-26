package io.github.firstagentdev.byezapret

/**
 * CZ-28 (партия 4, замер 2026-12-26): `UPSTREAM_ERROR` was one class for every way a session can die
 * after the handshake, so a 71-second media wall could have been a CF rate limit, a reset, a read
 * timeout or an HTML answer - and nobody could tell which.
 *
 * The classification reads the *already censored* error text that the session itself produced, so it
 * never sees a secret or a domain. It is deliberately a class of texts we write, not a guess about the
 * network: an unknown text stays [OTHER] instead of being asserted into a familiar bucket.
 */
enum class TgSessionFault {
    /** CF answered with an HTTP status we do not accept (`CF /api HTTP 4xx/5xx`). */
    HTTP_STATUS,

    /** The edge answered HTML instead of MTProto - a fronting domain that is being intercepted. */
    HTML_REPLY,

    /** The edge declared a body bigger than an MTProto packet. */
    OVERSIZE_REPLY,

    /** A 3xx with redirects disabled. */
    REDIRECT,

    /** Our own in-flight slot admission timed out (local capacity, not the network). */
    LOCAL_CAPACITY,

    /** Read/write timed out: the request went out and no reply came back in time. */
    TIMEOUT,

    /** Socket reset / broken pipe / closed under us. */
    RESET,

    /** Anything this build cannot name - kept honest instead of being folded into a neighbour. */
    OTHER,
    ;

    companion object {
        /** Classify a censored error text; `null` means the session ended cleanly. */
        fun classify(error: String?): TgSessionFault? {
            if (error.isNullOrBlank()) return null
            val text = error.lowercase()
            return when {
                text.contains("h2 media slot") || text.contains("slot timeout") -> LOCAL_CAPACITY
                text.contains("http") && text.contains("/api") -> HTTP_STATUS
                text.contains("instead of mtproto") || text.contains("text/html") -> HTML_REPLY
                text.contains("oversize") || text.contains("too big") -> OVERSIZE_REPLY
                text.contains("redirect") -> REDIRECT
                text.contains("timeout") || text.contains("timed out") -> TIMEOUT
                text.contains("reset") || text.contains("broken pipe") || text.contains("closed") -> RESET
                else -> OTHER
            }
        }
    }
}
