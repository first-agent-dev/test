package io.github.firstagentdev.byezapret

/** Admission result of a nonblocking `offer` — never a delivery promise. */
internal enum class TelemetryOfferResult { ACCEPTED, COALESCED, REJECTED }

/** Runtime port: lifecycle events can update telemetry-only attribution/segments, never control decisions. */
internal interface TelemetryRuntimePort {
    fun onEngineStarting(attribution: EngineAttribution)
    fun onEngineReady(attribution: StableAttribution)
    fun onEngineTerminal(runId: Long, result: String)
    fun onSwitchGap(open: Boolean)
    fun onTunnelReady(epoch: TunnelEpoch)
    fun onTunnelLost()
}

/** Nonblocking diagnostic sink: runtime sees only this interface, never the journal. */
internal interface TelemetrySink {
    fun offer(event: TelemetryEvent): TelemetryOfferResult
}

/** Honest flush/storage health snapshot. */
internal data class TelemetryHealth(
    val accepted: Long,
    val coalesced: Long,
    val rejected: Long,
    val droppedCritical: Long,
    val historyComplete: Boolean,
    val persisted: Long,
    val memoryOnly: Long,
    val recovered: Boolean,
)
