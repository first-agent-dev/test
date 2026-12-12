package io.github.firstagentdev.byezapret

enum class VpnUpstreamHealthAction {
    HEALTHY,
    TRANSIENT_FAILURE,
    UPSTREAM_LOST,
    DISCARDED,
}

/**
 * Pure JVM-testable tracker for detecting loss of the local ByeDPI SOCKS5 upstream
 * while VpnModeService is active (INV7 / CT-I03-R2.2), extended with the
 * gap-epoch guard window of CT-I05-3.2.
 *
 * The window ([beginExpectedGap]/[closeExpectedGap]) exists for expected
 * listener gaps (strategy switch, cancellation, rollback): while it is open
 * the monitor's miss counter cannot reach [VpnUpstreamHealthAction.UPSTREAM_LOST],
 * so a designed gap can never false-stop the VPN. Probes are stamped with the
 * epoch observed when they STARTED; [recordProbe] discards any result whose
 * epoch is stale (started before a later begin/close), so results that raced
 * across a window boundary never count in either direction. The window is
 * closed by cancel, SWITCH_GAP_TIMEOUT_MS (VpnModeService wiring), process
 * death and rollback — a close with a foreign opId is ignored so a stale
 * cancel cannot close a newer window. The tracker itself is pure; the
 * 12-second timeout timer lives in VpnModeService.
 */
class VpnUpstreamHealthTracker(
    private val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
) {
    init {
        require(maxConsecutiveFailures >= 1) { "maxConsecutiveFailures must be >= 1" }
    }

    private var consecutiveFailures: Int = 0

    /** Monotonic gap epoch; incremented on every begin/close. */
    val currentEpoch: Int get() = gapEpoch

    val expectedGapOpen: Boolean get() = windowOpen

    private var gapEpoch: Int = 0
    private var windowOpen: Boolean = false
    private var windowOpId: String? = null

    /** Opens (or supersedes) the expected-gap window; returns the new epoch to stamp probes with. */
    fun beginExpectedGap(opId: String): Int {
        gapEpoch += 1
        windowOpen = true
        windowOpId = opId
        return gapEpoch
    }

    /** Closes the window opened by [opId]; foreign/stale opIds are ignored. */
    fun closeExpectedGap(opId: String) {
        if (windowOpId != opId) return
        windowOpen = false
        windowOpId = null
        gapEpoch += 1
    }

    /**
     * [epochAtProbeStart] defaults to the CURRENT epoch for legacy synchronous
     * callers/tests; async probes must stamp the epoch observed when they
     * started so a result racing across a window boundary is discarded.
     */
    fun recordProbe(
        reachable: Boolean,
        epochAtProbeStart: Int = currentEpoch,
    ): VpnUpstreamHealthAction {
        if (epochAtProbeStart != gapEpoch) return VpnUpstreamHealthAction.DISCARDED
        if (reachable) {
            consecutiveFailures = 0
            return VpnUpstreamHealthAction.HEALTHY
        }
        consecutiveFailures++
        return if (consecutiveFailures >= maxConsecutiveFailures && !windowOpen) {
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
