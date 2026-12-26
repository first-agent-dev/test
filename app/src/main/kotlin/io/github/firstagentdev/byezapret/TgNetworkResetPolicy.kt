package io.github.firstagentdev.byezapret

/**
 * CZ-35 (N2, decided by measurement): what a network-generation change is allowed to forget.
 *
 * The generation tracker fires on every validated/capability flap, and each event used to wipe the shared
 * TLS/plain preference and the DIRECT_WS parking. On the owner's LTE that meant paying the same lesson
 * again: TLS is cut and `KWS_MAIN` never opens, so the first dial after every flap burned 2.5 s (WS) or
 * 4 s (H2 TLS preflight) to learn it - rc8 showed `setup` 7 764 ms once and 4 198-4 230 ms four times
 * against a 220 ms median.
 *
 * A *different* network may genuinely revive a route (Wi-Fi, another operator), so the memory is kept
 * only while the network label is unchanged. That is a one-line policy instead of a growing 5/10/20
 * minute penalty: the data never showed a re-dial loop that such a window would fix - in the rc8 run
 * with H2 off, `route_dec` had no line at all.
 */
object TgNetworkResetPolicy {
    /** Anything unknown is not evidence: a fresh start must reset. */
    fun keepsRouteMemory(previousLabel: String?, newLabel: String?): Boolean =
        !previousLabel.isNullOrBlank() && previousLabel != UNKNOWN && previousLabel == newLabel

    const val UNKNOWN = "unknown"
}
