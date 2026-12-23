package io.github.firstagentdev.byezapret

import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * TCP reachability preflight for the engine SOCKS listener (WS-R L3 engine-arm
 * honesty; calibration lesson 2026-12-22: two device batches were silently
 * void — every via-engine attempt failed in 2-11 ms because the listener
 * refused connections — and the reports did not say so loudly).
 *
 * WS-R-ADV-9 (owner correction 2026-12-22, «проблема в харнессе нашего теста»):
 * the old probe caption hardcoded "127.0.0.1:1080 refused" while the socket
 * could be dialing `InetAddress.getLoopbackAddress()` (possibly ::1) and any
 * IOException. [probe] now reports BOTH loopback endpoints with each side's
 * REAL outcome text (verbatim from the exception), decides on the engine's
 * bind literal 127.0.0.1, and [probeWithRetry] tolerates a listener that is
 * still binding at run start.
 *
 * Display-only: never starts, stops or reconfigures the engine (INV5). A dead
 * listener aborts a STRATEGY run before any attempt and banners a
 * NEUTRAL_FLAG calibration run.
 */
internal object EngineListenerProbe {

    /** Truthful preflight outcome: what was dialed and what really happened. */
    data class Result(
        val listenerOpen: Boolean,
        val detail: String,
    )

    fun probe(
        port: Int = EngineDefaults.DEFAULT_LISTENER_PORT,
        timeoutMs: Int = 750,
    ): Result {
        val v4 = attempt(InetAddress.getByName(EngineDefaults.LISTENER_HOST), port, timeoutMs)
        val v6 = attempt(InetAddress.getByName("::1"), port, timeoutMs)
        return Result(
            // The decision dial matches the engine's bind literal (byedpi binds
            // 127.0.0.1 — ByedpiEngineService); the ::1 attempt is diagnosis for
            // dual-stack mismatches and must stay visible in every report.
            listenerOpen = v4.ok,
            detail = "${EngineDefaults.LISTENER_HOST}:$port ${v4.status()}; [::1]:$port ${v6.status()}",
        )
    }

    /** [probe] with bounded retries: an engine still binding must not false-DEAD. */
    fun probeWithRetry(
        port: Int = EngineDefaults.DEFAULT_LISTENER_PORT,
        timeoutMs: Int = 750,
        attempts: Int = 4,
        gapMs: Long = 300,
    ): Result {
        var last = probe(port, timeoutMs)
        repeat(attempts - 1) {
            if (last.listenerOpen) return last
            Thread.sleep(gapMs)
            last = probe(port, timeoutMs)
        }
        return last
    }

    fun reachable(
        host: InetAddress = InetAddress.getByName(EngineDefaults.LISTENER_HOST),
        port: Int = EngineDefaults.DEFAULT_LISTENER_PORT,
        timeoutMs: Int = 750,
    ): Boolean = attempt(host, port, timeoutMs).ok

    private class Attempt(val ok: Boolean, val failure: String?) {
        fun status(): String = if (ok) "open" else failure ?: "closed"
    }

    private fun attempt(host: InetAddress, port: Int, timeoutMs: Int): Attempt = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), timeoutMs)
        }
        Attempt(true, null)
    } catch (e: IOException) {
        Attempt(false, describe(e, timeoutMs))
    }

    /** Never invent a verdict: echo the exception's own message (WS-R-ADV-9). */
    private fun describe(e: IOException, timeoutMs: Int): String = when (e) {
        is ConnectException -> e.message ?: "connection refused"
        is SocketTimeoutException -> "connect timed out (${timeoutMs}ms)"
        else -> "${e.javaClass.simpleName}: ${e.message ?: "no message"}"
    }
}
