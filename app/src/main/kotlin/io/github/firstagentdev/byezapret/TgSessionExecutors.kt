package io.github.firstagentdev.byezapret

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * CZ-24 (batch 2): the relay's session threads.
 *
 * A cached pool was unbounded: any co-resident app on the phone can open as many sockets on
 * 127.0.0.1 as it likes, and every accepted socket used to become a new thread - the storm in the
 * owner's journal was sequential, but nothing kept a parallel one from exhausting the process. The
 * pool now has a hard ceiling ([MAX_THREADS]) plus a bounded queue ([QUEUE_CAPACITY]); past that
 * the caller refuses the client instead of growing.
 */
internal object TgSessionExecutors {
    const val CORE_THREADS = 8
    const val MAX_THREADS = 64
    const val QUEUE_CAPACITY = 128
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
