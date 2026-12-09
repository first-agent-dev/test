package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgRouteClass
import io.github.firstagentdev.byezapret.TgStats
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnection
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import io.github.firstagentdev.byezapret.TgWsPool
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgWsPoolTest {

    private class FakeWsConn(
        override val label: String,
        override val dialElapsedMs: Long = 420L,
    ) : TgUpstreamConnection {
        override val kind: TgTransportKind = TgTransportKind.DIRECT_WS
        override val route: TgRouteClass = TgRouteClass.KWS_MAIN
        val closedFlag = AtomicBoolean(false)
        override val isClosed: Boolean get() = closedFlag.get()
        override fun send(data: ByteArray) = Unit
        override fun receive(): ByteArray? = null
        override fun close() {
            closedFlag.set(true)
        }
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (!predicate() && System.nanoTime() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun warmupAndAcquireReturnsPooledConnectionWithZeroDialElapsedMsAndIncrementsStats() {
        val exec = Executors.newCachedThreadPool()
        val stats = TgStats()
        val created = AtomicInteger(0)
        val pool = TgWsPool(
            connector = TgUpstreamConnector { dc, _ ->
                FakeWsConn("ws:dc$dc:${created.incrementAndGet()}")
            },
            executor = exec,
            stats = stats,
            poolSizePerDc = 2,
            warmupDcs = listOf(2),
        )
        try {
            pool.warmup()
            awaitCondition { pool.readyCount(2) == 2 }

            val conn = pool.acquire(2)
            assertNotNull(conn)
            assertEquals(0L, conn!!.dialElapsedMs)
            assertEquals(1L, stats.snapshot()["ws_pool_hits"])
            // Refill should top up back to 2 asynchronously
            awaitCondition { pool.readyCount(2) == 2 }
        } finally {
            pool.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun expiredPooledConnectionIsDiscardedAndClosed() {
        val exec = Executors.newCachedThreadPool()
        val now = AtomicLong(1_000L)
        val created = CopyOnWriteArrayList<FakeWsConn>()
        val pool = TgWsPool(
            connector = TgUpstreamConnector { dc, _ ->
                FakeWsConn("ws:dc$dc").also { created.add(it) }
            },
            executor = exec,
            poolSizePerDc = 1,
            maxAgeMs = 5_000L,
            warmupDcs = listOf(2),
            clockMs = { now.get() },
        )
        try {
            pool.warmup()
            awaitCondition { pool.readyCount(2) == 1 }
            val first = created[0]

            // Advance clock past maxAgeMs
            now.set(7_000L)
            assertNull(pool.acquire(2))
            assertTrue("Expired pooled socket must be closed", first.isClosed)
        } finally {
            pool.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun serverClosedPooledConnectionIsDiscardedAndClosed() {
        val exec = Executors.newCachedThreadPool()
        val created = CopyOnWriteArrayList<FakeWsConn>()
        val pool = TgWsPool(
            connector = TgUpstreamConnector { dc, _ ->
                FakeWsConn("ws:dc$dc").also { created.add(it) }
            },
            executor = exec,
            poolSizePerDc = 1,
            warmupDcs = listOf(2),
        )
        try {
            pool.warmup()
            awaitCondition { pool.readyCount(2) == 1 }
            // Simulate server closing the idle WebSocket
            created[0].close()

            assertNull(pool.acquire(2))
        } finally {
            pool.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun resetForNetworkChangeClosesPooledSocketsAndRejectsStaleInFlightRefill() {
        val exec = Executors.newCachedThreadPool()
        val inFlightStarted = CountDownLatch(1)
        val releaseInFlight = CountDownLatch(1)
        val callCount = AtomicInteger(0)
        val created = CopyOnWriteArrayList<FakeWsConn>()

        val pool = TgWsPool(
            connector = TgUpstreamConnector { dc, _ ->
                val idx = callCount.incrementAndGet()
                if (idx == 1) {
                    inFlightStarted.countDown()
                    releaseInFlight.await(5, TimeUnit.SECONDS)
                }
                FakeWsConn("ws:dc$dc:$idx").also { created.add(it) }
            },
            executor = exec,
            poolSizePerDc = 1,
            warmupDcs = listOf(2),
        )
        try {
            pool.warmup()
            assertTrue(inFlightStarted.await(3, TimeUnit.SECONDS))

            // Network generation changes while dial #1 is still in flight
            pool.resetForNetworkChange()
            // New generation must refill immediately even while stale dial #1 is still blocked
            awaitCondition { pool.readyCount(2) == 1 }
            // Release stale dial #1
            releaseInFlight.countDown()

            awaitCondition { created.any { it.label == "ws:dc2:1" } }
            val staleConn = created.first { it.label == "ws:dc2:1" }
            awaitCondition { staleConn.isClosed }
            assertTrue("Stale in-flight socket from previous generation must be closed", staleConn.isClosed)
            assertEquals("New generation socket must remain ready in pool", 1, pool.readyCount(2))
        } finally {
            pool.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun closeClosesAllPooledSocketsAndPreventsFurtherRefills() {
        val exec = Executors.newCachedThreadPool()
        val created = CopyOnWriteArrayList<FakeWsConn>()
        val pool = TgWsPool(
            connector = TgUpstreamConnector { dc, _ ->
                FakeWsConn("ws:dc$dc").also { created.add(it) }
            },
            executor = exec,
            poolSizePerDc = 2,
            warmupDcs = listOf(2),
        )
        try {
            pool.warmup()
            awaitCondition { pool.readyCount(2) == 2 }

            pool.close()
            assertEquals(0, pool.readyCount(2))
            assertTrue("All pooled sockets must be closed on pool.close()", created.all { it.isClosed })
            assertNull(pool.acquire(2))
        } finally {
            exec.shutdownNow()
        }
    }

    @Test
    fun refillFailureAppliesExponentialBackoff() {
        val exec = Executors.newCachedThreadPool()
        val now = AtomicLong(10_000L)
        val attempts = AtomicInteger(0)
        val pool = TgWsPool(
            connector = TgUpstreamConnector { _, _ ->
                attempts.incrementAndGet()
                throw IOException("Network unreachable")
            },
            executor = exec,
            poolSizePerDc = 1,
            warmupDcs = listOf(2),
            refillBackoffInitialMs = 1_000L,
            refillBackoffMaxMs = 4_000L,
            clockMs = { now.get() },
        )
        try {
            pool.scheduleRefill(2)
            awaitCondition { attempts.get() == 1 }
            // Wait briefly for refilling flag to clear
            Thread.sleep(50L)

            // Within 1s backoff window -> must not dial again
            now.set(10_500L)
            pool.scheduleRefill(2)
            Thread.sleep(50L)
            assertEquals(1, attempts.get())

            // Past 1s backoff -> allowed to dial once more
            now.set(11_100L)
            pool.scheduleRefill(2)
            awaitCondition { attempts.get() == 2 }
        } finally {
            pool.close()
            exec.shutdownNow()
        }
    }
}
