package io.github.firstagentdev.byezapret

/**
 * Built-in probe catalog and its schema validator (WS-R L3; ADR §5.4, lab-architecture
 * «каталог версионирован, встроен в APK, без remote config»).
 *
 * Composition (owner decision 2026-12-22): the YouTube set — www.youtube.com,
 * www.google.com and a googlevideo `rr3---sn-*` host — plus connectivity controls.
 * Calibration record (2026-12-22, runs ws-r-run-2..5 catalog-1 + rerun
 * ws-r-run-1..4 catalog-2; network mapping CONFIRMED by labeled rerun:
 * LTE = blackhole ~64-65 s hangs, Wi-Fi = RST/hang ~3-11 s):
 *  - ctrl-example-200   CALIBRATED: 48/48 observed (200, no Location, 577 B).
 *  - ctrl-gstatic-204   CALIBRATED: 48/48 observed (204, no Location, 0 B).
 *  - google-home-200    CALIBRATED (direct arm): 24/24 observed (200, no
 *                       Location, complete body ~219 KiB < cap).
 *  - yt-home-302-m      CALIBRATED: the observed reachable signature is the
 *                       mobile redirect 302 -> https://m.youtube.com/ (one
 *                       genuine observation on Wi-Fi, 2026-12-22; classified
 *                       FOREIGN_HOST under catalog-2, hence revision 3).
 *  - yt-home-200        ALTERNATIVE (unobserved): final 200 if YouTube serves
 *                       the desktop page directly.
 *  - googlevideo-sn-200 PROVISIONAL: 0 successes still (blocked on every
 *                       network without bypass); the / path may answer 404
 *                       when reachable — refine on the first engine success.
 * Engine-arm evidence is still void in all eight runs (listener refused every
 * via-engine attempt); a working-engine recalibration certifies the remaining
 * signatures. Run reports carry the revision they ran against
 * ([CATALOG_REVISION], real provenance in RealProbeReport.WSR_REAL_PROVENANCE).
 */
internal object ProbeCatalog {

    /** Catalog version; bump on every acceptedOutcomes/content change. */
    const val CATALOG_REVISION: String = "ws-r-probe-catalog-4"

    /** Control scope id; controls witness connectivity, never bypass quality. */
    const val CONTROL_GROUP: String = "control"

    /** Target scope of the YouTube set; controls must not suffix-overlap it. */
    const val TARGET_GROUP: String = "youtube-scope"

    /** Byte cap for READ_TO_CAP probes (aligned with fixture cap discipline). */
    const val BODY_CAP_BYTES: Int = 262_144

    /**
     * The built-in catalog (revision [CATALOG_REVISION]).
     *
     * Outcomes at revision 3: controls, google-home and the yt-home mobile
     * redirect carry observed records (see the calibration record above);
     * yt-home-200 stays an unobserved alternative and googlevideo-sn stays
     * PROVISIONAL until a working-engine recalibration observes them.
     */
    fun builtIn(): List<ProbeTargetProfile> = listOf(
        // Controls (must not suffix-overlap target scope: example.com / gstatic.com).
        ProbeTargetProfile(
            probeId = "ctrl-example-home",
            groupId = CONTROL_GROUP,
            host = "example.com",
            path = "/",
            bodyProfile = ProbeBodyProfile.COMPLETE_SMALL_BODY,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "ctrl-example-200")),
            catalogRevision = CATALOG_REVISION,
        ),
        ProbeTargetProfile(
            probeId = "ctrl-gstatic-204",
            groupId = CONTROL_GROUP,
            host = "www.gstatic.com",
            path = "/generate_204",
            bodyProfile = ProbeBodyProfile.COMPLETE_SMALL_BODY,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(204), "ctrl-gstatic-204")),
            catalogRevision = CATALOG_REVISION,
        ),
        // YouTube set targets (yt calibrated redirect + 200 alternative; googlevideo provisional).
        ProbeTargetProfile(
            probeId = "yt-home",
            groupId = TARGET_GROUP,
            host = "www.youtube.com",
            path = "/",
            bodyProfile = ProbeBodyProfile.READ_TO_CAP,
            acceptedOutcomes = listOf(
                ExpectedHttpOutcome.ExpectedRedirect(setOf(302), setOf("https://m.youtube.com/"), "yt-home-302-m"),
                ExpectedHttpOutcome.FinalStatus(setOf(200), "yt-home-200"),
            ),
            catalogRevision = CATALOG_REVISION,
        ),
        ProbeTargetProfile(
            probeId = "google-home",
            groupId = TARGET_GROUP,
            host = "www.google.com",
            path = "/",
            bodyProfile = ProbeBodyProfile.READ_TO_CAP,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "google-home-200")),
            catalogRevision = CATALOG_REVISION,
        ),
        ProbeTargetProfile(
            probeId = "googlevideo-sn",
            groupId = TARGET_GROUP,
            // Cache names come and go: the previous one stopped resolving. INV11: take live names from the relay journal.
            host = "rr3---sn-4g5e6nzz.googlevideo.com",
            path = "/",
            bodyProfile = ProbeBodyProfile.READ_TO_CAP,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "googlevideo-sn-200")),
            catalogRevision = CATALOG_REVISION,
        ),
    )
}

