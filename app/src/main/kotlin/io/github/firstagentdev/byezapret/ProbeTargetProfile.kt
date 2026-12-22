package io.github.firstagentdev.byezapret

/**
 * ProbeCatalog model (WS-R L3; ADR §5.4 «ProbeTargetProfile / ExpectedHttpOutcome»).
 *
 * A catalog entry describes ONE HTTPS probe target: what host/path to fetch and
 * which HTTP outcomes the calibrated networks (Wi-Fi AND LTE) accept as observed
 * truth. The catalog is built into the APK, versioned by [ProbeTargetProfile.catalogRevision]
 * (lab-architecture: no remote config), and refined only by explicit calibration
 * records — never self-learning (V-05 honesty: outcomes are observed facts).
 */

/** How much of the response body the probe reads before judging truncation. */
internal enum class ProbeBodyProfile {
    /** Large/streaming body: read to the byte cap; completeness is unknown, so only status/Location judge the outcome. */
    READ_TO_CAP,

    /** Small body expected to complete: a truncated stream is a distinct non-pass outcome (DPI reset mid-body). */
    COMPLETE_SMALL_BODY,
}

/**
 * An accepted HTTP outcome for a probe (ADR §5.4). Exactly two kinds:
 * a final status set or a redirect with an exact allowed Location set.
 * Wildcards and self-learned locations are forbidden by construction.
 */
internal sealed interface ExpectedHttpOutcome {
    val outcomeId: String
    val statuses: Set<Int>

    /** Accepted terminal response: any of [statuses] with no redirect. */
    data class FinalStatus(
        override val statuses: Set<Int>,
        override val outcomeId: String,
    ) : ExpectedHttpOutcome

    /** Accepted redirect: any of [statuses] plus a Location matching one of [locations] exactly. */
    data class ExpectedRedirect(
        override val statuses: Set<Int>,
        val locations: Set<String>,
        override val outcomeId: String,
    ) : ExpectedHttpOutcome
}

/**
 * One probe target (ADR §5.4 schema, verbatim fields).
 *
 * @param probeId stable probe identity inside the catalog.
 * @param groupId "control" (connectivity witness) or a target scope id; controls must
 *   not suffix-overlap target scopes (see [ProbeCatalogValidator.validate]).
 * @param host HTTPS host, port 443 implied (ADR: probes are HTTPS-only).
 * @param path exact absolute path starting with '/'.
 * @param bodyProfile body read policy for truncation judging.
 * @param acceptedOutcomes non-empty; 401/403/404 pass only when an outcome lists them explicitly.
 * @param catalogRevision catalog version this entry belongs to.
 */
internal data class ProbeTargetProfile(
    val probeId: String,
    val groupId: String,
    val host: String,
    val path: String,
    val bodyProfile: ProbeBodyProfile,
    val acceptedOutcomes: List<ExpectedHttpOutcome>,
    val catalogRevision: String,
)

/**
 * Allowed-Location grammar (ADR §5.4): an exact relative path, or an exact absolute
 * HTTPS URL. No userinfo, no IP-literal host, no query, no fragment, no wildcards.
 */
internal object AllowedLocation {
    private val WILDCARD = Regex("[*?]")

    fun isRelativePath(location: String): Boolean =
        location.startsWith("/") &&
            !location.startsWith("//") &&
            !WILDCARD.containsMatchIn(location) &&
            location.none { it == '?' || it == '#' || it == '@' }

    fun isAbsoluteHttpsUrl(location: String): Boolean {
        if (!location.startsWith("https://")) return false
        if (WILDCARD.containsMatchIn(location)) return false
        if (location.contains('@') || location.contains('?') || location.contains('#')) return false
        val authority = location.removePrefix("https://").substringBefore('/')
        if (authority.isEmpty()) return false
        val host = if (authority.startsWith("[")) {
            authority.substringBefore("]") + "]"
        } else {
            authority.substringBefore(':')
        }
        if (host.isEmpty()) return false
        return !isIpLiteral(host)
    }

    fun isAllowed(location: String): Boolean =
        if (location.startsWith("/")) isRelativePath(location) else isAbsoluteHttpsUrl(location)

    private fun isIpLiteral(host: String): Boolean {
        if (host.startsWith("[") && host.endsWith("]")) return true
        val labels = host.split(".")
        return labels.size == 4 && labels.all { it.toIntOrNull() != null && it.toInt() in 0..255 }
    }
}
