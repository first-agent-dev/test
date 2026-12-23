package io.github.firstagentdev.byezapret

/**
 * Pure result-code registry for the engine and VPN lifecycle callbacks (INV7).
 * Kept free of Android types so the orchestrator and its JVM tests never pull
 * Service classes into their compile closure; the services alias these values.
 */
object EngineResults {
    const val ENGINE_READY = 1
    const val ENGINE_FAILED = 2
    const val ENGINE_STOPPED = 3
    const val ENGINE_STARTING = 4
    const val ENGINE_STOPPING = 5

    /** The engine goes on with the strategy it had. Carries the dispatch id of the refused one. */
    const val ENGINE_SWITCH_REFUSED = 6

    const val VPN_READY = 20
    const val VPN_STOPPED = 21
    const val VPN_FAILED = 22
    const val VPN_STARTING = 23
    const val VPN_STOPPING = 24
}
