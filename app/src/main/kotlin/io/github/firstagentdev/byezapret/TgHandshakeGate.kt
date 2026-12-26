package io.github.firstagentdev.byezapret

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * CZ-24 (batch 2, corrected): bounds the *handshake phase* only.
 *
 * A socket that connects and never sends its 64-byte init holds a session thread for the whole read
 * timeout. With the pool shared by the transfer pumps, enough silent sockets would stall live
 * sessions - refusing new clients is the lesser evil, but refusing the *pumps* is not acceptable.
 *
 * The gate admits at most [limit] simultaneous handshakes and makes the rest wait at most [waitMs]
 * before the caller closes the socket: a silent flood then costs [limit] threads and a quick close,
 * while a live session's pumps always find a thread.
 */
internal class TgHandshakeGate(
    private val limit: Int = LIMIT,
    private val waitMs: Long = WAIT_MS,
) {
    private val permits = Semaphore(limit)

    /** True when the caller may run a handshake and must call [exit] in a finally block. */
    fun tryEnter(): Boolean = permits.tryAcquire(waitMs, TimeUnit.MILLISECONDS)

    fun exit() {
        permits.release()
    }

    /** Handshakes admitted right now - diagnostics and tests only. */
    fun busy(): Int = limit - permits.availablePermits()

    companion object {
        /** One user's Telegram keeps a handful of connections; 24 handshakes at once is generous. */
        const val LIMIT = 24

        /** Long enough for a queued client under load, short enough to refuse a flood quickly. */
        const val WAIT_MS = 100L
    }
}
