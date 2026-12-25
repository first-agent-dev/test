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

    /** CT-I04-8.1 (INV6, CZ-04): a start issued while STOPPING — resume-sync may then trust the live service over the stale STOPPING phase. */
    private var restartRequested: Boolean = false

    fun attachListener(listener: (TgUiState) -> Unit) {
        listeners.add(listener)
        listener(state)
    }

    fun detachListener(listener: (TgUiState) -> Unit) {
        listeners.remove(listener)
    }

    fun beginStart(port: Int = TgRelayConfig.DEFAULT_PORT): Int {
        val gen = ++generation
        if (state.phase == TgUiPhase.STOPPING) {
            // CT-I04-8.1 (CZ-04): stay STOPPING until the service answers, but remember the restart
            // so its READY (and a resume-sync against the live service) is not dropped as stale.
            restartRequested = true
            return gen
        }
        updateState(state.copy(phase = TgUiPhase.STARTING, port = port, error = null))
        return gen
    }

    fun beginStop(): Int {
        val gen = ++generation
        restartRequested = false
        updateState(state.copy(phase = TgUiPhase.STOPPING, error = null))
        return gen
    }

    /**
     * Reconciles UI state with actual in-process service liveness on Activity resume/create (INV7).
     */
    fun syncWithServiceActive(isServiceActive: Boolean, port: Int = state.port) {
        // CT-I04-8.1 (CZ-04): STOPPING is trusted only while no restart follows it; once the owner
        // pressed Start again, a live service on resume is the truth and the stale STOPPING lifts.
        if (isServiceActive && state.phase != TgUiPhase.RUNNING &&
            (state.phase != TgUiPhase.STOPPING || restartRequested)
        ) {
            restartRequested = false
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
        // CT-I04-8.1 (CZ-04): STARTING/RUNNING out of STOPPING is stale only when it does not carry
        // the current generation. A callback tagged with the generation of the start issued after
        // the stop began is the live service answering — dropping it wedged the UI in STOPPING.
        if (state.phase == TgUiPhase.STOPPING &&
            (phase == TgUiPhase.STARTING || phase == TgUiPhase.RUNNING) &&
            callbackGeneration != generation
        ) {
            return false
        }
        if (phase == TgUiPhase.RUNNING || phase == TgUiPhase.STOPPED) restartRequested = false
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
