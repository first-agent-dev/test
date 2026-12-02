package io.github.firstagentdev.byezapret

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin in-memory transport telemetry store (ARCH-TG-1 / CT-I04-4.1e / P1.7).
 *
 * Security invariant (INV3): keys are strictly restricted to enum/metric identifiers
 * (TgTransportKind, TgSessionCloseCause, statusClass, named counters) — never raw domains,
 * URLs, or secrets.
 */
class TgStats {
    private val counters = ConcurrentHashMap<String, AtomicLong>()

    fun increment(name: String, delta: Long = 1L) {
        if (delta == 0L) return
        counters.computeIfAbsent(name) { AtomicLong(0L) }.addAndGet(delta)
    }

    fun recordOutcome(summary: TgSessionSummary) {
        increment("sessions_total")
        increment("close_${summary.closedBy.name.lowercase()}")
        summary.transportKind?.let { kind ->
            increment("via_${kind.name.lowercase()}")
            increment("via_${kind.name.lowercase()}_${summary.closedBy.name.lowercase()}")
        }
        if (summary.bytesClientToUpstream > 0L) {
            increment("bytes_up", summary.bytesClientToUpstream)
        }
        if (summary.bytesUpstreamToClient > 0L) {
            increment("bytes_down", summary.bytesUpstreamToClient)
        }
    }

    fun snapshot(): Map<String, Long> {
        val result = LinkedHashMap<String, Long>(counters.size)
        for (key in counters.keys.sorted()) {
            result[key] = counters[key]?.get() ?: 0L
        }
        return result
    }

    fun formatSummary(): String {
        val snap = snapshot()
        if (snap.isEmpty()) return "empty"
        return snap.entries.joinToString(", ") { "${it.key}=${it.value}" }
    }
}
