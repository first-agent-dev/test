package io.github.firstagentdev.byezapret

/**
 * Pure-Kotlin network generation tracker (ARCH-TG-1 / CT-I04-4.5a / E2E-07).
 *
 * Filters out VPN-transport callbacks (so DPI VPN start/stop never triggers a TG reset, INV6)
 * and unvalidated networks, ignores capability jitter on the same networkHandle, and debounces
 * bursts of network-switch events.
 */
sealed interface GenerationDecision {
    data object Ignore : GenerationDecision
    data object Debounce : GenerationDecision
    data class NewGeneration(val id: Long) : GenerationDecision
}

class TgNetworkGenerationTracker(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private var lastAcceptedMs: Long = Long.MIN_VALUE
    private var lastNetworkHandle: Long = NO_HANDLE
    private var generationCounter: Long = 0L

    @Synchronized
    fun onNetworkEvent(
        hasVpnTransport: Boolean,
        isValidated: Boolean,
        nowMs: Long,
        networkHandle: Long = NO_HANDLE,
    ): GenerationDecision {
        if (hasVpnTransport || !isValidated) {
            return GenerationDecision.Ignore
        }
        if (networkHandle != NO_HANDLE) {
            if (lastNetworkHandle == NO_HANDLE) {
                // Initial callback upon registration records the baseline network without resetting caches.
                lastNetworkHandle = networkHandle
                return GenerationDecision.Ignore
            }
            if (networkHandle == lastNetworkHandle) {
                // Signal/bandwidth jitter on the same active network must not reset caches.
                return GenerationDecision.Ignore
            }
        }
        if (lastAcceptedMs != Long.MIN_VALUE && (nowMs - lastAcceptedMs) < debounceMs) {
            // Record the handle even while debouncing. Otherwise later capability jitter on this
            // same network no longer matches lastNetworkHandle and triggers a spurious reset.
            if (networkHandle != NO_HANDLE) {
                lastNetworkHandle = networkHandle
            }
            return GenerationDecision.Debounce
        }
        lastAcceptedMs = nowMs
        if (networkHandle != NO_HANDLE) {
            lastNetworkHandle = networkHandle
        }
        generationCounter += 1L
        return GenerationDecision.NewGeneration(generationCounter)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 1_500L
        const val NO_HANDLE: Long = -1L
    }
}
