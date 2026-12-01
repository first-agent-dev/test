package io.github.firstagentdev.byezapret

enum class VpnUpstreamHealthAction {
    HEALTHY,
    TRANSIENT_FAILURE,
    UPSTREAM_LOST,
}

/**
 * Pure JVM-testable tracker for detecting loss of the local ByeDPI SOCKS5 upstream
 * while VpnModeService is active (INV7 / CT-I03-R2.2).
 */
class VpnUpstreamHealthTracker(
    private val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
) {
    init {
        require(maxConsecutiveFailures >= 1) { "maxConsecutiveFailures must be >= 1" }
    }

    private var consecutiveFailures: Int = 0

    fun recordProbe(reachable: Boolean): VpnUpstreamHealthAction {
        if (reachable) {
            consecutiveFailures = 0
            return VpnUpstreamHealthAction.HEALTHY
        }
        consecutiveFailures++
        return if (consecutiveFailures >= maxConsecutiveFailures) {
            VpnUpstreamHealthAction.UPSTREAM_LOST
        } else {
            VpnUpstreamHealthAction.TRANSIENT_FAILURE
        }
    }

    fun reset() {
        consecutiveFailures = 0
    }

    companion object {
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES: Int = 2
    }
}
