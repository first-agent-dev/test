package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.AllowedLocation
import io.github.firstagentdev.byezapret.ExpectedHttpOutcome
import io.github.firstagentdev.byezapret.ProbeBodyProfile
import io.github.firstagentdev.byezapret.ProbeCatalog
import io.github.firstagentdev.byezapret.ProbeCatalogValidator
import io.github.firstagentdev.byezapret.ProbeTargetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-WSR-L3-01 (WS-R L3; ADR §5.4 schema + calibration rules): the built-in
 * catalog is schema-valid, the AllowedLocation grammar accepts only exact
 * relative paths / exact absolute HTTPS URLs (no userinfo, IP, query, fragment,
 * wildcards — self-learning forbidden), and the validator rejects control
 * suffix-overlap with target scopes (V-04 catalog honesty).
 */
class ProbeCatalogTest {

    private fun entry(
        probeId: String = "probe-1",
        groupId: String = ProbeCatalog.TARGET_GROUP,
        host: String = "www.youtube.com",
        outcomes: List<ExpectedHttpOutcome> = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "ok-200")),
    ): ProbeTargetProfile = ProbeTargetProfile(
        probeId = probeId,
        groupId = groupId,
        host = host,
        path = "/",
        bodyProfile = ProbeBodyProfile.READ_TO_CAP,
        acceptedOutcomes = outcomes,
        catalogRevision = ProbeCatalog.CATALOG_REVISION,
    )

    @Test
    fun builtInCatalogIsSchemaValid() {
        val errors = ProbeCatalogValidator.validate(ProbeCatalog.builtIn())
        assertEquals(emptyList<String>(), errors)
        val entries = ProbeCatalog.builtIn()
        assertEquals(5L, entries.size.toLong())
        assertTrue(entries.all { it.catalogRevision == ProbeCatalog.CATALOG_REVISION })
        assertEquals(2L, entries.count { it.groupId == ProbeCatalog.CONTROL_GROUP }.toLong())
        assertEquals(3L, entries.count { it.groupId == ProbeCatalog.TARGET_GROUP }.toLong())
    }

    @Test
    fun allowedLocationAcceptsExactRelativePathAndAbsoluteHttpsUrl() {
        assertTrue(AllowedLocation.isAllowed("/consent"))
        assertTrue(AllowedLocation.isAllowed("/a/b/c"))
        assertTrue(AllowedLocation.isAllowed("https://consent.youtube.com/m"))
        assertTrue(AllowedLocation.isAllowed("https://example.com:8443/x"))
    }

    @Test
    fun allowedLocationRejectsWildcardsUserinfoIpQueryFragmentAndDowngrade() {
        assertEquals(false, AllowedLocation.isAllowed("https://*.youtube.com/"))
        assertEquals(false, AllowedLocation.isAllowed("/pa*th"))
        assertEquals(false, AllowedLocation.isAllowed("https://user@host.example/x"))
        assertEquals(false, AllowedLocation.isAllowed("https://192.0.2.1/x"))
        assertEquals(false, AllowedLocation.isAllowed("https://[2001:db8::1]/x"))
        assertEquals(false, AllowedLocation.isAllowed("https://host.example/x?q=1"))
        assertEquals(false, AllowedLocation.isAllowed("https://host.example/x#f"))
        assertEquals(false, AllowedLocation.isAllowed("http://host.example/x"))
        assertEquals(false, AllowedLocation.isAllowed("//host.example/x"))
    }

    @Test
    fun validatorRejectsDuplicateIdsEmptyOutcomesAndForbiddenLocations() {
        val errors = ProbeCatalogValidator.validate(
            listOf(
                entry(probeId = "p1"),
                entry(probeId = "p1"),
                entry(probeId = "p2", outcomes = emptyList()),
                entry(
                    probeId = "p3",
                    outcomes = listOf(
                        ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("https://*.evil.example/"), "r"),
                    ),
                ),
                entry(probeId = "p4", outcomes = listOf(ExpectedHttpOutcome.FinalStatus(emptySet(), "empty"))),
            ),
        )
        assertTrue(errors.any { it.contains("duplicate probeId p1") })
        assertTrue(errors.any { it.contains("p2: empty acceptedOutcomes") })
        assertTrue(errors.any { it.contains("p3: forbidden location") })
        assertTrue(errors.any { it.contains("p4: empty statuses") })
    }

    @Test
    fun validatorRejectsControlSuffixOverlapWithTargetScope() {
        val errors = ProbeCatalogValidator.validate(
            listOf(
                entry(probeId = "t1", groupId = ProbeCatalog.TARGET_GROUP, host = "rr5---sn-abc.googlevideo.com"),
                entry(probeId = "c1", groupId = ProbeCatalog.CONTROL_GROUP, host = "www.googlevideo.com"),
            ),
        )
        assertTrue(errors.any { it.contains("c1: control host www.googlevideo.com suffix-overlaps") })
    }

    /**
     * TEST-WSR-L3-01 calibration record (2026-12-22, runs ws-r-run-2..5 + labeled
     * rerun): yt-home's observed reachable signature is the mobile redirect
     * 302 -> https://m.youtube.com/ (one genuine observation, Wi-Fi direct); the
     * desktop-200 alternative stays admitted and googlevideo stays provisional.
     */
    @Test
    fun builtInCatalogCarriesCalibratedYoutubeSignatures() {
        assertEquals("ws-r-probe-catalog-4", ProbeCatalog.CATALOG_REVISION)
        val yt = ProbeCatalog.builtIn().first { it.probeId == "yt-home" }
        assertEquals(
            listOf(
                ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("https://m.youtube.com/"), "yt-home-302-m"),
                ExpectedHttpOutcome.FinalStatus(setOf(200), "yt-home-200"),
            ),
            yt.acceptedOutcomes,
        )
        val googlevideo = ProbeCatalog.builtIn().first { it.probeId == "googlevideo-sn" }
        assertEquals(
            listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "googlevideo-sn-200")),
            googlevideo.acceptedOutcomes,
        )
    }
}
