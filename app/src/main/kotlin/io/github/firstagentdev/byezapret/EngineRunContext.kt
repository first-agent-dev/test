package io.github.firstagentdev.byezapret

/**
 * CT-I06-1.4 (ADR §8.3): immutable run context bound to the dispatched argv/config.
 *
 * Selection (`DpiUiState.activeStrategy`) is only the next Start input; a run-bound
 * view, vote, journal or telemetry entry uses this context (or the [StableAttribution]
 * published from it). Later session/hostlist transitions never rewrite it.
 */
internal data class EngineRunContext(
    val runId: Long,
    val role: RunRole,
    val config: ConfigIdentity,
    val argsDigest: String,
    val startedAtMs: Long,
    val profileKey: PoolProfileKey?,
    /** Frozen source line for in-process RunJournal attribution; null on ticket-only cold adoption. */
    val strategyLine: String?,
) {
    fun toAttribution(txId: String? = null): EngineAttribution = EngineAttribution(
        runId = runId,
        role = role,
        config = config,
        argsDigest = argsDigest,
        txId = txId,
    )

    companion object {
        fun fromTicket(ticket: DispatchTicket, runId: Long): EngineRunContext = EngineRunContext(
            runId = runId,
            role = ticket.role,
            config = ticket.config,
            argsDigest = ticket.argsDigest,
            startedAtMs = ticket.createdAtMs,
            profileKey = (ticket.config as? ConfigIdentity.LegacyV1)?.profileKey,
            strategyLine = null,
        )

        fun create(
            runId: Long,
            role: RunRole,
            line: String?,
            strategyId: String,
            profileKey: PoolProfileKey?,
            arguments: List<String>,
            startedAtMs: Long,
        ): EngineRunContext = EngineRunContext(
            runId = runId,
            role = role,
            config = ConfigIdentity.LegacyV1(
                strategyId = strategyId,
                strategyHash = strategyHashOf(line.orEmpty()),
                profileKey = profileKey,
            ),
            argsDigest = argsDigestOf(arguments),
            startedAtMs = startedAtMs,
            profileKey = profileKey,
            strategyLine = line,
        )
    }
}
