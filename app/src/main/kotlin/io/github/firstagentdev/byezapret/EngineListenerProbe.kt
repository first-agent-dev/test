package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * TCP reachability preflight for the engine SOCKS listener (WS-R L3 engine-arm
 * honesty; calibration lesson 2026-12-22: two device batches were silently
 * void — every via-engine attempt failed in 2-11 ms because the listener
 * refused connections — and the reports did not say so loudly).
 *
 * Display-only: never starts, stops or reconfigures the engine (INV5). A dead
 * listener aborts a STRATEGY run before any attempt and banners a
 * NEUTRAL_FLAG calibration run.
 */
internal object EngineListenerProbe {

    fun reachable(
        host: InetAddress = InetAddress.getByName(EngineDefaults.LISTENER_HOST),
        port: Int = EngineDefaults.DEFAULT_LISTENER_PORT,
        timeoutMs: Int = 750,
    ): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: IOException) {
        false
    }
}
