package io.github.firstagentdev.byezapret

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin, generation-gated warmup pool for `DIRECT_WS` main-DC connections
 * (SLICE-I04-7 / CT-I04-7.1, mirroring `Flowseal/tg-ws-proxy` `proxy/pool.py`).
 *
 * Keeps up to [poolSizePerDc] pre-connected WebSockets for [warmupDcs] so new Telegram
 * main-DC sessions hit the pool in < 5 ms instead of paying a 400-700 ms cold TLS+WS dial.
 *
 * Safeguards:
 * - Every async refill is tagged with [generation]; [refillingGen] deduplicates refills per
 *   `(dcIdx, generation)` so a network change starts a fresh refill immediately without being
 *   blocked by a hanging dial from the previous generation.
 * - Buckets are drained in-place (never removed from [buckets]), and post-insert generation
 *   re-check guarantees zero stranded sockets on concurrent [resetForNetworkChange] / [close].
 * - Expired (`>= maxAgeMs`) or server-closed (`conn.isClosed`) sockets are discarded and closed
 *   on acquire.
 * - Failed refills apply exponential backoff ([refillBackoffInitialMs] -> [refillBackoffMaxMs])
 *   so a blocked network never spins.
 */
class TgWsPool(
    private val connector: TgUpstreamConnector,
    private val executor: ExecutorService,
    private val stats: TgStats? = null,
    private val poolSizePerDc: Int = DEFAULT_POOL_SIZE_PER_DC,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val warmupDcs: List<Int> = DEFAULT_WARMUP_DCS,
    private val refillBackoffInitialMs: Long = DEFAULT_REFILL_BACKOFF_INITIAL_MS,
    private val refillBackoffMaxMs: Long = DEFAULT_REFILL_BACKOFF_MAX_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : Closeable {

    private data class PooledConn(
        val connection: TgUpstreamConnection,
        val createdAtMs: Long,
    )

    private val buckets = ConcurrentHashMap<Int, ConcurrentLinkedDeque<PooledConn>>()
    private val refillingGen = ConcurrentHashMap<Int, Long>()
    private val refillFailureStreak = ConcurrentHashMap<Int, Int>()
    private val refillAfterMs = ConcurrentHashMap<Int, Long>()
    private val generation = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    fun warmup() {
        if (closed.get() || poolSizePerDc <= 0) return
        for (dc in warmupDcs) {
            if (dc > 0) scheduleRefill(dc)
        }
    }

    fun acquire(dcIdx: Int): TgUpstreamConnection? {
        if (closed.get() || poolSizePerDc <= 0 || dcIdx <= 0) return null
        val bucket = buckets[dcIdx]
        val now = clockMs()
        if (bucket != null) {
            while (true) {
                val entry = bucket.pollFirst() ?: break
                val expired = (now - entry.createdAtMs) >= maxAgeMs
                if (expired || entry.connection.isClosed) {
                    quietClose(entry.connection)
                    continue
                }
                stats?.increment("ws_pool_hits")
                scheduleRefill(dcIdx)
                return PooledHitConnection(entry.connection)
            }
        }
        if (dcIdx in warmupDcs) {
            scheduleRefill(dcIdx)
        }
        return null
    }

    /**
     * Decorates [connector] so `DIRECT_WS` main-DC dials (`domain == null && dcIdx > 0`)
     * check the pool first and fall back to a live dial on miss.
     */
    fun asConnector(): TgUpstreamConnector = TgUpstreamConnector { dcIdx, domain ->
        if (domain.isNullOrBlank() && dcIdx > 0) {
            acquire(dcIdx) ?: connector.connect(dcIdx, null)
        } else {
            connector.connect(dcIdx, domain)
        }
    }

    fun readyCount(dcIdx: Int): Int = buckets[dcIdx]?.size ?: 0

    fun resetForNetworkChange() {
        if (closed.get()) return
        generation.incrementAndGet()
        evictAll()
        refillFailureStreak.clear()
        refillAfterMs.clear()
        warmup()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        generation.incrementAndGet()
        evictAll()
        refillFailureStreak.clear()
        refillAfterMs.clear()
    }

    fun scheduleRefill(dcIdx: Int) {
        if (closed.get() || poolSizePerDc <= 0 || dcIdx <= 0) return
        val now = clockMs()
        if (now < (refillAfterMs[dcIdx] ?: 0L)) return
        val currentSize = buckets[dcIdx]?.size ?: 0
        if (currentSize >= poolSizePerDc) return

        val ownerGen = generation.get()
        // Deduplicate within the same generation, but allow a newer generation to start
        // immediately even if a stale dial from an older generation is still blocked.
        val prevGen = refillingGen.put(dcIdx, ownerGen)
        if (prevGen == ownerGen) return

        try {
            executor.execute {
                try {
                    refillLoop(dcIdx, ownerGen)
                } finally {
                    refillingGen.remove(dcIdx, ownerGen)
                }
            }
        } catch (_: RejectedExecutionException) {
            refillingGen.remove(dcIdx, ownerGen)
        }
    }

    private fun refillLoop(dcIdx: Int, ownerGen: Long) {
        val bucket = buckets.computeIfAbsent(dcIdx) { ConcurrentLinkedDeque() }
        while (!closed.get() && generation.get() == ownerGen && bucket.size < poolSizePerDc) {
            val now = clockMs()
            if (now < (refillAfterMs[dcIdx] ?: 0L)) return
            val conn = try {
                connector.connect(dcIdx, null)
            } catch (_: IOException) {
                if (generation.get() == ownerGen && !closed.get()) {
                    val streak = (refillFailureStreak[dcIdx] ?: 0) + 1
                    refillFailureStreak[dcIdx] = streak
                    val shift = (streak - 1).coerceAtMost(10)
                    val delayMs = (refillBackoffInitialMs shl shift).coerceAtMost(refillBackoffMaxMs)
                    refillAfterMs[dcIdx] = clockMs() + delayMs
                }
                return
            } catch (_: Throwable) {
                return
            }

            if (closed.get() || generation.get() != ownerGen || conn.isClosed) {
                quietClose(conn)
                return
            }
            refillFailureStreak.remove(dcIdx)
            refillAfterMs.remove(dcIdx)
            if (bucket.size >= poolSizePerDc) {
                quietClose(conn)
                return
            }
            bucket.addLast(PooledConn(conn, clockMs()))
            // Post-insert re-check: if close() or resetForNetworkChange() raced with addLast,
            // drain immediately so no socket can ever be stranded.
            if (closed.get() || generation.get() != ownerGen) {
                evictAll()
                return
            }
        }
    }

    private fun evictAll() {
        for (bucket in buckets.values) {
            while (true) {
                val entry = bucket.pollFirst() ?: break
                quietClose(entry.connection)
            }
        }
    }

    private fun quietClose(conn: TgUpstreamConnection) {
        try {
            conn.close()
        } catch (_: IOException) {
        }
    }

    private class PooledHitConnection(
        private val delegate: TgUpstreamConnection,
    ) : TgUpstreamConnection by delegate {
        override val dialElapsedMs: Long = 0L
        override val priorAttempts: List<TgTransportAttempt> = emptyList()
    }

    companion object {
        const val DEFAULT_POOL_SIZE_PER_DC: Int = 2
        /** 90s idle TTL balances mobile pool hit-rate with CGNAT/edge idle drop boundaries. */
        const val DEFAULT_MAX_AGE_MS: Long = 90_000L
        const val DEFAULT_REFILL_BACKOFF_INITIAL_MS: Long = 1_000L
        const val DEFAULT_REFILL_BACKOFF_MAX_MS: Long = 60_000L
        val DEFAULT_WARMUP_DCS: List<Int> = listOf(2, 4)
    }
}
