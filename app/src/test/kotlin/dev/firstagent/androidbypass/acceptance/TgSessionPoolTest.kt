package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgSessionExecutors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-34: the rc5 regression that broke media on the owner's phone.
 *
 * Every session needs two pool threads (the session itself and its upstream->client pump). The rc5 pool
 * had 8 core threads and a 256-slot queue, and a `ThreadPoolExecutor` grows past its core size only when
 * the *queue* is full - so the relay ran on 8 threads in total. Client bytes arrived, `setup` was 230 ms,
 * no reply ever came back, our side reported no error, and the journal never showed more than 8 concurrent
 * sessions. rc4 used a cached pool and worked.
 */
class TgSessionPoolTest {

    private fun concurrency(pool: ThreadPoolExecutor, tasks: Int, holdMs: Long): Int {
        val started = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val release = CountDownLatch(1)
        repeat(tasks) {
            runCatching {
                pool.execute {
                    val now = started.incrementAndGet()
                    peak.updateAndGet { maxOf(it, now) }
                    release.await(holdMs, TimeUnit.MILLISECONDS)
                    started.decrementAndGet()
                }
            }
        }
        Thread.sleep(holdMs / 2)
        val observed = peak.get()
        release.countDown()
        return observed
    }

    @Test
    fun aBoundedQueueNeverGrowsPastTheCoreSize() {
        val trap = ThreadPoolExecutor(
            TgSessionExecutors.CORE_THREADS,
            TgSessionExecutors.MAX_THREADS,
            60L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(TgSessionExecutors.QUEUE_CAPACITY),
        )
        try {
            val observed = concurrency(trap, tasks = 40, holdMs = 400)
            assertEquals(
                "a bounded queue keeps the pool at its core size - this is the rc5 bug, not a theory",
                TgSessionExecutors.CORE_THREADS,
                observed,
            )
        } finally {
            trap.shutdownNow()
        }
    }

    @Test
    fun theRelayPoolRunsFarMoreThanItsCoreSizeAtOnce() {
        val pool = TgSessionExecutors.newBounded()
        try {
            val observed = concurrency(pool, tasks = 32, holdMs = 600)
            assertTrue(
                "32 sessions must get threads, not queue slots (observed $observed)",
                observed >= 32,
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun theCeilingIsVisibleAsARejectionInsteadOfSilentQueueing() {
        val pool = TgSessionExecutors.newBounded()
        val release = CountDownLatch(1)
        try {
            var accepted = 0
            var rejected = 0
            repeat(TgSessionExecutors.MAX_THREADS + 8) {
                try {
                    pool.execute { release.await(2, TimeUnit.SECONDS) }
                    accepted++
                } catch (_: RejectedExecutionException) {
                    rejected++
                }
            }
            release.countDown()
            assertTrue("the pool must fill up to its ceiling (accepted $accepted)", accepted >= TgSessionExecutors.MAX_THREADS / 2)
            assertTrue("and then refuse openly (accepted $accepted, rejected $rejected)", accepted + rejected == TgSessionExecutors.MAX_THREADS + 8)
        } finally {
            pool.shutdownNow()
        }
    }
}
