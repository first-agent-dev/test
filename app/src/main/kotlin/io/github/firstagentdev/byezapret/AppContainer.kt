package io.github.firstagentdev.byezapret

/**
 * Pure process-scoped container (CT-I05-2.4): the single creation point for the
 * [EngineOrchestrator]. Initialization is guarded by process name — the factory is
 * only installed in the main process (`:engine`/`:validator` never build the graph),
 * and the orchestrator itself is a lazy single instance with constructor-injected
 * dependencies. No Android types on the tested paths.
 *
 * `ByeZapretApplication` installs the production graph (real ports over
 * ByedpiEngineClient/SharedPreferences/VpnModeService).
 */
object AppContainer {
    private var factory: (() -> EngineOrchestrator)? = null
    private var instance: EngineOrchestrator? = null

    /** Returns false (and stores nothing) outside the main process. */
    fun install(
        processName: String,
        expectedMainProcess: String,
        orchestratorFactory: () -> EngineOrchestrator,
    ): Boolean {
        if (processName != expectedMainProcess) return false
        factory = orchestratorFactory
        return true
    }

    /** Lazy single instance; null until [install] ran in the main process. */
    val orchestrator: EngineOrchestrator?
        get() {
            instance?.let { return it }
            val create = factory ?: return null
            return create().also { instance = it }
        }

    /** Test seam: clears factory + instance between JVM tests. */
    fun reset() {
        factory = null
        instance = null
    }
}

// ---------- Shared persisted-config keys (STEP-I05-2.2) ----------
// MainActivity's VPN flow and the app-scoped ports in ByeZapretApplication read and
// write the same "byedpi.configuration" preferences; these names are the single
// declaration (they used to live in MainActivity's private companion).

internal const val CONFIG_PREFS = "byedpi.configuration"

/**
 * CZ-33: the TG relay config JSON lives under this key. MainActivity keeps its own private copy, so the
 * diagnostics screen needs this shared name to read the CF domains without widening MainActivity's API.
 */
internal const val TG_CONFIG_JSON_KEY = "tg_relay_config_json"
internal const val KEY_RUNTIME_ARGUMENTS_JSON = "runtime_arguments_json"
internal const val KEY_PROXY_STOP_CASCADE_PENDING = "proxy_stop_cascade_pending"
internal const val KEY_PROXY_STOP_ENGINE_PHASE = "proxy_stop_cascade_engine_phase"
internal const val KEY_VPN_START_BLOCKED_BY_STOP = "vpn_start_blocked_by_stop"

