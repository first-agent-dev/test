package io.github.firstagentdev.byezapret

/**
 * Pure process-scoped container (CT-I05-2.4): the single creation point for the
 * [EngineOrchestrator]. Initialization is guarded by process name — the factory is
 * only installed in the main process (`:engine`/`:validator` never build the graph),
 * and the orchestrator itself is a lazy single instance with constructor-injected
 * dependencies. No Android types on the tested paths.
 *
 * `ByeZapretApplication` is a thin shell over [install]; the production graph
 * (real ports over ByedpiEngineClient/SharedPreferences/VpnModeService) is installed
 * in STEP-I05-2.2.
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
