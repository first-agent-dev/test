package io.github.firstagentdev.byezapret

/**
 * WS-R ground-truth schedule SSOT (TEST-WSR-L2-01): one oracle shared by both
 * fixture transports — [RankingGroundTruthServer] (JDK `com.sun.net.httpserver`,
 * JVM/CI only) and [WsFixtureServer] (raw `ServerSocket`, works on Android).
 * Transport parity is pinned by `WsFixtureParityTest`; never fork the schedule.
 *
 * Attempt counters are per strategy id and monotonic within one oracle instance,
 * so [GroundTruthProfile.NOISY_HALF] is reproducible across runs (fresh oracle =
 * same schedule). Neutral-arm probes never advance a candidate counter.
 */
internal class GroundTruthOracle(
    private val neutralMode: NeutralMode,
    private val profiles: Map<String, GroundTruthProfile>,
    private val brokenControlRounds: Set<Int> = emptySet(),
) {

    private val attemptCounters = HashMap<String, Int>()

    @Synchronized
    fun controlOutcome(round: Int): Pair<Int, Int> =
        if (round in brokenControlRounds) 502 to 0 else 200 to CONTROL_BODY_BYTES

    @Synchronized
    fun probeOutcome(strategyId: String): Pair<Int, Int> {
        if (strategyId.isEmpty()) return 400 to 0
        if (strategyId == NEUTRAL_STRATEGY_ID) {
            return when (neutralMode) {
                NeutralMode.BLOCKED -> 502 to 0
                NeutralMode.OPEN -> 200 to FULL_BODY_BYTES
            }
        }
        val profile = profiles[strategyId] ?: return 400 to 0
        val attempt = (attemptCounters[strategyId] ?: 0) + 1
        attemptCounters[strategyId] = attempt
        return when (profile) {
            GroundTruthProfile.WORKS -> 200 to FULL_BODY_BYTES
            GroundTruthProfile.BROKEN -> 502 to 0
            GroundTruthProfile.NOISY_HALF ->
                if (attempt % 2 == 1) 200 to FULL_BODY_BYTES else 502 to 0
            GroundTruthProfile.TRUNCATED_BODY -> 200 to TRUNCATED_BODY_BYTES
            GroundTruthProfile.NEUTRAL_LIKE ->
                when (neutralMode) {
                    NeutralMode.BLOCKED -> 502 to 0
                    NeutralMode.OPEN -> 200 to FULL_BODY_BYTES
                }
        }
    }
}
