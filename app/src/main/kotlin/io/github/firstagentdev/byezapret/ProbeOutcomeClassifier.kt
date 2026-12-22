package io.github.firstagentdev.byezapret

/**
 * Per-attempt catalog classification (WS-R L3; ADR §5.4 rules).
 *
 * The probe never follows redirects (no-follow): exactly one correct Location
 * passes as its [ExpectedHttpOutcome.ExpectedRedirect] outcome; anything else is
 * classified, never guessed:
 *
 * - unknown 3xx status -> [ProbeClassification.UnexpectedRedirect] (environment,
 *   not a candidate penalty);
 * - foreign host / downgrade to http / multi-Location / missing / unallowed
 *   Location -> [ProbeClassification.CatalogMismatch] (environment);
 * - 429 or 5xx not explicitly expected -> [ProbeClassification.InvalidProvider];
 * - 401/403/404 pass only when an accepted outcome lists them explicitly,
 *   otherwise [ProbeClassification.NotAccepted];
 * - transport failure stays [ProbeClassification.TransportFailure] — never a
 *   fake pass (INV5);
 * - [ProbeBodyProfile.COMPLETE_SMALL_BODY] truncation -> [ProbeClassification.BodyTruncated].
 */
internal sealed interface ProbeClassification {
    /** Response matched an accepted outcome exactly. */
    data class Matched(val outcomeId: String) : ProbeClassification

    /** 3xx whose status no accepted redirect outcome lists (environment). */
    data class UnexpectedRedirect(val reason: String) : ProbeClassification

    /** Response contradicts the catalog: bad/foreign/downgraded/multi Location (environment). */
    data class CatalogMismatch(val reason: String) : ProbeClassification

    /** Provider-side failure (429/5xx) that no outcome explicitly accepts. */
    object InvalidProvider : ProbeClassification

    /** Well-formed response whose status the catalog does not accept. */
    data class NotAccepted(val status: Int) : ProbeClassification

    /** COMPLETE_SMALL_BODY stream ended before the body completed. */
    object BodyTruncated : ProbeClassification

    /** No HTTP response at all (connect/TLS/read failure). */
    object TransportFailure : ProbeClassification
}

/** What one probe attempt observed, pre-classification. */
internal data class ObservedHttpOutcome(
    /** HTTP status, or -1 for transport failure. */
    val status: Int,
    /** All Location header values in arrival order (no-follow: never dereferenced). */
    val locations: List<String>,
    /** Bytes read from the body. */
    val bodyBytes: Int,
    /** True when a COMPLETE_SMALL_BODY stream ended before completion. */
    val truncated: Boolean,
)

/** Catalog classifier: one observed response against one probe profile. */
internal object ProbeOutcomeClassifier {

    fun classify(profile: ProbeTargetProfile, observed: ObservedHttpOutcome): ProbeClassification {
        if (observed.status < 0) return ProbeClassification.TransportFailure
        if (profile.bodyProfile == ProbeBodyProfile.COMPLETE_SMALL_BODY && observed.truncated) {
            return ProbeClassification.BodyTruncated
        }
        if (observed.status in 300..399) {
            return classifyRedirect(profile, observed)
        }
        if (observed.locations.isNotEmpty()) {
            // Final status carrying a Location the catalog does not expect.
            return ProbeClassification.CatalogMismatch("LOCATION_ON_FINAL_STATUS")
        }
        if ((observed.status == 429 || observed.status in 500..599) &&
            profile.acceptedOutcomes.none { observed.status in it.statuses }
        ) {
            return ProbeClassification.InvalidProvider
        }
        for (outcome in profile.acceptedOutcomes) {
            if (observed.status in outcome.statuses) return ProbeClassification.Matched(outcome.outcomeId)
        }
        return ProbeClassification.NotAccepted(observed.status)
    }

    private fun classifyRedirect(
        profile: ProbeTargetProfile,
        observed: ObservedHttpOutcome,
    ): ProbeClassification {
        val allRedirects = profile.acceptedOutcomes.filterIsInstance<ExpectedHttpOutcome.ExpectedRedirect>()
        val redirects = allRedirects.filter { observed.status in it.statuses }
        if (observed.locations.size != 1) {
            val reason = if (observed.locations.isEmpty()) "MISSING_LOCATION" else "MULTI_LOCATION"
            return ProbeClassification.CatalogMismatch(reason)
        }
        val location = observed.locations.single()
        if (location.startsWith("http://")) {
            return ProbeClassification.CatalogMismatch("DOWNGRADE")
        }
        if (!AllowedLocation.isAllowed(location)) {
            return ProbeClassification.CatalogMismatch("NOT_ALLOWED_LOCATION")
        }
        for (outcome in redirects) {
            if (location in outcome.locations) return ProbeClassification.Matched(outcome.outcomeId)
        }
        // Location is well-formed but not accepted at this status. A known location on
        // an unexpected 3xx status is the "unknown 3xx" environment class; anything else
        // is a foreign host / unexpected path (the captive-portal signal).
        if (allRedirects.any { location in it.locations }) {
            return ProbeClassification.UnexpectedRedirect("UNEXPECTED_STATUS_${observed.status}")
        }
        return if (location.startsWith("/")) {
            ProbeClassification.CatalogMismatch("UNEXPECTED_PATH")
        } else {
            ProbeClassification.CatalogMismatch("FOREIGN_HOST")
        }
    }

    /**
     * Captive-portal suspect (ADR §5.4 «captive -> abort»): every observed attempt in
     * the round points at a foreign host redirect — the run must abort, never score.
     */
    fun suspectCaptivePortal(classifications: List<ProbeClassification>): Boolean =
        classifications.isNotEmpty() &&
            classifications.all {
                it is ProbeClassification.CatalogMismatch &&
                    (it.reason == "FOREIGN_HOST" || it.reason == "UNEXPECTED_PATH")
            }
}
