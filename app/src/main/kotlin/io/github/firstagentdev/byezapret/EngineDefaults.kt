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

    const val DEFAULT_LISTENER_PORT = 1080

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralArguments(): List<String> = listOf(
        "--ip", "127.0.0.1",
        "--port", DEFAULT_LISTENER_PORT.toString(),
    )
}
