package io.github.firstagentdev.byezapret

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
    /**
     * CZ-34: was 8, and that was the bug - see [newBounded]. Kept as a name only for diagnostics.
     */
    const val CORE_THREADS = 8
    const val MAX_THREADS = 160
    const val QUEUE_CAPACITY = 256
    const val KEEP_ALIVE_SECONDS = 60L

    /**
     * CZ-34 (rc5 regression, found by the owner's rc4-vs-rc6 comparison): **a `ThreadPoolExecutor` with a
     * bounded queue never grows past its core size** - a task that cannot be handed to a thread is offered
     * to the queue, and only when the *queue* is full does the pool add a thread up to the maximum.
     *
     * With core 8 and a 256-slot queue the relay therefore ran on 8 threads in total, while every session
     * needs two of them (the session itself plus its upstream->client pump). So four sessions could pump,
     * everything else sat in the queue with its client already writing: the journal of the rc6 runs showed
     * exactly that shape - `setup` 230 ms, bytes from the client, no reply at all, no error of ours,
     * `CLIENT_EOF` after 2-9 s and never more than 8 concurrent sessions (203 of 213 sessions with
     * `down=0`). rc4 used `Executors.newCachedThreadPool` and worked.
     *
     * A hand-off queue restores the cached-pool scaling while keeping the ceiling: a task either gets a
     * thread or, at [MAX_THREADS], is rejected - and a rejection is visible to the caller instead of
     * turning into silent minutes of queueing.
     */
    fun newBounded(): ThreadPoolExecutor = ThreadPoolExecutor(
        0,
        MAX_THREADS,
        KEEP_ALIVE_SECONDS,
        TimeUnit.SECONDS,
        java.util.concurrent.SynchronousQueue(),
        { runnable -> Thread(runnable, "tg-relay-session").apply { isDaemon = true } },
    )
}
