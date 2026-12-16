package io.github.firstagentdev.byezapret

/**
 * CT-I06-1.2 (ADR §8.2/§8.3): canonical HEV lifetime identity.
 *
 * `VpnModeService.startupGeneration` stays a service-local callback invalidation
 * counter and is never persisted as `tunnelGeneration`; this epoch becomes current
 * only for a matching READY. `VpnUpstreamHealthTracker.gapEpoch` is only an in-memory
 * begin/close race token and is never a persisted tunnel ID.
 */
internal data class TunnelEpoch(
    val serviceInstanceId: String,
    val tunnelGeneration: Long,
)

/** Clean measurement window: tunnel lifetime × network session × segment × engine run. */
internal data class TunnelSegmentKey(
    val tunnelEpoch: TunnelEpoch,
    val networkEpoch: Long,
    val segmentId: Long,
    val engine: EngineAttribution?,
)
