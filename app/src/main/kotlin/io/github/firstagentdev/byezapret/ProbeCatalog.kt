package io.github.firstagentdev.byezapret

/**
 * Built-in probe catalog and its schema validator (WS-R L3; ADR §5.4, lab-architecture
 * «каталог версионирован, встроен в APK, без remote config»).
 *
 * Composition (owner decision 2026-12-22): the YouTube set — www.youtube.com,
 * www.google.com and a googlevideo `rr3---sn-*` host — plus connectivity controls.
 * Calibration record (2026-12-22, runs ws-r-run-2..5, catalog-1, two network
 * profiles: RST/hang ~4-20s vs blackhole 65-123s; Wi-Fi/LTE mapping pending
 * operator confirmation):
 *  - ctrl-example-200  CALIBRATED: 24/24 observed (200, no Location, 577 B).
 *  - ctrl-gstatic-204  CALIBRATED: 24/24 observed (204, no Location, 0 B).
 *  - google-home-200   CALIBRATED (direct arm): 6/6 observed (200, no Location,
 *                      complete body ~219 KiB < cap).
 *  - yt-home-200       PROVISIONAL: 0 successes (12/12 direct TransportFailure
 *                      on both profiles — blocked without bypass).
 *  - googlevideo-sn-200 PROVISIONAL: 0 successes (12/12 direct TransportFailure).
 * The engine arm was dead in these runs (listener refused: every via-engine
 * attempt failed in 4-11 ms), so engine-side evidence is void and target
 * outcomes for the blocked hosts need a working-engine recalibration.
 * Run reports carry the revision they ran against ([CATALOG_REVISION], real
 * provenance in RealProbeReport.WSR_REAL_PROVENANCE).
 */
internal object ProbeCatalog {

    /** Catalog version; bump on every acceptedOutcomes/content change. */
    const val CATALOG_REVISION: String = "ws-r-probe-catalog-2"

    /** Control scope id; controls witness connectivity, never bypass quality. */
    const val CONTROL_GROUP: String = "control"

    /** Target scope of the YouTube set; controls must not suffix-overlap it. */
    const val TARGET_GROUP: String = "youtube-scope"

    /** Byte cap for READ_TO_CAP probes (aligned with fixture cap discipline). */
    const val BODY_CAP_BYTES: Int = 262_144

    /**
     * The built-in catalog (revision [CATALOG_REVISION]).
     *
     * Outcomes at revision 2: controls and google-home carry observed records
     * (calibrated 2026-12-22, see the calibration record above); yt-home and
     * googlevideo-sn stay PROVISIONAL (blocked on every observed network —
     * their success signatures await a working-engine recalibration).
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
        // YouTube set targets (google-home calibrated; yt/googlevideo provisional).
        ProbeTargetProfile(
            probeId = "yt-home",
            groupId = TARGET_GROUP,
            host = "www.youtube.com",
            path = "/",
            bodyProfile = ProbeBodyProfile.READ_TO_CAP,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "yt-home-200")),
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
            host = "rr3---sn-4g5edndd.googlevideo.com",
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