/** Catalog schema validator (ADR §5.4 + calibration rules). Returns human-readable errors. */
internal object ProbeCatalogValidator {

    fun validate(entries: List<ProbeTargetProfile>): List<String> {
        val errors = mutableListOf<String>()
        val seenProbeIds = HashSet<String>()
        for (entry in entries) {
            if (entry.probeId.isBlank()) errors += "blank probeId"
            if (!seenProbeIds.add(entry.probeId)) errors += "duplicate probeId ${entry.probeId}"
            if (entry.groupId.isBlank()) errors += "${entry.probeId}: blank groupId"
            if (entry.host.isBlank() || entry.host.contains('/') || entry.host.contains(' ')) {
                errors += "${entry.probeId}: invalid host ${entry.host}"
            }
            if (!entry.path.startsWith("/")) errors += "${entry.probeId}: path must be absolute: ${entry.path}"
            if (entry.catalogRevision.isBlank()) errors += "${entry.probeId}: blank catalogRevision"
            if (entry.acceptedOutcomes.isEmpty()) errors += "${entry.probeId}: empty acceptedOutcomes"
            val seenOutcomeIds = HashSet<String>()
            for (outcome in entry.acceptedOutcomes) {
                if (outcome.outcomeId.isBlank()) errors += "${entry.probeId}: blank outcomeId"
                if (!seenOutcomeIds.add(outcome.outcomeId)) {
                    errors += "${entry.probeId}: duplicate outcomeId ${outcome.outcomeId}"
                }
                if (outcome.statuses.isEmpty()) errors += "${entry.probeId}: empty statuses for ${outcome.outcomeId}"
                if (outcome is ExpectedHttpOutcome.ExpectedRedirect) {
                    if (outcome.locations.isEmpty()) {
                        errors += "${entry.probeId}: redirect ${outcome.outcomeId} without locations"
                    }
                    for (location in outcome.locations) {
                        if (!AllowedLocation.isAllowed(location)) {
                            errors += "${entry.probeId}: forbidden location $location"
                        }
                    }
                }
            }
        }
        errors += controlOverlapErrors(entries)
        return errors
    }

    /** Controls must not suffix-overlap any target scope (ADR §5.4 calibration rule). */
    private fun controlOverlapErrors(entries: List<ProbeTargetProfile>): List<String> {
        val errors = mutableListOf<String>()
        val targetSuffixes = entries.filter { it.groupId != ProbeCatalog.CONTROL_GROUP }
            .map { registrableSuffix(it.host) }.toSet()
        for (control in entries.filter { it.groupId == ProbeCatalog.CONTROL_GROUP }) {
            val suffix = registrableSuffix(control.host)
            if (suffix in targetSuffixes) {
                errors += "${control.probeId}: control host ${control.host} suffix-overlaps target scope"
            }
        }
        return errors
    }

    /** Coarse registrable-suffix heuristic (last two labels); hosts are public DNS names here. */
    private fun registrableSuffix(host: String): String {
        val labels = host.lowercase().trimEnd('.').split(".")
        return labels.takeLast(2).joinToString(".")
    }
}
