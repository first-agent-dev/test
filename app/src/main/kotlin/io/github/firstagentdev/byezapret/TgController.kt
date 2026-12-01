package io.github.firstagentdev.byezapret

enum class TgUiPhase {
    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED,
}

data class TgUiState(
    val phase: TgUiPhase = TgUiPhase.STOPPED,
    val port: Int = TgRelayConfig.DEFAULT_PORT,
    val error: String? = null,
    val handoffNotice: String = "",
)

/**
 * Headless, JVM-testable state coordinator for the independent Telegram MTProto contour
 * (INV1 / INV6 / INV7 / CT-I04-1.3). Completely decoupled from DPI state.
 */
class TgController(
    initialState: TgUiState = TgUiState(),
) {
    private val listeners = LinkedHashSet<(TgUiState) -> Unit>()

    var state: TgUiState = initialState
        private set

    var generation: Int = 0
        private set

    fun attachListener(listener: (TgUiState) -> Unit) {
        listeners.add(listener)
        listener(state)
    }

    fun detachListener(listener: (TgUiState) -> Unit) {
        listeners.remove(listener)
    }

    fun beginStart(port: Int = TgRelayConfig.DEFAULT_PORT): Int {
        val gen = ++generation
        if (state.phase == TgUiPhase.STOPPING) return gen
        updateState(state.copy(phase = TgUiPhase.STARTING, port = port, error = null))
        return gen
    }

    fun beginStop(): Int {
        val gen = ++generation
        updateState(state.copy(phase = TgUiPhase.STOPPING, error = null))
        return gen
    }

    /**
     * Reconciles UI state with actual in-process service liveness on Activity resume/create (INV7).
     */
    fun syncWithServiceActive(isServiceActive: Boolean, port: Int = state.port) {
        if (isServiceActive && state.phase != TgUiPhase.RUNNING && state.phase != TgUiPhase.STOPPING) {
            updateState(state.copy(phase = TgUiPhase.RUNNING, port = port, error = null))
        } else if (!isServiceActive && state.phase == TgUiPhase.RUNNING) {
            updateState(state.copy(phase = TgUiPhase.STOPPED, port = port, error = null))
        }
    }

    fun onServiceState(
        phase: TgUiPhase,
        port: Int = state.port,
        error: String? = null,
        callbackGeneration: Int? = null,
    ): Boolean {
        if (callbackGeneration != null && callbackGeneration != generation) return false
        if (state.phase == TgUiPhase.STOPPING &&
            (phase == TgUiPhase.STARTING || phase == TgUiPhase.RUNNING)
        ) {
            return false
        }
        updateState(state.copy(phase = phase, port = port, error = error))
        return true
    }

    fun onHandoffNotice(notice: String) {
        updateState(state.copy(handoffNotice = notice))
    }

    private fun updateState(newState: TgUiState) {
        if (newState == state) return
        state = newState
        for (listener in listeners.toList()) {
            listener(newState)
        }
    }
}

object TgControllerHolder {
    val controller: TgController = TgController()
}
