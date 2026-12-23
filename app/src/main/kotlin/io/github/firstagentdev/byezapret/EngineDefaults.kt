package io.github.firstagentdev.byezapret

/**
 * Pure engine runtime defaults (INV5 neutral no-desync profile). Kept free of
 * Android types so UI-state DTOs and JVM tests never pull the engine client.
 */
object EngineDefaults {
    /**
     * The listener bind address as an IPv4 literal. Anything probing the engine
     * MUST use this literal (never InetAddress.getLoopbackAddress(), which can
     * resolve to ::1 while byedpi binds 127.0.0.1 — WS-R-ADV-8).
     */
    const val LISTENER_HOST: String = "127.0.0.1"

    /**
     * The public local port: HEV, probes and proxy apps know only it. The relay owns it (INV9),
     * the engine itself listens behind the relay on a free port chosen at start.
     */
    const val DEFAULT_LISTENER_PORT = 1080

    /** The same engine arguments with the engine moved to [port]. */
    fun behindRelay(arguments: List<String>, port: Int): List<String> {
        val value = arguments.indexOf("--port") + 1
        require(value in 1 until arguments.size) { "engine arguments have no --port" }
        return arguments.toMutableList().apply { this[value] = port.toString() }
    }

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralArguments(): List<String> = listOf(
        "--ip", "127.0.0.1",
        "--port", DEFAULT_LISTENER_PORT.toString(),
    )
}
