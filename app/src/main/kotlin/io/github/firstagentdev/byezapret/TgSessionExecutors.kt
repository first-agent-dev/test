package io.github.firstagentdev.byezapret

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * CZ-24 (batch 2, corrected after the owner's regression review): the relay's session threads.
 *
 * This pool carries everything the relay does per client: the session itself, its two transfer pumps
 * and the WebSocket pool's refill loops. It is therefore **not** the right place to defend against a
 * handshake flood - a ceiling small enough to bound hostile sockets would start refusing, and later
 * starving, the pumps of sessions that are actually carrying data.
 *
 * So the ceiling here is only a memory backstop, set well above the realistic load (a handful of live
 * sessions x ~3 threads each, plus the refill loops): [MAX_THREADS] threads with a [QUEUE_CAPACITY]
 * queue. Hostile handshakes are bounded where they belong - in [TgHandshakeGate] and by the short
 * init timeout in [TgRelaySession].
 */
internal object TgSessionExecutors {
    const val CORE_THREADS = 8
    const val MAX_THREADS = 160
    const val QUEUE_CAPACITY = 256
    const val KEEP_ALIVE_SECONDS = 60L

    fun newBounded(): ThreadPoolExecutor = ThreadPoolExecutor(
        CORE_THREADS,
        MAX_THREADS,
        KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(QUEUE_CAPACITY),
        { runnable -> Thread(runnable, "tg-relay-session").apply { isDaemon = true } },
    )
}
