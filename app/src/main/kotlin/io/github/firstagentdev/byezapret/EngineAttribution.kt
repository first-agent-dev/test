package io.github.firstagentdev.byezapret

import java.security.MessageDigest

/**
 * CT-I06-1.4 / CT-I06-1.5 (ADR-0001 v1.2 §8.3, D-16/D-21): canonical attribution vocabulary.
 *
 * Selection is not attribution: `DpiUiState.activeStrategy` is only the `selectedConfig`
 * (next Start input / editor display). A run-bound view, vote, journal or telemetry entry
 * uses [StableAttribution], published exclusively from a committed READY run whose
 * [DispatchTicket] matches the `:engine` echo of `dispatchId` + `argsDigest`.
 */
enum class RunRole { NORMAL, MANUAL_TARGET, LAB_APPLY_TARGET, ROLLBACK }

/**
 * Versioned config identity (ADR §7.2). Slice 1 only ever produces legacy v1 runs; the
 * PlanV2 identity lands with LAB-S3 and is deliberately not invented here.
 */
internal sealed interface ConfigIdentity {
    data class LegacyV1(
        val strategyId: String,
        val strategyHash: String,
        val profileKey: PoolProfileKey?,
    ) : ConfigIdentity
}

/** Honest attribution state for UI/reducers (never a numeric code). */
enum class AttributionStatus { NONE, PENDING, VERIFIED, UNVERIFIED }

/** Immutable run attribution (ADR §8.3). Internal only — never exported verbatim. */
internal data class EngineAttribution(
    val runId: Long,
    val role: RunRole,
    val config: ConfigIdentity,
    val argsDigest: String,
    val txId: String? = null,
)

/** Published only from a committed READY with a matching DispatchTicket/engine receipt. */
internal data class StableAttribution(
    val engine: EngineAttribution,
    val dispatchId: String,
)

private const val CONFIG_TOKEN_VERSION = "LEGACY_V1"
private const val UNIT_SEPARATOR = '\u001F'

/** Opaque internal token of a [ConfigIdentity] (ticket + vote guard + registry key). */
internal fun configIdentityToken(identity: ConfigIdentity): String = when (identity) {
    is ConfigIdentity.LegacyV1 -> listOf(
        CONFIG_TOKEN_VERSION,
        identity.strategyId,
        identity.strategyHash,
        identity.profileKey?.networkType?.name ?: "",
        identity.profileKey?.activeDomainSetHash ?: "",
        identity.profileKey?.engineRevision ?: "",
    ).joinToString(UNIT_SEPARATOR.toString())
}

/** Fail-closed inverse of [configIdentityToken]; null = unparseable token (ATTRIBUTION_UNVERIFIED). */
internal fun parseConfigIdentityToken(token: String): ConfigIdentity? {
    val parts = token.split(UNIT_SEPARATOR)
    if (parts.size != 6 || parts[0] != CONFIG_TOKEN_VERSION) return null
    if (parts[1].isEmpty() || parts[2].isEmpty()) return null
    val profileKey = if (parts[3].isEmpty() && parts[4].isEmpty() && parts[5].isEmpty()) {
        null
    } else {
        val networkType = runCatching { NetworkType.valueOf(parts[3]) }.getOrNull() ?: return null
        if (parts[4].isEmpty() || parts[5].isEmpty()) return null
        PoolProfileKey(networkType, parts[4], parts[5])
    }
    return ConfigIdentity.LegacyV1(strategyId = parts[1], strategyHash = parts[2], profileKey = profileKey)
}

/** Vote-scoped engine config token: the exact strategy identity only (id + line hash). */
internal fun voteConfigToken(strategyId: String, strategyHash: String): String =
    "LEGACY_V1$UNIT_SEPARATOR$strategyId$UNIT_SEPARATOR$strategyHash"

internal fun voteConfigToken(identity: ConfigIdentity): String = when (identity) {
    is ConfigIdentity.LegacyV1 -> voteConfigToken(identity.strategyId, identity.strategyHash)
}

/** Internal digest of effective argv. Never exported; the journal uses opaque args refs. */
internal fun argsDigestOf(arguments: List<String>): String =
    MessageDigest.getInstance("SHA-256")
        .digest(arguments.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte) }

/** True when [value] is a lowercase SHA-256 hex digest (shape check, never content). */
internal fun isHexDigest(value: String?): Boolean =
    value != null && value.length == 64 && value.all { it in "0123456789abcdef" }

internal enum class VoteRejectReason {
    GAP_OPEN,
    PENDING_TRANSITION,
    ATTRIBUTION_UNVERIFIED,
    NO_STABLE_ATTRIBUTION,
    RUN_MISMATCH,
    CONFIG_MISMATCH,
}

internal sealed interface VoteGuardDecision {
    data object Accept : VoteGuardDecision
    data class Reject(val reason: VoteRejectReason) : VoteGuardDecision
}

/** One shared pure guard input for Activity, shade and telemetry recording (CT-I06-1.5). */
internal data class VoteGuardInput(
    val renderedRunId: Long,
    val renderedConfigToken: String?,
    val stableAttribution: StableAttribution?,
    val attributionStatus: AttributionStatus,
    val expectedGapOpen: Boolean,
    val pendingTransition: Boolean,
)

/**
 * The single pure vote guard (ADR §8.3 item 6): a vote is accepted only with a closed gap,
 * no pending transition, a verified stable attribution and a rendered `runId` (+ config
 * token when the renderer supplies one) that matches the committed READY run exactly.
 */
internal fun stableAttributionFromUi(state: DpiUiState): StableAttribution? {
    val runId = state.stableRunId ?: return null
    val config = state.stableConfigToken?.let(::parseConfigIdentityToken) ?: return null
    return StableAttribution(
        engine = EngineAttribution(
            runId = runId,
            role = RunRole.NORMAL,
            config = config,
            argsDigest = "0".repeat(64),
        ),
        dispatchId = "ui-rendered",
    )
}

internal object VoteGuard {
    fun decide(input: VoteGuardInput): VoteGuardDecision {
        if (input.pendingTransition) return VoteGuardDecision.Reject(VoteRejectReason.PENDING_TRANSITION)
        if (input.expectedGapOpen) return VoteGuardDecision.Reject(VoteRejectReason.GAP_OPEN)
        if (input.attributionStatus == AttributionStatus.UNVERIFIED) {
            return VoteGuardDecision.Reject(VoteRejectReason.ATTRIBUTION_UNVERIFIED)
        }
        val stable = input.stableAttribution
            ?: return VoteGuardDecision.Reject(VoteRejectReason.NO_STABLE_ATTRIBUTION)
        if (input.attributionStatus != AttributionStatus.VERIFIED) {
            return VoteGuardDecision.Reject(VoteRejectReason.NO_STABLE_ATTRIBUTION)
        }
        if (input.renderedRunId <= 0L || input.renderedRunId != stable.engine.runId) {
            return VoteGuardDecision.Reject(VoteRejectReason.RUN_MISMATCH)
        }
        if (input.renderedConfigToken != null &&
            input.renderedConfigToken != voteConfigToken(stable.engine.config)
        ) {
            return VoteGuardDecision.Reject(VoteRejectReason.CONFIG_MISMATCH)
        }
        return VoteGuardDecision.Accept
    }
}
