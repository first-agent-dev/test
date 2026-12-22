package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ExpectedHttpOutcome
import io.github.firstagentdev.byezapret.ObservedHttpOutcome
import io.github.firstagentdev.byezapret.ProbeBodyProfile
import io.github.firstagentdev.byezapret.ProbeClassification
import io.github.firstagentdev.byezapret.ProbeOutcomeClassifier
import io.github.firstagentdev.byezapret.ProbeTargetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-WSR-L3-02 (WS-R L3; ADR §5.4 classification rules, V-04): no-follow redirect
 * judging (exactly one correct Location passes), unknown 3xx -> UNEXPECTED_REDIRECT,
 * foreign host / downgrade / multi-Location / unallowed -> CATALOG_MISMATCH (environment,
 * not a candidate penalty), 429/5xx -> INVALID_PROVIDER unless explicitly expected,
 * 401/403/404 pass only when explicitly listed, transport failure is never a fake pass
 * (INV5), COMPLETE_SMALL_BODY truncation is a distinct non-pass, and captive-portal
 * suspicion aborts instead of scoring.
 */
class ProbeOutcomeClassifierTest {

    private fun profile(
        bodyProfile: ProbeBodyProfile = ProbeBodyProfile.READ_TO_CAP,
        outcomes: List<ExpectedHttpOutcome> = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "ok-200")),
    ): ProbeTargetProfile = ProbeTargetProfile(
        probeId = "probe-1",
        groupId = "youtube-scope",
        host = "www.youtube.com",
        path = "/",
        bodyProfile = bodyProfile,
        acceptedOutcomes = outcomes,
        catalogRevision = "ws-r-probe-catalog-1",
    )

    private fun observed(
        status: Int,
        locations: List<String> = emptyList(),
        bodyBytes: Int = 64,
        truncated: Boolean = false,
    ): ObservedHttpOutcome = ObservedHttpOutcome(status, locations, bodyBytes, truncated)

    @Test
    fun finalStatusMatchPassesWithOutcomeId() {
        val result = ProbeOutcomeClassifier.classify(profile(), observed(200))
        assertEquals(ProbeClassification.Matched("ok-200"), result)
    }

    @Test
    fun transportFailureIsNeverAFakePass() {
        val result = ProbeOutcomeClassifier.classify(profile(), observed(-1, bodyBytes = 0))
        assertEquals(ProbeClassification.TransportFailure, result)
    }

    @Test
    fun completeSmallBodyTruncationIsDistinctNonPassButReadToCapIsStatusJudged() {
        val small = profile(bodyProfile = ProbeBodyProfile.COMPLETE_SMALL_BODY)
        assertEquals(
            ProbeClassification.BodyTruncated,
            ProbeOutcomeClassifier.classify(small, observed(200, truncated = true)),
        )
        val large = profile(bodyProfile = ProbeBodyProfile.READ_TO_CAP)
        assertEquals(
            ProbeClassification.Matched("ok-200"),
            ProbeOutcomeClassifier.classify(large, observed(200, truncated = true, bodyBytes = 262_144)),
        )
    }

    @Test
    fun unknown3xxIsUnexpectedRedirectEnvironmentClass() {
        val redirecting = profile(
            outcomes = listOf(
                ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("/consent"), "consent-302"),
            ),
        )
        val result = ProbeOutcomeClassifier.classify(redirecting, observed(305, locations = listOf("/consent")))
        assertTrue(result is ProbeClassification.UnexpectedRedirect)
    }

    @Test
    fun expectedRedirectWithExactAllowedRelativeLocationPasses() {
        val redirecting = profile(
            outcomes = listOf(
                ExpectedHttpOutcome.FinalStatus(setOf(200), "ok-200"),
                ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("/consent"), "consent-302"),
            ),
        )
        val result = ProbeOutcomeClassifier.classify(redirecting, observed(302, locations = listOf("/consent")))
        assertEquals(ProbeClassification.Matched("consent-302"), result)
    }

    @Test
    fun expectedRedirectWithExactAbsoluteHttpsLocationPasses() {
        val redirecting = profile(
            outcomes = listOf(
                ExpectedHttpOutcome.ExpectedRedirect(
                    setOf(302),
                    setOf("https://consent.youtube.com/m"),
                    "consent-302",
                ),
            ),
        )
        val result = ProbeOutcomeClassifier.classify(
            redirecting,
            observed(302, locations = listOf("https://consent.youtube.com/m")),
        )
        assertEquals(ProbeClassification.Matched("consent-302"), result)
    }

    @Test
    fun foreignHostDowngradeMultiAndMissingLocationsAreCatalogMismatch() {
        val redirecting = profile(
            outcomes = listOf(
                ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("/consent"), "consent-302"),
            ),
        )
        val foreign = ProbeOutcomeClassifier.classify(
            redirecting,
            observed(302, locations = listOf("https://captive.portal.example/login")),
        )
        assertTrue(foreign is ProbeClassification.CatalogMismatch && foreign.reason == "FOREIGN_HOST")
        val downgrade = ProbeOutcomeClassifier.classify(
            redirecting,
            observed(302, locations = listOf("http://www.youtube.com/consent")),
        )
        assertTrue(downgrade is ProbeClassification.CatalogMismatch && downgrade.reason == "DOWNGRADE")
        val multi = ProbeOutcomeClassifier.classify(
            redirecting,
            observed(302, locations = listOf("/consent", "/other")),
        )
        assertTrue(multi is ProbeClassification.CatalogMismatch && multi.reason == "MULTI_LOCATION")
        val missing = ProbeOutcomeClassifier.classify(redirecting, observed(302))
        assertTrue(missing is ProbeClassification.CatalogMismatch && missing.reason == "MISSING_LOCATION")
    }

    @Test
    fun providerFailuresAreInvalidProviderUnlessExplicitlyExpected() {
        assertEquals(
            ProbeClassification.InvalidProvider,
            ProbeOutcomeClassifier.classify(profile(), observed(429)),
        )
        assertEquals(
            ProbeClassification.InvalidProvider,
            ProbeOutcomeClassifier.classify(profile(), observed(503)),
        )
        val expecting = profile(
            outcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200, 503), "ok-or-provider")),
        )
        assertEquals(
            ProbeClassification.Matched("ok-or-provider"),
            ProbeOutcomeClassifier.classify(expecting, observed(503)),
        )
    }

    @Test
    fun authAndNotFoundPassOnlyWhenExplicitlyExpected() {
        assertEquals(
            ProbeClassification.NotAccepted(404),
            ProbeOutcomeClassifier.classify(profile(), observed(404)),
        )
        val expecting = profile(
            outcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200, 401, 403, 404), "ok-or-auth")),
        )
        assertEquals(
            ProbeClassification.Matched("ok-or-auth"),
            ProbeOutcomeClassifier.classify(expecting, observed(403)),
        )
    }

    @Test
    fun unexpectedLocationOnFinalStatusIsCatalogMismatch() {
        val result = ProbeOutcomeClassifier.classify(profile(), observed(200, locations = listOf("/somewhere")))
        assertTrue(result is ProbeClassification.CatalogMismatch && result.reason == "LOCATION_ON_FINAL_STATUS")
    }

    @Test
    fun captivePortalSuspectAbortsOnlyWhenAllAttemptsPointAtForeignHosts() {
        val foreign = ProbeClassification.CatalogMismatch("FOREIGN_HOST")
        val path = ProbeClassification.CatalogMismatch("UNEXPECTED_PATH")
        val mixed = listOf(foreign, ProbeClassification.Matched("ok-200"))
        assertTrue(ProbeOutcomeClassifier.suspectCaptivePortal(listOf(foreign, path)))
        assertEquals(false, ProbeOutcomeClassifier.suspectCaptivePortal(mixed))
        assertEquals(false, ProbeOutcomeClassifier.suspectCaptivePortal(emptyList()))
    }
}
