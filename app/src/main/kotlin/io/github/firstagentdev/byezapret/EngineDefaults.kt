package io.github.firstagentdev.byezapret

/** Start arguments of one strategy, divided. Every fallback group repeats the same [hosts], so they are one set. */
internal class EngineLine(val arguments: List<String>, val hosts: Set<String>) {
    /** The native side takes no more. The list of sites does not count: it stays in the relay. */
    val fits: Boolean get() = arguments.size <= MAX_ARGUMENTS && arguments.sumOf(String::length) <= MAX_CHARS

    private companion object {
        const val MAX_ARGUMENTS = 128
        const val MAX_CHARS = 4096
    }
}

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

    /** The relay chooses the sites and the ports, the engine gets the rest of the start arguments (CT-I07-2.4). */
    internal fun lineOf(arguments: List<String>): EngineLine {
        val engine = ArrayList<String>()
        val hosts = LinkedHashSet<String>()
        val rest = arguments.iterator()
        while (rest.hasNext()) {
            when (val argument = rest.next()) {
                "--port" -> rest.next()
                "--hosts" -> hosts += rest.next().removePrefix(":").split('\n').filter(String::isNotEmpty)
                else -> engine += argument
            }
        }
        return EngineLine(engine, hosts)
    }

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralArguments(): List<String> = listOf(
        "--ip", "127.0.0.1",
        "--port", DEFAULT_LISTENER_PORT.toString(),
    )
}
