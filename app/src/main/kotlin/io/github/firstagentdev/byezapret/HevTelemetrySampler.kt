package io.github.firstagentdev.byezapret

/**
 * Per-field delta of one sampler interval. `rebasedFields` names the fields whose
 * baseline was reset for this interval (fini reset, process restart, or engine-only
 * switch); their delta is 0 by construction — negative rates are never published.
 */
internal data class HevTelemetryDelta(
    val txPackets: Long,
    val txBytes: Long,
    val rxPackets: Long,
    val rxBytes: Long,
    val intervalMs: Long,
    val rebasedFields: Set<String>,
)

/**
 * CT-I06-1.3: per-field rebase of the four HEV atomic counters.
 *
 * The first sample after construction/reset is the baseline (null delta). A decreased
 * counter (fini/process reset) rebases only that field; an engine-only switch rebases
 * every field even without TUN recreation. Mixed per-field reads are never used as a
 * snapshot — the caller passes one `nativeStats()` array per interval.
 */
internal class HevTelemetrySampler {
    private var baseline: LongArray? = null
    private var lastElapsedMs: Long? = null

    @Synchronized
    fun sample(raw: LongArray, elapsedMs: Long, engineOnlySwitch: Boolean = false): HevTelemetryDelta? {
        require(raw.size == 4) { "HEV stats must expose exactly 4 counters" }
        val previous = baseline
        val previousElapsed = lastElapsedMs
        baseline = raw.copyOf()
        lastElapsedMs = elapsedMs
        if (previous == null || previousElapsed == null) return null
        val rebased = linkedSetOf<String>()
        val deltas = LongArray(4)
        for (index in 0 until 4) {
            val name = FIELD_NAMES[index]
            if (engineOnlySwitch || raw[index] < previous[index]) {
                deltas[index] = 0L
                rebased += name
            } else {
                deltas[index] = raw[index] - previous[index]
            }
        }
        return HevTelemetryDelta(
            txPackets = deltas[0],
            txBytes = deltas[1],
            rxPackets = deltas[2],
            rxBytes = deltas[3],
            intervalMs = (elapsedMs - previousElapsed).coerceAtLeast(0L),
            rebasedFields = rebased,
        )
    }

    @Synchronized
    fun reset() {
        baseline = null
        lastElapsedMs = null
    }

    private companion object {
        val FIELD_NAMES = listOf("txPackets", "txBytes", "rxPackets", "rxBytes")
    }
}
