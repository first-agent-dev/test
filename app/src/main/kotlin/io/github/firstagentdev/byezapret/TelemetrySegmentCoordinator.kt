package io.github.firstagentdev.byezapret

/**
 * CT-I06-1.5: telemetry-side attribution coordinator.
 *
 * Owns the telemetry view of `stableAttribution` + clean segments: STARTING never
 * publishes, committed READY publishes, switch/network/scheduling gaps close the
 * segment, and a rollback run gets a fresh segment. [voteInput] mirrors the production
 * guard input (Activity/shade build the same fields from `DpiUiState`) for telemetry-side
 * checks and JVM tests; [VoteGuard.decide] is the single shared pure decision.
 */
internal data class HevSegmentTotals(
    val txPackets: Long,
    val txBytes: Long,
    val rxPackets: Long,
    val rxBytes: Long,
    val sampleCount: Int,
) {
    companion object { val EMPTY = HevSegmentTotals(0L, 0L, 0L, 0L, 0) }
}

internal class TelemetrySegmentCoordinator {
    var stableAttribution: StableAttribution? = null
        private set

    var attributionStatus: AttributionStatus = AttributionStatus.NONE
        private set

    var expectedGapOpen: Boolean = false
        private set

    var pendingTransition: Boolean = false
        private set

    var currentKey: TunnelSegmentKey? = null
        private set

    @Synchronized
    fun currentSegmentId(): Long? = currentKey?.segmentId

    private var segmentSeq = 0L

    /** Per-segment HEV deltas are telemetry-only; no runtime decision reads these totals. */
    private var currentTotals = HevSegmentTotals.EMPTY
    private val closedTotals = mutableMapOf<Long, HevSegmentTotals>()

    @Synchronized
    fun recordHevDelta(delta: HevTelemetryDelta, expectedSegmentId: Long) {
        if (currentKey?.segmentId != expectedSegmentId || delta.rebasedFields.isNotEmpty() || delta.intervalMs !in 4_000L..10_000L) return
        currentTotals = HevSegmentTotals(
            txPackets = saturatingAdd(currentTotals.txPackets, delta.txPackets),
            txBytes = saturatingAdd(currentTotals.txBytes, delta.txBytes),
            rxPackets = saturatingAdd(currentTotals.rxPackets, delta.rxPackets),
            rxBytes = saturatingAdd(currentTotals.rxBytes, delta.rxBytes),
            sampleCount = (currentTotals.sampleCount + 1).coerceAtMost(Int.MAX_VALUE),
        )
    }

    @Synchronized
    fun takeClosedTotals(key: TunnelSegmentKey): HevSegmentTotals =
        closedTotals.remove(key.segmentId) ?: HevSegmentTotals.EMPTY

    private fun closeCurrent(): TunnelSegmentKey? {
        val closed = currentKey ?: return null
        closedTotals[closed.segmentId] = currentTotals
        currentKey = null
        currentTotals = HevSegmentTotals.EMPTY
        return closed
    }

    private fun saturatingAdd(current: Long, delta: Long): Long =
        if (delta > 0L && current > Long.MAX_VALUE - delta) Long.MAX_VALUE else current + delta

    /** STARTING (new runId + old line) never becomes stable attribution. */
    @Synchronized
    fun onRunStarting(attribution: EngineAttribution): TunnelSegmentKey? {
        val closed = closeCurrent()
        pendingTransition = true
        attributionStatus = AttributionStatus.PENDING
        stableAttribution = null
        return closed
    }

    /**
     * Committed READY with a matching dispatch receipt publishes attribution
     * unconditionally (ADR §8.3 — identity comes from ticket/receipt, not from the
     * network view). The clean segment opens only when both [tunnelEpoch] and
     * [networkEpoch] are present (context already clean); otherwise the open is
     * deferred to [onNetworkSettled] / tunnel-ready settle.
     *
     * Segment boundaries (CT-I06-1.5): a repeated READY for the already-open
     * run/epochs is idempotent — READY is not a boundary and must never re-open or
     * silently drop accumulated totals. A different run/epoch replaces the open
     * segment and returns it so the caller can seal it with a close row.
     *
     * @return the segment closed by this call (replace edge), or null.
     */
    @Synchronized
    fun onRunReady(
        attribution: EngineAttribution,
        dispatchId: String,
        tunnelEpoch: TunnelEpoch?,
        networkEpoch: Long?,
        nowMs: Long,
    ): TunnelSegmentKey? {
        pendingTransition = false
        expectedGapOpen = false
        stableAttribution = StableAttribution(engine = attribution, dispatchId = dispatchId)
        attributionStatus = AttributionStatus.VERIFIED
        val open = currentKey
        val sameRun = open?.engine?.runId == attribution.runId
        if (tunnelEpoch == null || networkEpoch == null) {
            // Deferred commit: an already-open segment of this run stays; any other
            // open run's window is sealed because its attribution just lost.
            return if (open != null && !sameRun) closeCurrent() else null
        }
        if (open != null && sameRun && open.tunnelEpoch == tunnelEpoch && open.networkEpoch == networkEpoch) {
            return null
        }
        val closed = if (open != null) closeCurrent() else null
        segmentSeq += 1L
        currentTotals = HevSegmentTotals.EMPTY
        currentKey = TunnelSegmentKey(
            tunnelEpoch = tunnelEpoch,
            networkEpoch = networkEpoch,
            segmentId = segmentSeq,
            engine = attribution,
        )
        return closed
    }

    @Synchronized
    fun onRunTerminal(runId: Long): TunnelSegmentKey? {
        val closed = if (stableAttribution?.engine?.runId == runId) closeCurrent() else null
        if (stableAttribution?.engine?.runId == runId) {
            stableAttribution = null
            attributionStatus = AttributionStatus.NONE
        }
        pendingTransition = false
        return closed
    }

    /** Network change closes the clean segment; the next READY opens a new one. */
    @Synchronized
    fun onNetworkChanged(networkEpoch: Long, nowMs: Long): TunnelSegmentKey? {
        return closeCurrent()
    }

    /** A new callback-complete network context may start a fresh clean segment. */
    @Synchronized
    fun onNetworkSettled(tunnelEpoch: TunnelEpoch, networkEpoch: Long): TunnelSegmentKey? {
        if (currentKey != null || expectedGapOpen || pendingTransition) return currentKey
        val stable = stableAttribution ?: return null
        if (attributionStatus != AttributionStatus.VERIFIED) return null
        segmentSeq += 1L
        currentTotals = HevSegmentTotals.EMPTY
        return TunnelSegmentKey(tunnelEpoch, networkEpoch, segmentSeq, stable.engine).also { currentKey = it }
    }

    @Synchronized
    fun onTunnelLost(): TunnelSegmentKey? = closeCurrent()

    /** Switch gap: open closes the segment; close never resurrects it. */
    @Synchronized
    fun onSwitchGap(open: Boolean, nowMs: Long): TunnelSegmentKey? {
        expectedGapOpen = open
        if (!open) return null
        return closeCurrent()
    }

    /** Scheduling/suspend gap: the current clean segment is closed, never extrapolated. */
    @Synchronized
    fun onSchedulingGap(nowMs: Long): TunnelSegmentKey? = closeCurrent()

    fun voteInput(renderedRunId: Long, renderedConfigToken: String?): VoteGuardInput = VoteGuardInput(
        renderedRunId = renderedRunId,
        renderedConfigToken = renderedConfigToken,
        stableAttribution = stableAttribution,
        attributionStatus = attributionStatus,
        expectedGapOpen = expectedGapOpen,
        pendingTransition = pendingTransition,
    )
}
