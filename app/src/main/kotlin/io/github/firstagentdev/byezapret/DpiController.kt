package io.github.firstagentdev.byezapret

enum class ProxyUiPhase {
    UNKNOWN,
    STOPPED,
    VALIDATING,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

enum class VpnUiPhase {
    UNKNOWN,
    STOPPED,
    CONSENT_PENDING,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

enum class CandidateUiPhase {
    IDLE,
    PREPARING_STOP,
    TESTING,
    RECOVERING_STOP,
    RECOVERING_START,
    RECOVERY_FAILED,
}

data class DpiUiState(
    val proxyPhase: ProxyUiPhase = ProxyUiPhase.UNKNOWN,
    val proxyError: String? = null,
    val vpnPhase: VpnUiPhase = VpnUiPhase.UNKNOWN,
    val vpnError: String? = null,
    val candidatePhase: CandidateUiPhase = CandidateUiPhase.IDLE,
    val candidateStatus: String = "",
    val activeStrategyLabel: String = "",
    val activeArguments: List<String> = emptyList(),
    val activeArgumentsValidated: Boolean = false,
    val validationError: String = "",
) {
    val canStartCandidate: Boolean
        get() = candidatePhase == CandidateUiPhase.IDLE &&
            proxyPhase != ProxyUiPhase.UNKNOWN &&
            proxyPhase != ProxyUiPhase.VALIDATING &&
            proxyPhase != ProxyUiPhase.STOPPING

    val canReportCandidate: Boolean
        get() = candidatePhase == CandidateUiPhase.TESTING
}

/**
 * Headless, JVM-testable state coordinator for Proxy, VPN, and Candidate lifecycles
 * (ARCH-1 / CT-I03-R2.3 / INV7). Outlives Activity recreation via [DpiControllerHolder].
 */
class DpiController(
    initialState: DpiUiState = DpiUiState(),
) {
    private val listeners = LinkedHashSet<(DpiUiState) -> Unit>()

    var state: DpiUiState = initialState
        private set

    var startGeneration: Int = 0
        private set

    var presetValidationGeneration: Int = 0
        private set

    var engineStatusQueryId: Int = 0
        private set

    var vpnStatusQueryId: Int = 0
        private set

    fun attachListener(listener: (DpiUiState) -> Unit) {
        listeners.add(listener)
        listener(state)
    }

    fun detachListener(listener: (DpiUiState) -> Unit) {
        listeners.remove(listener)
    }

    fun nextEngineStatusQueryId(): Int = ++engineStatusQueryId

    fun nextVpnStatusQueryId(): Int = ++vpnStatusQueryId

    fun nextPresetValidationGeneration(): Int = ++presetValidationGeneration

    fun isCurrentPresetValidation(generation: Int): Boolean = generation == presetValidationGeneration

    fun beginProxyStart(): Int {
        val generation = ++startGeneration
        if (state.proxyPhase == ProxyUiPhase.STOPPING) return generation
        updateState(state.copy(proxyPhase = ProxyUiPhase.VALIDATING, proxyError = null))
        return generation
    }

    fun onProxyValidationResult(generation: Int, accepted: Boolean, error: String? = null): Boolean {
        if (generation != startGeneration) return false
        if (state.proxyPhase == ProxyUiPhase.STOPPING || state.proxyPhase == ProxyUiPhase.STOPPED) {
            return false
        }
        if (accepted) {
            updateState(state.copy(proxyPhase = ProxyUiPhase.STARTING, proxyError = null))
        } else {
            updateState(
                state.copy(
                    proxyPhase = ProxyUiPhase.FAILED,
                    proxyError = error ?: "Ошибка валидации стратегии",
                ),
            )
        }
        return true
    }

    fun beginProxyStop() {
        startGeneration++
        engineStatusQueryId++
        updateState(state.copy(proxyPhase = ProxyUiPhase.STOPPING, proxyError = null))
    }

    fun onProxyStatusUpdate(phase: ProxyUiPhase, error: String? = null, queryId: Int? = null): Boolean {
        if (queryId != null && queryId != engineStatusQueryId) return false
        // Never let a stale STARTING/RUNNING overwrite an active STOPPING transition.
        if (state.proxyPhase == ProxyUiPhase.STOPPING &&
            (phase == ProxyUiPhase.STARTING || phase == ProxyUiPhase.RUNNING)
        ) {
            return false
        }
        updateState(state.copy(proxyPhase = phase, proxyError = error))
        return true
    }

    fun onVpnStatusUpdate(phase: VpnUiPhase, error: String? = null, queryId: Int? = null): Boolean {
        if (queryId != null && queryId != vpnStatusQueryId) return false
        if (state.vpnPhase == VpnUiPhase.STOPPING &&
            (phase == VpnUiPhase.STARTING || phase == VpnUiPhase.RUNNING)
        ) {
            return false
        }
        updateState(state.copy(vpnPhase = phase, vpnError = error))
        return true
    }

    fun beginCandidateTest(status: String = "Подготовка кандидата..."): Boolean {
        if (!state.canStartCandidate) return false
        updateState(state.copy(candidatePhase = CandidateUiPhase.PREPARING_STOP, candidateStatus = status))
        return true
    }

    fun onCandidatePhaseChanged(phase: CandidateUiPhase, status: String) {
        updateState(state.copy(candidatePhase = phase, candidateStatus = status))
    }

    fun onPresetLoaded(
        label: String,
        arguments: List<String>,
        validated: Boolean,
        warning: String = "",
    ) {
        updateState(
            state.copy(
                activeStrategyLabel = label,
                activeArguments = arguments,
                activeArgumentsValidated = validated,
                validationError = warning,
            ),
        )
    }

    private fun updateState(newState: DpiUiState) {
        if (newState == state) return
        state = newState
        for (listener in listeners.toList()) {
            listener(newState)
        }
    }
}

object DpiControllerHolder {
    val controller: DpiController = DpiController()
}
