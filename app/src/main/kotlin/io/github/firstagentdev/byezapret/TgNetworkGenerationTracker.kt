package io.github.firstagentdev.byezapret

/**
 * Pure-Kotlin network generation tracker (ARCH-TG-1 / CT-I04-4.5a / E2E-07).
 *
 * Filters out VPN-transport callbacks (so DPI VPN start/stop never triggers a TG reset, INV6)
 * and unvalidated networks, and debounces bursts of onCapabilitiesChanged events.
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
    private var generationCounter: Long = 0L

    @Synchronized
    fun onNetworkEvent(
        hasVpnTransport: Boolean,
        isValidated: Boolean,
        nowMs: Long,
    ): GenerationDecision {
        if (hasVpnTransport || !isValidated) {
            return GenerationDecision.Ignore
        }
        if (lastAcceptedMs != Long.MIN_VALUE && (nowMs - lastAcceptedMs) < debounceMs) {
            return GenerationDecision.Debounce
        }
        lastAcceptedMs = nowMs
        generationCounter += 1L
        return GenerationDecision.NewGeneration(generationCounter)
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS: Long = 1_500L
    }
}
