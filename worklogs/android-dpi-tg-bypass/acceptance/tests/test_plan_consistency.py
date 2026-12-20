"""Executable checks for the planning artifacts only (not app behavior)."""
import hashlib
import json
from pathlib import Path
import re
import sys
import unittest

ROOT = Path(__file__).resolve().parents[4]
PROJECT = ROOT / "worklogs" / "android-dpi-tg-bypass"
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

from summarize_jvm_test_results import discover_source_test_methods  # noqa: E402


def manifest_selectors(profile_name: str = "full") -> tuple[str, ...]:
    document = json.loads((ROOT / ".github" / "android-acceptance-manifest.json").read_text(encoding="utf-8"))
    selectors = {entry["id"]: entry["selector"] for entry in document["selectors"]}
    profile = document["profiles"][profile_name]
    return tuple(selectors[selector_id] for selector_id in profile["selector_ids"])

LEDGER_ENTRY_RE = re.compile(r"^E(\d+)\s+(FACT|DERIVED|LOOKUP|GUESS|FAILED|GAP|PRESERVE|DECIDED)\b", re.MULTILINE)


def ledger_entry_ids(text: str) -> list[int]:
    return [int(match.group(1)) for match in LEDGER_ENTRY_RE.finditer(text)]


def ledger_append_is_valid(text: str) -> bool:
    ids = ledger_entry_ids(text)
    tail = ids[-25:]
    return (
        "append-only: true" in text.split("---", 2)[1]
        and len(ids) == len(set(ids))
        and len(tail) == len(set(tail))
        and tail == sorted(tail)
    )


class PlanConsistency(unittest.TestCase):
    def test_historical_research_artifacts_present(self):
        required = [
            PROJECT / "roadmap.md",
            PROJECT / "notes" / "invariants-and-contracts.md",
            PROJECT / "notes" / "open-questions.md",
            PROJECT / "notes" / "research-three-projects.md",
            PROJECT / "ledger.md",
        ]
        for path in required:
            with self.subTest(path=path):
                self.assertTrue(path.is_file(), f"missing planning artifact: {path}")
        ledger = (PROJECT / "ledger.md").read_text(encoding="utf-8")
        for entry in range(1, 16):
            self.assertRegex(ledger, rf"(?m)^E{entry}\s")

    def test_gradle_wrapper_is_pinned_to_ci_version_and_has_windows_entrypoint(self):
        properties = (ROOT / "gradle" / "wrapper" / "gradle-wrapper.properties").read_text(encoding="utf-8")
        self.assertIn("gradle-9.6.0-bin.zip", properties)
        self.assertTrue((ROOT / "gradlew.bat").is_file())
        self.assertTrue((ROOT / "gradlew").is_file())
        wrapper_jar = ROOT / "gradle" / "wrapper" / "gradle-wrapper.jar"
        self.assertTrue(wrapper_jar.is_file())
        self.assertEqual(
            hashlib.sha256(wrapper_jar.read_bytes()).hexdigest(),
            "497c8c2a7e5031f6aa847f88104aa80a93532ec32ee17bdb8d1d2f67a194a9c7",
            "pin the official Gradle 9.6.0 wrapper bootstrap JAR",
        )

    def test_ledger_appends_are_typed_unique_and_monotonic_at_tail(self):
        ledger = (PROJECT / "ledger.md").read_text(encoding="utf-8")
        self.assertTrue(ledger_append_is_valid(ledger), "ledger append violates append-only ID/type contract")
        self.assertGreaterEqual(len(ledger_entry_ids(ledger)), 25)

    def test_ledger_append_contract_rejects_duplicate_or_out_of_order_tail(self):
        valid = "---\nappend-only: true\n---\nE1 FACT first\nE2 GAP second\n"
        self.assertTrue(ledger_append_is_valid(valid))
        self.assertFalse(ledger_append_is_valid(valid + "E2 FACT duplicate\n"))
        self.assertFalse(ledger_append_is_valid(valid + "E4 FACT later\nE3 GAP out of order\n"))

    def test_roadmap_metadata_and_increment_links_resolve(self):
        roadmap = (PROJECT / "roadmap.md").read_text(encoding="utf-8")
        self.assertIn("Plan-Format: AI-NATIVE-PLAN-V2", roadmap)
        self.assertIn("Roadmap-ID: RM-android-bypass", roadmap)
        for rel in re.findall(r"\]\((increments/increment-[^)]+\.md)\)", roadmap):
            self.assertTrue((PROJECT / rel).is_file(), f"unresolved increment link: {rel}")
        for path in sorted((PROJECT / "increments").glob("increment-*.md")):
            text = path.read_text(encoding="utf-8")
            self.assertIn("Plan-Format: AI-NATIVE-PLAN-V2", text, path.name)
            self.assertIn("Roadmap-ID: RM-android-bypass", text, path.name)

    def test_i06_active_roadmap_adr_and_mechanical_i07_outline_are_aligned(self):
        roadmap = (PROJECT / "roadmap.md").read_text(encoding="utf-8")
        plan_path = PROJECT / "increments" / "increment-06-telemetry-lab-and-staged-apply.md"
        former_path = PROJECT / "increments" / "increment-07-ux-automation-and-release.md"
        adr_path = PROJECT / "notes" / "adr-0001-lab-strategy-search-and-telemetry.md"
        self.assertTrue(plan_path.is_file())
        self.assertTrue(former_path.is_file())
        self.assertFalse((PROJECT / "increments" / "increment-06-ux-automation-and-release.md").exists())
        plan = plan_path.read_text(encoding="utf-8")
        former = former_path.read_text(encoding="utf-8")
        adr = adr_path.read_text(encoding="utf-8")
        self.assertIn("active-increment: RM-android-bypass-I06", roadmap)
        self.assertIn("## Active increment: I06", roadmap)
        self.assertNotIn("## Active increment: I05", roadmap)
        self.assertIn("status: ACTIVE", plan.split("---", 2)[1])
        self.assertIn("Increment-ID: RM-android-bypass-I07", former.split("---", 2)[1])
        self.assertIn("status: OUTLINED", former.split("---", 2)[1])
        self.assertIn("RM-android-bypass-I06", former.split("---", 2)[1])
        self.assertIn("Mechanical rename notice", former)
        for prefix in ("CT-I06-", "TEST-I06-", "STEP-I06-", "SLICE-I06-"):
            self.assertNotIn(prefix, former, f"former outline retained active-I06 identifier {prefix}")
        self.assertIn("**Версия ADR:** 1.4", adr)
        self.assertIn("2026-12-19 (repository-effective date)", adr)
        self.assertIn("increment-06-telemetry-lab-and-staged-apply.md", adr)
        self.assertIn("increment-07-ux-automation-and-release.md", adr)
        self.assertNotIn("increment-06-ux-automation-and-release.md", adr)
        self.assertIn("canonical-adr: ../notes/adr-0001-lab-strategy-search-and-telemetry.md", plan)
        root_readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("**Active increment I06:**", root_readme)
        self.assertNotIn("**Active increment I02:**", root_readme)
        questions = (PROJECT / "notes" / "open-questions.md").read_text(encoding="utf-8")
        self.assertNotIn("I06 per-app routing CTs", questions)
        self.assertIn("DEFERRED TO I07", questions)

    def test_i06_contract_traceability_exact_selectors_and_mutations_are_complete(self):
        plan = (PROJECT / "increments" / "increment-06-telemetry-lab-and-staged-apply.md").read_text(encoding="utf-8")
        contracts = re.findall(
            r"^- (CT-I06-([\d.]+)) \[(FUNCTIONAL|CONSTRAINT|PRESERVATION)\] INV: (INV\d) — .+$",
            plan,
            re.MULTILINE,
        )
        self.assertTrue(contracts, "no parseable I06 contracts")
        primary_inv = {ct: inv for ct, _, _, inv in contracts}
        self.assertEqual(len(primary_inv), len(contracts), "duplicate I06 CT definition")
        self.assertEqual({number.split(".")[0] for _, number, _, _ in contracts}, {"1", "2", "3", "4", "5"})

        rows = re.findall(
            r"^\| (CT-I06-[\d.]+) \| (INV\d) \| (TEST-I06-[^ |]+(?: / [^|]+)?) \| ([^|]+?) \| (.+) \|$",
            plan,
            re.MULTILINE,
        )
        self.assertTrue(rows, "no parseable I06 traceability rows")
        test_ids = [test_cell.strip() for _, _, test_cell, _, _ in rows]
        self.assertEqual(len(test_ids), len(set(test_ids)), "duplicate I06 TEST-ID")
        primary_jvm = {}
        for ct, inv, test_cell, layer, evidence in rows:
            test_id = test_cell.strip()
            self.assertIn(ct, primary_inv, f"{test_id} maps to unknown {ct}")
            self.assertEqual(inv, primary_inv[ct], f"{ct} changed its primary INV across layers")
            number = ct.removeprefix("CT-I06-")
            base_id = test_id.split(" / ", 1)[0]
            self.assertRegex(base_id, rf"^TEST-I06-{re.escape(number)}(?:-[AD])?$")
            if layer.strip() == "JVM TDD":
                self.assertEqual(base_id, f"TEST-I06-{number}")
                self.assertNotIn(number, primary_jvm, f"multiple primary JVM tests for {ct}")
                match = re.fullmatch(r"`([A-Za-z][A-Za-z0-9]*)#([A-Za-z][A-Za-z0-9_]*)`", evidence.strip())
                self.assertIsNotNone(match, f"{test_id} must declare one exact Class#method selector")
                primary_jvm[number] = match.groups()
            elif base_id.endswith("-A"):
                match = re.search(r"`([A-Za-z][A-Za-z0-9]*)#([A-Za-z][A-Za-z0-9_]*)`", evidence)
                self.assertIsNotNone(match, f"{test_id} lacks exact Android Class#method selector")
        self.assertEqual(set(primary_jvm), {number for _, number, _, _ in contracts}, "every I06 CT needs one primary JVM selector")
        for slice_number in ("1", "2", "3", "4", "5"):
            self.assertIn(f"### SLICE-I06-{slice_number}", plan)
            self.assertIn(f"**ALLOWED FILES (Slice {slice_number}", plan)
        for token in (":app:testDebugUnitTest --tests", "summarize_jvm_test_results.py", "FULL_TEST_SELECTORS", "summarize_android_test_results.py"):
            self.assertIn(token, plan)

        mutations = re.findall(r"^- (CT-I06-[\d.]+) \| (TEST-I06-[^|]+) \| SITE: (.+) \| KILL: (.+)$", plan, re.MULTILINE)
        mutation_cts = [row[0] for row in mutations]
        self.assertEqual(len(mutation_cts), len(set(mutation_cts)), "duplicate I06 mutation row")
        self.assertEqual(set(mutation_cts), set(primary_inv), "every I06 CT needs producer + caller/EDGE mutation target")

        # F4 close-out (CT-I06-1.7 prompt export flush): the durable snapshot is
        # flushed before a report is built — android caller edge (JVM covers flush()).
        diagnostics = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "DiagnosticsActivity.kt").read_text(encoding="utf-8")
        controller_block = diagnostics.split("internal class DiagnosticsController", 1)[1].split("/** Android-only", 1)[0]
        report_block = controller_block.split("fun report()", 1)[1].split("fun clear()", 1)[0]
        self.assertIn("journal.flush()", report_block, "CT-I06-1.7 prompt export flush must be wired before the report is built")
        self.assertLess(report_block.index("journal.flush()"), report_block.index("DiagnosticReportExporter.build"))

    def test_i06_diagnostics_storage_share_and_view_use_adr_paths(self):
        """CT-I06-1.7/1.8/1.9: mechanically guard the selected Android boundary contracts."""
        kotlin = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        telemetry = (kotlin / "DpiTelemetry.kt").read_text(encoding="utf-8")
        journal = (kotlin / "DpiTelemetryJournal.kt").read_text(encoding="utf-8")
        activity = (kotlin / "DiagnosticsActivity.kt").read_text(encoding="utf-8")
        reducer = (kotlin / "DiagnosticsUiReducer.kt").read_text(encoding="utf-8")
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        paths_file = ROOT / "app/src/main/res/xml/diagnostics_share_paths.xml"
        layout_file = ROOT / "app/src/main/res/layout/activity_diagnostics.xml"
        strings = (ROOT / "app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
        journey = (ROOT / "app/src/androidTest/java/dev/firstagent/androidbypass/acceptance/DpiDiagnosticsAcceptanceTest.kt").read_text(encoding="utf-8")

        self.assertIn("FileTelemetryPersistence", telemetry)
        self.assertIn("noBackupFilesDir", telemetry)
        self.assertNotIn("TelemetryPrefsPersistence", journal)
        self.assertNotIn("getSharedPreferences", telemetry)
        self.assertIn('implementation("androidx.core:core:1.15.0")', gradle)
        self.assertIn('android:name="androidx.core.content.FileProvider"', manifest)
        self.assertIn('android:authorities="${applicationId}.diagnostics"', manifest)
        self.assertIn('android:exported="false"', manifest.split('android:name="androidx.core.content.FileProvider"', 1)[1].split("</provider>", 1)[0])
        self.assertIn('android:grantUriPermissions="true"', manifest.split('android:name="androidx.core.content.FileProvider"', 1)[1].split("</provider>", 1)[0])
        self.assertIn('android:name="android.support.FILE_PROVIDER_PATHS"', manifest)
        self.assertNotIn(".DiagnosticsShareProvider", manifest)
        self.assertFalse((kotlin / "DiagnosticsShareProvider.kt").exists(), "the bespoke content provider is retired")
        self.assertTrue(paths_file.is_file(), "FileProvider must have an explicit XML path allowlist")
        paths = paths_file.read_text(encoding="utf-8")
        self.assertRegex(paths, r'<cache-path\s+name="diagnostics"\s+path="diagnostic_reports/"')
        self.assertIn("FileProvider.getUriForFile", activity)
        self.assertIn("FLAG_GRANT_READ_URI_PERMISSION", activity)
        self.assertIn("Intent.ACTION_CREATE_DOCUMENT", activity)
        self.assertNotIn('scheme("content")', activity, "content URIs must be issued by AndroidX FileProvider")
        self.assertNotIn("file://", activity)
        self.assertTrue(layout_file.is_file(), "Diagnostics renders from its resource layout")
        activity_view = activity.split("class DiagnosticsActivity", 1)[1].split("/** Report orchestration", 1)[0]
        for name in (
            "diagnostics_preview_button", "diagnostics_copy_button", "diagnostics_save_button",
            "diagnostics_share_button", "diagnostics_clear_button", "diagnostics_body",
        ):
            self.assertIn(f'@+id/{name}', layout_file.read_text(encoding="utf-8"))
        for name in (
            "diagnostics_export_disclosure", "diagnostics_preview_button", "diagnostics_copy_button",
            "diagnostics_save_button", "diagnostics_share_button", "diagnostics_clear_button",
            "diagnostics_clear_title", "diagnostics_clear_message", "diagnostics_clear_confirm",
        ):
            self.assertRegex(strings, rf'<string name="{re.escape(name)}">')
        self.assertLessEqual(len(activity_view.splitlines()), 250, "DiagnosticsActivity stays within the Views-layer cap")
        self.assertNotIn('text = "', activity_view, "Diagnostics display copy belongs in resources")
        self.assertNotIn("FileOutputStream", activity_view, "cache/file writes belong to the export action seam")
        self.assertNotIn("journal.flush()", activity_view, "the Activity delegates report fencing to its controller")
        self.assertIn("journal.flush()", activity, "controller must fence pending telemetry before projection")
        for behavior in (
            "FLAG_GRANT_READ_URI_PERMISSION", "ACTION_CREATE_DOCUMENT", "primaryClip",
            "CANARY-SECRET", "votesForStrategy", "SessionStateStore.KEY_SESSION_STATE_JSON",
            "previousClip", "Copy preserves the user's vote", "the user's vote survives Clear",
            "restorePreferences", "restoreVote", "clearReportCache",
        ):
            self.assertIn(behavior, journey, f"Android journey must behaviorally cover {behavior}")

    def test_i06_runtime_metrics_and_vote_outcomes_reach_their_real_producers(self):
        """CT-I06-1.3/1.5/1.6/1.7/1.10: android-side caller edges only.

        Pure-owner behavior is covered by real JVM tests (rule 6: behavior first,
        pins removed with the covering test in the same change):
          - segment totals seal + scheduling-gap close: TelemetryAttributionCoordinatorTest
            (neverMixesStartingRunOldLineOrSwitchGapVotes);
          - vote builder mutation/CLEARED mapping: DpiFeedbackStoreTest (acceptedUserVoteEvent);
          - switch lifecycle phases incl. ROLLBACK_STARTED/ROLLBACK_PENDING: EngineOrchestratorTest;
          - TG outcome privacy/stale-generation mapping: TgAttemptTelemetryTest;
          - rx-zero pairing/idempotency: RxZeroWindowDetectorTest (same-segment windows).
        String pins remain only for VpnModeService/MainActivity caller edges that have
        no JVM layer yet (instrumentation candidates).
        """
        vpn = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/VpnModeService.kt").read_text(encoding="utf-8")
        tg_relay = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TgRelayService.kt").read_text(encoding="utf-8")
        telemetry = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetry.kt").read_text(encoding="utf-8")
        detector = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/RxZeroWindowDetector.kt").read_text(encoding="utf-8")
        event_identity = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TelemetryEvent.kt").read_text(encoding="utf-8")
        exporter = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/DiagnosticReportExporter.kt").read_text(encoding="utf-8")
        detector_test = (ROOT / "app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/RxZeroWindowDetectorTest.kt").read_text(encoding="utf-8")
        exporter_test = (ROOT / "app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/DiagnosticReportExporterTest.kt").read_text(encoding="utf-8")
        # Guard the real caller edges in addition to the pure sampler/aggregator tests:
        # accepted owner-stamped HEV deltas must survive tuple construction and close rows.
        self.assertTrue("val telemetryDelta = telemetryProbeSample?.delta" in vpn, "HEV sample delta is retained")
        self.assertTrue("DpiTelemetry.recordHevDelta(telemetryDelta, telemetrySegmentAtProbeStart!!)" in vpn, "HEV delta is recorded with its source segment")
        self.assertTrue("telemetrySegmentAtProbeStart == DpiTelemetry.currentSegmentId()" in vpn, "late segment callbacks are discarded")
        # CT-I06-1.6: gaps/rebases/reset pair an open window with a voided ENDED edge;
        # per-window txIds keep distinct same-segment observations from coalescing.
        self.assertIn("closeWindow(nowMs, RxZeroWindowVoidReason.REBASE)", detector)
        self.assertIn("closeWindow(nowMs, RxZeroWindowVoidReason.GAP)", detector)
        self.assertIn("private fun closeRxZeroWindowForGap", vpn)
        self.assertIn("recordRxZeroEdge(rxZeroDetector.onGap(nowMs)", vpn)
        self.assertIn("private fun resetRxZeroWindow", vpn)
        self.assertIn("recordRxZeroEdge(rxZeroDetector.reset(nowMs)", vpn)
        self.assertIn("rxZeroWindowTelemetryEvent(", vpn)
        self.assertIn("rxZeroWindowTxId(edgeRunId, edgeSegmentId, event.startedAtMs)", vpn)
        self.assertIn("RxZeroPhase.ENDED -> rxZeroWindowContext ?: return", vpn)
        self.assertIn("txId = window.txId", vpn)
        self.assertIn("RxZeroPhase.STARTED -> rxZeroWindowContext = window", vpn)
        self.assertIn("put(\"voided\", it.name)", detector)
        self.assertIn("rx-zero window has its own txId", event_identity)
        self.assertIn("\"voided\" to setOf(\"GAP\", \"REBASE\", \"RESET\")", exporter)
        for contract in (
            "RxZeroWindowVoidReason.GAP", "RxZeroWindowVoidReason.REBASE", "RxZeroWindowVoidReason.RESET",
            "replayed edge of one window coalesces", "a second window in the same segment remains observable",
            "replay of one window edge coalesces in the journal", "two paired windows remain in the journal",
        ):
            self.assertIn(contract, detector_test, f"RX-zero JVM coverage must pin {contract}")
        self.assertIn("\"voided\" to \"GAP\"", exporter_test)
        self.assertIn("\"voided\" to \"REBASE\"", exporter_test)
        self.assertIn("\"voided\" to \"RESET\"", exporter_test)
        # CT-I06-1.10: the real TG terminal-summary callback must fence the pure mapper
        # with the current relay generation before offering typed telemetry.
        tg_summary_hop = tg_relay.split("val summary = relaySession.handle(client)", 1)[1].split(
            "val line = TgSessionLog.formatLine(", 1
        )[0]
        self.assertIn("tgAttemptOutcomeEvent(", tg_summary_hop)
        self.assertIn("relayGeneration = generation", tg_summary_hop)
        self.assertIn("expectedGeneration = activeGeneration", tg_summary_hop)
        self.assertIn("if (telemetryEvent != null)", tg_summary_hop)
        self.assertIn("DpiTelemetry.sink(applicationContext).offer(telemetryEvent)", tg_summary_hop)
        self.assertNotIn("DpiFeedbackStore", tg_summary_hop)
        self.assertNotIn("DpiStrategyLadder", tg_summary_hop)
        for key in ("txPackets", "txBytes", "rxPackets", "rxBytes", "sampleCount"):
            self.assertTrue(f'"{key}" to totals.' in telemetry, f"segment close carries {key}")
        # The journal event must be built from the accepted toggle result, not requested vote.
        vote_caller = telemetry.split("fun recordAcceptedVote(", 1)[1].split("\n    }", 1)[0]
        self.assertTrue("acceptedUserVoteEvent(" in vote_caller, "persisted vote result reaches telemetry builder")
        self.assertTrue("if (!outcome.persisted) return" in vote_caller, "failed persistence emits no vote event")
        for filename in ("MainActivity.kt", "VpnModeService.kt"):
            caller = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret" / filename).read_text(encoding="utf-8")
            self.assertTrue("record.strategyHash.take(12)" in caller, f"{filename} forwards vote config alias")

    def test_i05_is_frozen_and_transferred_telemetry_is_not_backmarked_pass(self):
        i05_path = PROJECT / "increments" / "increment-05-auto-pick-and-autoswitch.md"
        i05 = i05_path.read_text(encoding="utf-8")
        # Product-owner freeze at I06 activation; change only after an explicit decision reversing that freeze.
        self.assertEqual(hashlib.sha256(i05_path.read_bytes()).hexdigest(), "2200b6cc291554cb98feafc74391ee20240412629aead7111d79928a701dff03")
        self.assertIn("- [ ] **STEP-I05-4.2:**", i05)
        self.assertIn("- [ ] **STEP-I05-4.3:**", i05)
        plan = (PROJECT / "increments" / "increment-06-telemetry-lab-and-staged-apply.md").read_text(encoding="utf-8")
        adr = (PROJECT / "notes" / "adr-0001-lab-strategy-search-and-telemetry.md").read_text(encoding="utf-8")
        for text in (plan, adr):
            self.assertIn("TRANSFERRED / NOT RUN", text)
            self.assertIn("CT-I05-4.1", text)
            self.assertIn("STEP-I05-4.2", text)
            self.assertIn("STEP-I05-4.3", text)
        for finding in ("F1", "F2", "F3", "F4", "F5"):
            self.assertRegex(adr, rf"\| \*\*{finding}\b")
        self.assertIn("data class TunnelEpoch(", adr)
        self.assertIn("sealed interface GroupActionRef", adr)
        self.assertIn("REJECTED AS ADR DEFECT / VERDICT UPHELD", adr)
        self.assertIn("не подменяются молчаливым решением архитектора", adr)
        research = (PROJECT / "notes" / "research-nonroot-android-vpn-telemetry.md").read_text(encoding="utf-8")
        self.assertNotIn("zeroed in `hev_socks5_tunnel_init`", research)
        self.assertNotIn("Counters zero at `hev_socks5_tunnel_init`", research)
        self.assertIn("hev_socks5_tunnel_fini()", research)

    def test_i02_ct_and_test_traceability_is_one_to_one(self):
        text = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        ct_rows = re.findall(
            r"^- (CT-I02-[\w.-]+) \[(FUNCTIONAL|CONSTRAINT|PRESERVATION)\] INV: (INV\w+) — .+$",
            text,
            re.MULTILINE,
        )
        self.assertTrue(ct_rows, "no parseable I02 contracts")
        ct_ids = [row[0] for row in ct_rows]
        self.assertEqual(len(ct_ids), len(set(ct_ids)), "duplicate I02 CT IDs")

        test_rows = re.findall(
            r"^\| (TEST-I02-[\w.-]+) \| (CT-I02-[\w.-]+) \| `([^`]+)` \| .+\|$",
            text,
            re.MULTILINE,
        )
        self.assertTrue(test_rows, "no parseable I02 acceptance rows")
        test_ids = [row[0] for row in test_rows]
        self.assertEqual(len(test_ids), len(set(test_ids)), "duplicate I02 TEST IDs")
        mapped_cts = [row[1] for row in test_rows]
        self.assertTrue(set(mapped_cts).issubset(set(ct_ids)), "test maps to unknown CT")
        self.assertEqual(set(mapped_cts), set(ct_ids), "a CT has no acceptance test")
        for test_id, _, selector in test_rows:
            self.assertRegex(
                selector,
                r"^(?:(?:\./gradlew|gradle) :app:(?:testDebugUnitTest --tests '[\w.]+'|connectedDebugAndroidTest -Pandroid\.testInstrumentationRunnerArguments\.class='[\w.]+#[A-Za-z0-9_]+')|PYTHONPATH=(?:\.github/scripts:)?worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest (?:test_android_acceptance_runner(?:\.AndroidAcceptanceRunnerTest\.test_workflow_helper_preserves_selectors_logcat_and_exit_status)?|test_gradle_diagnostics|test_android_test_result_summarizer|test_hev_smoke_mutations|test_vpn_acceptance_mutations|test_android_target_state|test_android_test_result_merge|test_local_toolchain_discovery|test_plan_consistency(?:\.PlanConsistency\.test_lifecycle_persistence_failures_never_report_a_false_ready_or_stopped_outcome)?))$",
                test_id,
            )
            self.assertIn(test_id, text.split("STEP-EXIT-CHECKS:", 1)[1], f"{test_id} is not connected to a step exit check")
        for ct_id in ct_ids:
            self.assertIsNotNone(
                re.search(rf"^- {re.escape(ct_id)} \| TEST-I02-[^|]+ \| SITE:", text, re.MULTILINE),
                f"{ct_id} lacks a producer/EDGE kill target",
            )

    def test_vpn_service_uses_android_active_vpn_foreground_type(self):
        manifest = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
        service = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "VpnModeService.kt").read_text(encoding="utf-8")
        vpn_block = manifest.split('android:name=".VpnModeService"', 1)[1].split("</service>", 1)[0]
        self.assertIn('android:foregroundServiceType="systemExempted"', vpn_block)
        self.assertIn('tools:ignore="ForegroundServicePermission"', vpn_block,
                      "active VPN eligibility is not represented by this lint rule's exact-alarm heuristic")
        self.assertNotIn("PROPERTY_SPECIAL_USE_FGS_SUBTYPE", vpn_block)
        self.assertIn("android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED", manifest)
        self.assertNotIn("android.permission.SCHEDULE_EXACT_ALARM", manifest)
        self.assertNotIn("android.permission.USE_EXACT_ALARM", manifest)
        self.assertIn("ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED", service)
        proxy_block = manifest.split('android:name=".ByedpiEngineService"', 1)[1].split("</service>", 1)[0]
        self.assertIn('android:foregroundServiceType="specialUse"', proxy_block)
        self.assertIn("User-started local ByeDPI proxy engine", proxy_block,
                      "the separate Proxy service continues to declare its actual special-use reason")

    def test_unsupported_cli_rejection_checks_persisted_last_good_with_mutant_witness(self):
        source = (
            ROOT
            / "app"
            / "src"
            / "androidTest"
            / "java"
            / "dev"
            / "firstagent"
            / "androidbypass"
            / "acceptance"
            / "DpiPresetAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        selector = source.split("fun rejectIpSetAndUnknownFlagsWithoutChangingActivePreset()", 1)[1].split("private fun awaitActiveStrategy", 1)[0]

        def checks_persisted_rejection(candidate: str) -> bool:
            # Q67 staging (E450): a stopped selection writes no session state, so the
            # before/after witness reads the live key around the rejection and proves
            # rejected CLI leaves the persisted last-good untouched.
            return (
                'val priorPersistedState = configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null)' in candidate
                and "priorPersistedState,\n                    configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null)" in candidate
                and "staged, not persisted" in candidate
            )

        self.assertTrue(checks_persisted_rejection(selector))
        mutant = selector.replace(
            "priorPersistedState,\n                    configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null)",
            "mutation: omitted persisted state comparison",
            1,
        )
        self.assertFalse(checks_persisted_rejection(mutant))

    def test_stopped_stage_rejection_checks_unchanged_session_state_with_mutant_witness(self):
        source = (
            ROOT
            / "app"
            / "src"
            / "androidTest"
            / "java"
            / "dev"
            / "firstagent"
            / "androidbypass"
            / "acceptance"
            / "DpiConfigAcceptanceTest.kt"
        ).read_text(encoding="utf-8")

        def checks_stage_contract(candidate: str) -> bool:
            # Q67 staging (E450): the retired persist-fault seam is replaced by the
            # stopped-stage + malformed-rejection contract — the tap must not write
            # session state, and a malformed CLI rejection must leave the staged
            # preview and the persisted last-good untouched.
            return (
                "staged, not persisted" in candidate
                and "Malformed rejection must not change the staged preview" in candidate
                and "Malformed rejection must not write the session state (SSOT key)" in candidate
                and 'putString("fault"' not in candidate
            )

        self.assertTrue(checks_stage_contract(source))
        mutant = source.replace(
            "Malformed rejection must not write the session state (SSOT key)",
            "mutation: omitted persisted state witness",
            1,
        )
        self.assertFalse(checks_stage_contract(mutant))

    def test_hostlist_rejection_checks_persisted_last_good_arguments_with_mutant_witness(self):
        source = (
            ROOT
            / "app"
            / "src"
            / "androidTest"
            / "java"
            / "dev"
            / "firstagent"
            / "androidbypass"
            / "acceptance"
            / "DpiDataAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        selector = source.split("fun composeDomainsAndRejectUnsupportedEntries()", 1)[1].split("\n    /**", 1)[0]

            # E384: the witness reads through the SSOT helper readPersistedSessionArgv
            # (session_state_json); the legacy last_good_argv_json key stays dead.
        def checks_persisted_rejection(candidate: str) -> bool:
            return (
                "val priorPersistedArgv = readPersistedSessionArgv(context)" in candidate
                and "priorPersistedArgv.isNotEmpty()" in candidate
                and "priorPersistedArgv,\n                    readPersistedSessionArgv(context)," in candidate
            )

        self.assertTrue(checks_persisted_rejection(selector))
        persisted_mutant = selector.replace(
            "priorPersistedArgv,\n                    readPersistedSessionArgv(context),",
            "mutation: omitted persisted state comparison",
            1,
        )
        self.assertFalse(checks_persisted_rejection(persisted_mutant))

    def test_proxy_acceptance_observes_exact_fixture_request_and_response_with_mutant_witnesses(self):
        source = (
            ROOT
            / "app"
            / "src"
            / "androidTest"
            / "java"
            / "dev"
            / "firstagent"
            / "androidbypass"
            / "acceptance"
            / "DpiProxyAcceptanceTest.kt"
        ).read_text(encoding="utf-8")
        self.assertIn("private class HttpFixture", source)

        def oracle_is_complete(candidate: str) -> bool:
            fixture_source = candidate.split("private class HttpFixture", 1)[1]
            return (
                candidate.count("fixture.assertObservedExpectedHealthRequest()") == 2
                and candidate.count("HttpFixture.EXPECTED_RESPONSE, response") == 2
                and 'requestLine == HEALTH_REQUEST' in fixture_source
                and '"Host: fixture" in requestLines' in fixture_source
                and '"Connection: close" in requestLines' in fixture_source
                and "requestHeadersTerminated" in fixture_source
                and "requestLines.firstOrNull()" in fixture_source
            )

        self.assertTrue(oracle_is_complete(source))
        weak_response_mutant = source.replace(
            'HttpFixture.EXPECTED_RESPONSE, response)',
            '"fixture-ok", response.orEmpty().takeLast(10))',
            1,
        )
        self.assertFalse(oracle_is_complete(weak_response_mutant))
        wrong_request_mutant = source.replace(
            "requestLine == HEALTH_REQUEST",
            "requestLine != HEALTH_REQUEST",
            1,
        )
        self.assertFalse(oracle_is_complete(wrong_request_mutant))

    def test_vpn_probe_uses_visible_test_uid_activity_not_background_service(self):
        manifest = (ROOT / "app" / "src" / "androidTest" / "AndroidManifest.xml").read_text(encoding="utf-8")
        app_manifest = (ROOT / "app" / "src" / "main" / "AndroidManifest.xml").read_text(encoding="utf-8")
        test_source = (ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "DpiVpnAcceptanceTest.kt").read_text(encoding="utf-8")
        probe = (ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "VpnTrafficProbeActivity.java").read_text(encoding="utf-8")

        self.assertIn("android.permission.ACCESS_LOCAL_NETWORK", app_manifest)
        self.assertIn('pm grant $targetPackage $permission', test_source)
        self.assertIn('appops set $targetPackage ACCESS_LOCAL_NETWORK allow', test_source)
        self.assertIn("targetContext.checkSelfPermission(permission)", test_source)
        self.assertIn("VpnTrafficProbeActivity", manifest)
        self.assertIn('android:exported="true"', manifest)
        self.assertIn('android:permission="android.permission.DUMP"', manifest)
        self.assertNotIn("VpnTrafficProbeService", manifest + test_source)
        self.assertNotIn("testContext.startService(", test_source)
        self.assertIn('am start -W -n $component', test_source)
        self.assertIn("Context.RECEIVER_EXPORTED", test_source)
        self.assertIn('@SuppressLint("UnspecifiedRegisterReceiverFlag")', test_source)
        self.assertIn("assertProbeUsesExpectedUid(probe)", test_source)
        self.assertIn("EXTRA_VPN_BEFORE", test_source)
        self.assertIn("EXTRA_VPN_AFTER", test_source)
        self.assertIn("EXTRA_FOREGROUND_AT_START", test_source)
        self.assertIn("EXTRA_FOREGROUND_AFTER", test_source)
        self.assertIn("resumed && windowFocused", probe)
        self.assertIn("onWindowFocusChanged", probe)
        self.assertIn("probeStarted.compareAndSet(false, true)", probe)
        self.assertIn('return "/vpn-check".equals(path) || "/not-vpn-check".equals(path);', probe)
        self.assertIn("new Socket()", probe, "use the test UID's normal default-network routing")
        self.assertNotIn("Network.getSocketFactory", probe, "do not bind around the UID routing oracle")
        self.assertIn("REQUEST_TIMEOUT_MS = 8_000L", probe)
        self.assertIn("MAX_RESPONSE_BYTES = 16 * 1024", probe)
        self.assertIn("EXTRA_PHASE", probe)
        self.assertIn('phase.set("socket-connect")', probe)
        self.assertIn('phase.set("http-write")', probe)
        self.assertIn('phase.set("http-read")', probe)
        self.assertIn("describeProbe(probe)", test_source)
        self.assertIn('runTestUidHttpProbe("/not-vpn-check")', test_source)
        self.assertIn("worker.shutdownNow()", probe)
        self.assertIn("socket.close()", probe)
        self.assertIn("setPackage(APP_PACKAGE)", probe, "return results to the target-process instrumentation receiver")
        self.assertIn("instrumentation.targetContext", test_source)
        self.assertIn("resultContext.registerReceiver(receiver, filter", test_source)
        self.assertIn("resultContext.unregisterReceiver(receiver)", test_source)
        self.assertIn("testContext", test_source, "the probe component and UID remain the test APK")

    def test_proxy_stop_dispatch_is_not_gated_by_activity_local_start_state(self):
        # STEP-I05-2.2 (stale-pin clause, E326/E329): the dispatch moved from MainActivity
        # into EngineOrchestrator; the same invariants are re-pinned at the new home.
        orchestrator = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "EngineOrchestrator.kt").read_text(encoding="utf-8")
        app_graph = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByeZapretApplication.kt").read_text(encoding="utf-8")
        service = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        dispatch = orchestrator.split("private fun dispatchEngineStop()", 1)[1].split("private fun clearMarkersIfEnginePhase", 1)[0]
        stop_request = orchestrator.split("fun requestStop(): Boolean", 1)[1].split("/** SLICE-I05-3 producer", 1)[0]
        fail_path = orchestrator.split("private fun fail(", 1)[1].split("private fun setOpState", 1)[0]
        idle_stop = service.split("private fun stopEngine(", 1)[1].split("private fun awaitSocks5Readiness", 1)[0]

        self.assertNotIn("engineStartRequested", orchestrator,
                         "a recreated Activity cannot use its local flag as proof that :engine is stopped")
        self.assertIn("ByedpiEngineClient.stop(", app_graph,
                      "the EngineClientPort must bind to the real ByedpiEngineClient")
        self.assertIn("opState != EngineOpState.AWAITING_VPN_TERMINAL && opState != EngineOpState.RESUMING_CASCADE", orchestrator,
                      "repeated UI stops should remain idempotent while an acknowledgement is pending")
        self.assertNotIn("markers", fail_path,
                         "a failed dispatch must leave the persisted markers so a user retry can dispatch again")
        self.assertIn("if (!markers.isPending() && !markers.persistStopMarkers())", stop_request,
                      "the retry path re-enters requestStop with the markers still persisted")
        self.assertIn("EngineStopTransition.IDLE ->", idle_stop)
        self.assertIn("sendResult(requestReceiver, code, error)", idle_stop,
                      "a stop sent to an already-idle service must acknowledge the persisted terminal outcome")
        self.assertIn("EngineStopTransition.TERMINAL ->", idle_stop)
        self.assertIn("terminalResultSent.set(true)", idle_stop,
                      "an explicit repeat acknowledgement must not race a second one-shot terminal callback")
        self.assertIn("stopForegroundAndExit()", idle_stop,
                      "a stop-only command must not leave its newly spawned isolated :engine process cached")

    def test_engine_stop_retries_cas_and_activity_recreation_reattaches_without_stopping_contours(self):
        activity = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "MainActivity.kt").read_text(encoding="utf-8")
        engine = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        client = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByedpiEngineClient.kt").read_text(encoding="utf-8")
        vpn = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "VpnModeService.kt").read_text(encoding="utf-8")
        engine_test = (ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "DpiNativeLifecycleAcceptanceTest.kt").read_text(encoding="utf-8")
        vpn_test = (ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "DpiVpnAcceptanceTest.kt").read_text(encoding="utf-8")

        stop = engine.split("private fun stopEngine(", 1)[1].split("private fun awaitSocks5Readiness", 1)[0]
        destroy = activity.split("override fun onDestroy()", 1)[1].split("private class VpnActivityReceiver", 1)[0]
        self.assertIn("retryEngineStopTransition(state::get, state::compareAndSet) { stopRequested.set(true) }", stop)
        increment = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        self.assertIn("TEST-I02-1.18", increment)
        self.assertIn("EngineStopTransitionTest.retriesStopWhenReadinessWinsTheInitialCompareAndSet", increment)
        self.assertNotIn("ByedpiEngineClient.stop", destroy,
                         "destroying/recreating UI must not be interpreted as an explicit contour Stop")
        app_graph = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByeZapretApplication.kt").read_text(encoding="utf-8")
        self.assertIn("ByedpiEngineClient.queryStatus(", app_graph,
                      "the orchestrator's status query must bind to the real client")
        self.assertIn("WeakReference(activity)", activity,
                      "service-held ResultReceiver must not strongly retain a destroyed Activity")
        self.assertIn("ACTION_STATUS -> reportStatus", engine)
        query_client = client.split("fun queryStatus(", 1)[1]
        self.assertIn("ACTION_STATUS", query_client)
        self.assertIn("if (!engineProcessRunning)", query_client)
        self.assertLess(query_client.index("if (!engineProcessRunning)"), query_client.index("context.startService("),
                        "an ordinary stopped UI refresh must not spawn an isolated engine process")
        self.assertIn("stopSelfResult(startId)", engine.split("private fun reportStatus(", 1)[1].split("private fun startEngine", 1)[0],
                      "an idle query must not schedule the explicit-stop delayed process kill")
        self.assertIn("it.recreate()", engine_test)
        self.assertIn("awaitEngineProcessId(context) == enginePid", engine_test)
        vpn_selector = vpn_test.split("fun startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke()", 1)[1].split("private fun approveSystemVpnConsent", 1)[0]
        self.assertIn("scenario.recreate()", vpn_selector)
        self.assertIn("VpnModeService.queryStatus(this, vpnCallback, queryId)", activity)
        self.assertIn("ACTION_STATUS -> reportStatus", vpn)

    def test_vpn_stop_timeout_and_proxy_cascade_are_terminal_state_gated(self):
        root = ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret"
        vpn = (root / "VpnModeService.kt").read_text(encoding="utf-8")
        activity = (root / "MainActivity.kt").read_text(encoding="utf-8")
        engine = (root / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        engine_transition = (root / "EngineStopTransition.kt").read_text(encoding="utf-8")

        stop = vpn.split("private fun stopTunnel(", 1)[1].split("override fun onRevoke", 1)[0]
        status = vpn.split("private fun reportStatus(", 1)[1].split("private fun startTunnel", 1)[0]
        readiness = engine.split("readiness.execute", 1)[1].split("private fun stopEngine", 1)[0]
        runner_exit = engine.split("runner.execute", 1)[1].split("readiness.execute", 1)[0]
        self.assertIn("vpnStopDecision(lifecyclePhase)", stop)
        self.assertIn("when (lifecyclePhase)", status)
        self.assertIn("VpnLifecyclePhase.TERMINAL -> if (terminalFailure == null) RESULT_STOPPED else RESULT_FAILED", status)
        self.assertIn("terminalFailure = message", vpn)
        self.assertIn("if (nativeReady) HevNativeBridge.nativeStop()", stop)
        self.assertIn("if (stopWaitInProgress) return", stop)
        self.assertIn("sendResult(RESULT_STOPPING)", stop)
        timeout_branch = stop.split("if (worker.isAlive)", 1)[1].split("} else {", 1)[0]
        self.assertNotIn("sendResult(RESULT_FAILED", timeout_branch,
                         "a stop deadline cannot report terminal failure before native cleanup returns")
        # STEP-I05-2.2 (stale-pin clause, E326/E329): cascade dispatch moved into
        # EngineOrchestrator; prefs keys into AppContainer; client bindings into the graph.
        orchestrator = (root / "EngineOrchestrator.kt").read_text(encoding="utf-8")
        app_graph = (root / "ByeZapretApplication.kt").read_text(encoding="utf-8")
        prefs_keys = (root / "AppContainer.kt").read_text(encoding="utf-8")
        self.assertIn("proxyCascadeAction(signal)", orchestrator)
        self.assertIn("ProxyCascadeAction.STOP_PROXY -> { dispatchEngineStop()", orchestrator)
        self.assertIn("ProxyCascadeAction.WAIT_FOR_VPN -> true", orchestrator)
        self.assertIn("vpn.queryStatus()", orchestrator.split("fun requestStop(): Boolean", 1)[1],
                      "the cascade must query the service-owned VPN state before dispatch")
        self.assertIn("KEY_PROXY_STOP_CASCADE_PENDING", prefs_keys)
        self.assertIn("KEY_PROXY_STOP_ENGINE_PHASE", prefs_keys)
        self.assertIn("if (markers.isPending()) return false", orchestrator,
                      "a persisted stop-cascade must keep rejecting starts")
        self.assertIn("if (presetValidationPending) {", activity,
                      "the preset-import gate stays in the UI forwarder")
        self.assertIn('Log.w("ByedpiEngineStart", "UI start ignored: preset validation pending")', activity,
                      "the gate must log its rejection (E381d instrumentation)")
        self.assertIn("ByedpiEngineClient.stop(", app_graph)
        vpn_stop_caller = activity.split("private fun stopVpn()", 1)[1].split("private fun startProxy()", 1)[0]
        self.assertIn("VpnModeService.stop(this, vpnCallback)", vpn_stop_caller)
        self.assertNotIn("if (!vpnStartRequested)", vpn_stop_caller,
                         "VPN Stop must query/stop service-owned state after Activity recreation")
        self.assertIn("KEY_VPN_START_BLOCKED_BY_STOP", activity)
        self.assertIn("readinessTimedOut.set(true)", readiness)
        self.assertNotIn("sendTerminal(RESULT_FAILED", readiness)
        self.assertIn("engineTerminalOutcome(stopRequested.get(), readinessExpired)", runner_exit)
        self.assertIn("readinessTimedOut -> EngineTerminalOutcome.FAILED", engine_transition)


    def test_android_runner_e2e_is_planned_and_wired(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        increment = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        command = "PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_android_acceptance_runner"
        self.assertIn("TEST-I02-CI.3", increment)
        self.assertIn(command, increment)
        self.assertIn(command, workflow)
        self.assertIn("TEST-I02-CI.4", increment)
        self.assertIn("python3 -m unittest test_gradle_diagnostics", workflow)
        self.assertIn("bash .github/scripts/run_gradle_with_diagnostics.sh --no-daemon", workflow)
        self.assertIn(":app:lintDebug :app:assembleDebug :app:testDebugUnitTest", workflow)
        self.assertIn("TEST-I02-CI.5", increment)
        self.assertIn("python3 -m unittest test_android_test_result_summarizer", workflow)
        self.assertIn("TEST-I02-CI.6", increment)
        self.assertIn("DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn", increment)
        self.assertIn("TEST-I02-CI.7", increment)
        self.assertIn("TEST-I02-CI.8", increment)
        vpn_runner = (ROOT / ".github" / "scripts" / "run_vpn_acceptance_mutations.py").read_text(encoding="utf-8")
        mutation_suite = vpn_runner.split("def run_mutation_suite(", 1)[1].split("def run_test_uid_preflight", 1)[0]
        self.assertIn("_run_preflight_phase(root, gradle, adb)", mutation_suite)
        self.assertLess(mutation_suite.index("_run_preflight_phase(root, gradle, adb)"), mutation_suite.index('_run_phase(root, gradle, adb, "baseline", "pass")'))
        self.assertIn("_assert_fixture_requests(", vpn_runner)
        self.assertIn("python3 -m unittest test_hev_smoke_mutations", workflow)
        self.assertIn("python3 -m unittest test_vpn_acceptance_mutations", workflow)
        wrapper = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertNotIn("run_hev_smoke_mutations.py", wrapper, "closed STEP-I02-2.0 runtime mutations must not repeat before active VPN gate")
        self.assertLess(wrapper.index("run_vpn_acceptance_mutations.py"), wrapper.index("run_android_acceptance.sh"))
        for harness in ("test_android_test_result_merge.py",):
            self.assertTrue((PROJECT / "acceptance" / "tests" / harness).is_file(), harness)

    def test_release_workflow_is_jvm_only_and_builds_a_version_matched_tag(self):
        workflow = (ROOT / ".github" / "workflows" / "android-release.yml").read_text(encoding="utf-8")
        android_ci = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn(":app:testDebugUnitTest", workflow)
        self.assertIn("summarize_jvm_test_results.py", workflow)
        self.assertNotIn("--tests", workflow, "release runs the complete unfiltered Gradle JVM suite")
        summarizer = (ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py").read_text(encoding="utf-8")
        expected, source_errors = discover_source_test_methods(ROOT / "app" / "src" / "test")
        self.assertEqual(source_errors, [])
        self.assertEqual(len(expected), 317, "the full JVM @Test source inventory changed; review the Gradle result contract")
        self.assertEqual(len(expected), len(set(expected)), "duplicate discovered JVM selector")
        self.assertIn("discover_source_test_methods", summarizer)
        self.assertIn("read_junit_results", summarizer)
        self.assertIn(":app:assembleRelease", workflow)
        self.assertIn(":app:assembleDebug", workflow)
        self.assertNotIn("always()", workflow, "release failure handling must not continue into packaging or publication")
        self.assertNotIn("continue-on-error:", workflow)
        self.assertIn("SHA256SUMS", workflow)
        self.assertIn("sha256sum --check", workflow)
        self.assertIn("Verify staged assets, publish release, and check downloaded checksum", workflow)
        self.assertIn("Check existing release state", workflow)
        self.assertIn("Create draft release and upload APK/checksum", workflow)
        self.assertIn("gh release create", workflow)
        self.assertIn("--verify-tag", workflow, "automatic release path must never create or move a tag")
        self.assertIn("--draft", workflow)
        self.assertIn("--prerelease", workflow)
        stage_step = workflow.index("      - name: Create draft release and upload APK/checksum")
        draft_asset_check = workflow.index("'.tag_name == $tag and .draft == true and any(.assets[]; .name == $apk")
        staged_asset_download = workflow.index('gh api "repos/${repo}/releases/assets/${apk_asset_id}"')
        staged_checksum_check = workflow.index('(cd "$staged_dir" && sha256sum --check SHA256SUMS)')
        promote_release = workflow.index("gh api --include --method PATCH")
        self.assertIn('publish_payload="$(jq -cn --argjson prerelease "$PRERELEASE"', workflow)
        self.assertIn("--input -", workflow, "release publication sends an explicit JSON PATCH body")
        published_asset_check = workflow.index("'.tag_name == $tag and .draft == false")
        published_download = workflow.index("gh release download")
        published_checksum_check = workflow.index('(cd "$published_dir" && sha256sum --check SHA256SUMS)')
        self.assertLess(stage_step, draft_asset_check)
        self.assertLess(draft_asset_check, staged_asset_download)
        self.assertLess(staged_asset_download, staged_checksum_check)
        self.assertLess(staged_checksum_check, promote_release)
        self.assertLess(promote_release, published_asset_check)
        self.assertLess(published_asset_check, published_download)
        self.assertLess(published_download, published_checksum_check)
        self.assertIn('gh release upload "$TAG" "$APK_PATH" SHA256SUMS --repo "$repo" --clobber', workflow)
        self.assertIn("cmp -s SHA256SUMS", workflow)
        self.assertNotIn("softprops/action-gh-release", workflow)
        self.assertIn("gh release download", workflow)
        self.assertIn("does not match app versionName", workflow)
        self.assertIn("workflow_dispatch", workflow)
        self.assertNotIn("run_i02_hev_acceptance.sh", workflow)
        self.assertNotIn("run_android_acceptance.sh", workflow)
        self.assertNotIn("run_vpn_acceptance_mutations.py", workflow)
        self.assertNotIn("summarize_android_test_results.py", workflow)
        self.assertNotIn("unittest discover", workflow)
        self.assertNotIn(":app:lintDebug", workflow)
        self.assertIn("inputs.lane == 'full'", android_ci)
        self.assertIn("summarize_android_test_results.py", android_ci)

    def test_lifecycle_persistence_failures_never_report_a_false_ready_or_stopped_outcome(self):
        engine = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        vpn = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "VpnModeService.kt").read_text(encoding="utf-8")
        store = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "LifecycleOutcomeStore.kt").read_text(encoding="utf-8")
        engine_ready = engine.split("if (ready && state.compareAndSet", 1)[1].split("} else if (!ready", 1)[0]
        self.assertIn("if (persistOutcome(LifecycleOutcomePhase.READY))", engine_ready)
        self.assertIn("state.set(EngineLifecycleState.STOPPING)", engine_ready)
        self.assertIn("requestNativeStop()", engine.split("if (timeoutWon)", 1)[1].split("private fun stopEngine", 1)[0])
        self.assertIn("if (!persistOutcome(terminalPhase, terminalMessage))", engine)
        self.assertIn("terminalResult = RESULT_FAILED", engine)
        vpn_ready = vpn.split("lifecyclePhase = VpnLifecyclePhase.READY", 1)[1].split("sendResult(RESULT_READY)", 1)[0]
        self.assertIn("if (!persistOutcome(LifecycleOutcomePhase.READY))", vpn_ready)
        self.assertIn("HevNativeBridge.nativeStop()", vpn_ready)
        self.assertIn("if (outcomePersistenceFailure != null)", vpn.split("private fun onNativeReturned", 1)[1].split("private fun stopTunnel", 1)[0])
        self.assertIn("val outcomeSaved = persistOutcome(LifecycleOutcomePhase.STOPPED)", vpn)
        self.assertIn("if (outcomeSaved) resultCode else RESULT_FAILED", vpn)
        self.assertIn("sendResult(RESULT_FAILED, terminalFailure)", vpn)
        self.assertIn("file.channel.lock()", store)
        self.assertIn("atomicFile.startWrite()", store)
        self.assertIn("readBounded(input)", store)
        self.assertIn("MAX_RECORD_BYTES + 1", store)
        self.assertNotIn("readBytes()", store)

    def test_vpn_socks_readiness_probe_runs_off_service_main_thread_and_is_cancel_safe(self):
        service = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "VpnModeService.kt").read_text(encoding="utf-8")
        start = service.split("private fun startTunnel(", 1)[1].split("private fun continueTunnelStart(", 1)[0]
        self.assertLess(start.index("readinessExecutor.execute"), start.index("hasReadySocksListener()"))
        self.assertIn("mainHandler.post", start)
        continuation = service.split("private fun continueTunnelStart(", 1)[1].split("private fun hasReadySocksListener", 1)[0]
        self.assertNotIn("hasReadySocksListener()", continuation)
        self.assertIn("isCurrentVpnCallbackGeneration(startupGeneration, generation)", continuation)
        self.assertIn("stopRequested.get()", continuation)
        for method_name in ("override fun onDestroy()", "private fun finishStopped(", "private fun finishFailure("):
            method = service.split(method_name, 1)[1].split("\n    private fun ", 1)[0]
            self.assertIn("startupGeneration++", method, method_name)
        self.assertIn("readinessExecutor.shutdownNow()", service)
        revoke = service.split("override fun onRevoke()", 1)[1].split("override fun onDestroy()", 1)[0]
        self.assertRegex(
            revoke,
            r"mainHandler\.post\s*\{\s*stopTunnel\(RESULT_STOPPED, null\)\s*\}",
            "VpnService.onRevoke may run on a Binder thread; serialize cleanup onto the state-owning main looper",
        )

    def test_vpn_ui_acceptance_launches_activity_before_espresso_assertions(self):
        vpn_test = (ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "DpiVpnAcceptanceTest.kt").read_text(encoding="utf-8")
        selector = vpn_test.split("fun startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke()", 1)[1].split("private fun approveSystemVpnConsent", 1)[0]
        self.assertLess(
            selector.index("ActivityScenario.launch(MainActivity::class.java).use"),
            selector.index("onView(withText(R.string.start_vpn))"),
            "Espresso must not query activity views before the test launches MainActivity",
        )
        self.assertIn("assertNotNull(", selector)
        self.assertIn("assertEquals(", selector)
        self.assertIn("awaitSocks5Greeting()", selector)
        self.assertIn("awaitVpnNetwork(context, present = true)", selector)
        self.assertLess(
            selector.index("awaitActivityTextContains(scenario,"),
            selector.index("val probe = runTestUidHttpProbe()"),
            "The data-path oracle must run only after the service reports HEV readiness",
        )
        self.assertIn("isFixtureSuccess(response)", selector)
        self.assertIn("EXTRA_VPN_BEFORE", selector)
        self.assertIn("EXTRA_VPN_AFTER", selector)
        self.assertIn("assertProbeUsesExpectedUid(probe)", selector)
        self.assertIn('response.substring(bodyStart + 4) == "vpn-fixture-ok"', vpn_test)

    def test_jvm_workflow_and_summarizer_use_full_source_discovery(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn(":app:testDebugUnitTest", workflow)
        gradle_step = workflow.split("- name: Lint, build, and run full JVM unit-test discovery", 1)[1].split(
            "- name: Surface Kotlin compiler warnings as annotations", 1
        )[0]
        self.assertIn(":app:lintDebug :app:assembleDebug :app:testDebugUnitTest", gradle_step)
        self.assertNotIn("--tests", gradle_step, "CI must let Gradle discover every JVM test, not maintain a manual subset")
        self.assertIn("Strictly summarize full JVM test results", workflow)
        summarizer = (ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py").read_text(encoding="utf-8")
        self.assertIn("discover_source_test_methods", summarizer)
        self.assertIn("read_junit_results", summarizer)
        expected, source_errors = discover_source_test_methods(ROOT / "app" / "src" / "test")
        self.assertEqual(source_errors, [])
        self.assertEqual(len(expected), 317)
        self.assertEqual(len(expected), len(set(expected)))

    def test_service_owner_cleanup_is_unconditional_and_vpn_stop_uses_port_closure(self):
        android_test_root = ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance"
        cleanup = (android_test_root / "AcceptanceServiceCleanup.kt").read_text(encoding="utf-8")
        self.assertIn("base.evaluate()", cleanup)
        self.assertIn("afterTest(description)", cleanup)
        self.assertIn("testFailure?.addSuppressed(cleanupFailure)", cleanup)
        self.assertIn("ByedpiEngineClient.stop(context, callback)", cleanup)
        self.assertIn("VpnModeService.stop(context, callback)", cleanup)
        self.assertIn("RESOURCE_QUIET_MS", cleanup)
        self.assertIn("catch (_: ConnectException)", cleanup)
        self.assertIn("catch (_: java.io.IOException)", cleanup)
        self.assertIn("connectOutcome != false", cleanup)

        registrations = {
            "DpiProxyAcceptanceTest.kt": (
                "startProxyAndCompleteRealSocksRequest",
                "startProxyWithImportedPresetAndCompleteRealSocksRequest",
            ),
            "DpiNativeLifecycleAcceptanceTest.kt": (
                "engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "immediateRestartAfterStopWaitsForOneShotProcessExit",
                "occupiedPortAndStartupCancellationDoNotReportRunning",
                "statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation",
                "repeatedStopAfterTerminalGetsFreshAcknowledgement",
            ),
            "DpiVpnAcceptanceTest.kt": ("startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",),
        }
        for filename, methods in registrations.items():
            source = (android_test_root / filename).read_text(encoding="utf-8")
            self.assertIn("AcceptanceServiceCleanupRule", source, filename)
            for method in methods:
                self.assertIn(f'"{method}"', source, f"cleanup missing for {filename}#{method}")

        vpn_source = (android_test_root / "DpiVpnAcceptanceTest.kt").read_text(encoding="utf-8")
        self.assertIn("AcceptanceServiceCleanup.awaitPortClosed()", vpn_source)
        self.assertNotIn("!awaitSocks5Greeting()", vpn_source)

    def test_local_and_hosted_test_runs_use_the_shared_log_collector(self):
        workflows = (
            ROOT / ".github" / "workflows" / "android-ci.yml",
        )
        for workflow_path in workflows:
            workflow = workflow_path.read_text(encoding="utf-8")
            self.assertIn("publish_android_test_logs.py --test-exit-code", workflow)
            self.assertIn("--no-push --github-output", workflow)
            self.assertIn("actions/upload-artifact@", workflow)
            self.assertIn("steps.collect-", workflow)

        shell_entries = (
            ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh",
            ROOT / ".github" / "scripts" / "run_android_acceptance.sh",
        )
        for shell_entry in shell_entries:
            self.assertIn("run_test_with_logs.py", shell_entry.read_text(encoding="utf-8"))

        for name in (
            "run_hev_smoke_mutations.py",
        ):
            source = (ROOT / ".github" / "scripts" / name).read_text(encoding="utf-8")
            self.assertIn("run_under_local_log_bundle", source, name)

        full_gate = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.py").read_text(encoding="utf-8")
        self.assertIn('result["ANDROID_LOG_BUNDLE_MANAGED"] = "1"', full_gate)
        publisher = (ROOT / ".github" / "scripts" / "publish_android_test_logs.py").read_text(encoding="utf-8")
        self.assertIn("source_tree_fingerprint_sha256", publisher)
        self.assertIn(
            "log commits are pushed only on failure",
            publisher,
            "E364: green runs must never push log commits (races with active work)",
        )

    def test_apk_prebuild_runs_before_emulator_startup(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        api_job = workflow.split("  emulator-acceptance:", 1)[1].split("  q29-diagnostic:", 1)[0]
        self.assertIn("Prebuild app and instrumentation APKs before emulator startup", api_job)
        self.assertLess(
            api_job.index("Prebuild app and instrumentation APKs before emulator startup"),
            api_job.index("uses: reactivecircus/android-emulator-runner@"),
        )
        self.assertIn(":app:clean :app:assembleDebug :app:assembleDebugAndroidTest", api_job)
        self.assertIn("cores: 2", api_job, "keep the boot-observed two-core emulator profile")
        self.assertNotIn("ram-size:", api_job,
                         "the 4096M experiment booted but did not resolve SystemUI focus; avoid an unnecessary RAM override")
        mutation_runner = (ROOT / ".github" / "scripts" / "run_vpn_acceptance_mutations.py").read_text(encoding="utf-8")
        self.assertNotIn(":app:clean", mutation_runner, "per-phase clean rebuilds native HEV while the UI emulator is running")
        self.assertIn("tracked outputs between phases", mutation_runner)

    def test_i02_android_workflow_uses_instrumentation_runner_filters(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn("bash .github/scripts/run_i02_hev_acceptance.sh", workflow)
        self.assertIn("script: bash .github/scripts/run_android_acceptance.sh", workflow)
        self.assertIn("a24-diagnostic", workflow)
        wrapper = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn("run_vpn_acceptance_mutations.py", wrapper)
        self.assertNotIn("run_hev_smoke_mutations.py", wrapper, "HEV runtime mutation gate is already recorded in ledger E194")
        self.assertLess(wrapper.index("run_vpn_acceptance_mutations.py"), wrapper.index("run_android_acceptance.sh"))
        runner = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn('"$GRADLE_EXECUTABLE" --no-daemon :app:connectedDebugAndroidTest', runner)
        self.assertNotIn("--tests", runner, "Gradle --tests is not an instrumentation-task selector")
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.class=", runner)
        self.assertIn(".github/android-acceptance-manifest.json", runner)
        self.assertIn('--profile "$TEST_PROFILE"', runner)
        self.assertIn("--format selectors", runner)
        self.assertNotIn("readonly FULL_TEST_SELECTORS", runner)
        methods = (
            "DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest",
            "DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest",
            "DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood",
            "DpiPresetAcceptanceTest#importBoundedCommunityLineAndShowTypedGroups",
            "DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener",
            "DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset",
            "DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener",
            "DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
            "DpiNativeLifecycleAcceptanceTest#immediateRestartAfterStopWaitsForOneShotProcessExit",
            "DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning",
            "DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted",
            "DpiNativeLifecycleAcceptanceTest#statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation",
            "DpiNativeLifecycleAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement",
            "DpiNativeLifecycleAcceptanceTest#readyCallbackCannotOverwriteNewerStopState",
            "DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            "DpiVpnAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement",
            "DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
            "DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",
            "DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries",
            "DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback",
            "DpiTelemetryAcceptanceTest#ownUidDefaultCallbackTracksPhysicalUnderlayWhileOwnVpnActive",
            "DpiTelemetryAcceptanceTest#hevCallbacksRejectStaleTunnelAndGapEpoch",
            "DpiTelemetryAcceptanceTest#hevStatsAreLockFreeAndRebaseAfterFiniAndEngineOnlySwitch",
            "DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes",
            "DpiTelemetryAcceptanceTest#boundedJournalRecoversCorruptionAndReportsMemoryOnlyTruthfully",
            "DpiDiagnosticsAcceptanceTest#telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics",
            "DpiTelemetryAcceptanceTest#coldStartReconciliationAdoptsOnlyCommittedDispatchReceipt",
        )
        actual_methods = tuple(selector.split(".acceptance.", 1)[1] for selector in manifest_selectors())
        self.assertEqual(tuple(methods), actual_methods, "full Android selector order/set changed")
        self.assertEqual(len(actual_methods), 27)
        q29_selectors = manifest_selectors("q29-diagnostic")
        self.assertEqual(len(q29_selectors), 2)
        self.assertTrue(set(q29_selectors).issubset(set(manifest_selectors())))
        android_test_root = ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance"
        for selector in actual_methods:
            class_name, method_name = selector.split("#", 1)
            source = (android_test_root / f"{class_name}.kt").read_text(encoding="utf-8")
            self.assertRegex(
                source,
                rf"\bfun\s+{re.escape(method_name)}\s*\(",
                f"selector method missing from {class_name}.kt: {method_name}",
            )
        lifecycle_test = (android_test_root / "DpiNativeLifecycleAcceptanceTest.kt").read_text(encoding="utf-8")
        callback_selector = re.search(
            r"fun readyCallbackCannotOverwriteNewerStopState\(\)\s*\{(.*?)\n    \}",
            lifecycle_test,
            re.DOTALL,
        )
        self.assertIsNotNone(callback_selector, "TEST-I02-1.21 selector body must remain present")
        callback_body = callback_selector.group(1)
        # E383: bounded ids above the shared orchestrator high-water mark —
        # Long.MAX_VALUE sentinels bricked the singleton for every later test.
        self.assertIn("val stoppedRunId = orchestrator.uiState.activeRunId + 1", callback_body)
        self.assertIn("val freshRunId = stoppedRunId + 1", callback_body)
        self.assertIn("dispatchEngineResult(activity, ByedpiEngineService.RESULT_STOPPING, stoppedRunId)", callback_body)
        self.assertGreaterEqual(
            callback_body.count("dispatchEngineResult(activity, ByedpiEngineService.RESULT_READY, stoppedRunId)"),
            2,
            "TEST-I02-1.21 must deliver stale READY both during Stop and after terminal",
        )
        self.assertIn("dispatchEngineResult(activity, ByedpiEngineService.RESULT_STOPPED, stoppedRunId)", callback_body)
        self.assertIn("dispatchEngineResult(activity, ByedpiEngineService.RESULT_READY, freshRunId)", callback_body)
        for visible_state in ("proxy_stopping", "proxy_stopped", "proxy_running"):
            self.assertIn(visible_state, callback_body, f"TEST-I02-1.21 must assert visible {visible_state} UI")
        self.assertIn("AppContainer.orchestrator?.onEngineResult(resultCode, runId)", lifecycle_test,
                      "TEST-I02-1.21 must deliver results to the production orchestrator")

        summarizer = (ROOT / ".github" / "scripts" / "summarize_android_test_results.py").read_text(encoding="utf-8")
        self.assertIn("from android_test_manifest import load_manifest, profile_for, profile_summary", summarizer)
        self.assertIn("profile_for(load_manifest(), profile)", summarizer)
        self.assertIn("profile_summary(selected)", summarizer)
        self.assertNotIn("FULL_EXPECTED", summarizer)

    def test_hev_q28_native_dependency_is_pinned_and_linked(self):
        native_root = ROOT / "app" / "src" / "main" / "cpp"
        upstream = native_root / "hev" / "UPSTREAM.md"
        cmake = (native_root / "hev" / "CMakeLists.txt").read_text(encoding="utf-8")
        root_cmake = (native_root / "CMakeLists.txt").read_text(encoding="utf-8")
        jni = (native_root / "hev_jni.c").read_text(encoding="utf-8")
        self.assertTrue((native_root / "hev" / "LICENSE").is_file())
        self.assertTrue(upstream.is_file())
        provenance = upstream.read_text(encoding="utf-8")
        pins = (
            "867e1e59dcf30ed75c0ee840991e441539fafb92",
            "f8c08a64482c22c48a971bde22ce47c113b4d7af",
            "ded55c412b3951bc7decb5cb3b9135701e762998",
            "8115cd6150ab32500db3d4d8bd8ad7ec6648534c",
            "0c82efd10dc67b9e7f159d2c7f5d1dc3c1b5bc11",
        )
        for pin in pins:
            self.assertIn(pin, provenance)
        self.assertIn("add_subdirectory(hev)", root_cmake)
        self.assertIn("add_library(hev_socks5_tunnel SHARED", cmake)
        self.assertIn("list(FILTER sources EXCLUDE REGEX", cmake)
        self.assertIn(r"\\.s$", cmake)
        self.assertIn('list(REMOVE_ITEM HEV_SOURCES "${HEV_ROOT}/src/hev-jni.c")', cmake)
        self.assertIn('set(HEV_REVISION "867e1e59dcf30ed75c0ee840991e441539fafb92")', cmake)
        self.assertIn('"${CMAKE_CURRENT_LIST_DIR}/../hev_jni.c"', cmake)
        self.assertIn("target_link_libraries(hev_socks5_tunnel PRIVATE", cmake)
        for dependency in ("hev_yaml", "hev_lwip", "hev_task_system", "log"):
            self.assertIn(f"    {dependency}", cmake)
        self.assertIn("hev_socks5_tunnel_stats(", jni)
        self.assertIn("size_t tx_packets = SIZE_MAX", jni)
        vpn_test = ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance" / "DpiVpnAcceptanceTest.kt"
        self.assertIn("native output sentinels", vpn_test.read_text(encoding="utf-8"))
        mutation_runner = (ROOT / ".github" / "scripts" / "run_hev_smoke_mutations.py").read_text(encoding="utf-8")
        self.assertIn("producer-removed", mutation_runner)
        self.assertIn("jni-caller-edge-bypassed", mutation_runner)
        self.assertIn("restored", mutation_runner)
        self.assertIn("hevNativeBridgeLoadsPinnedRevisionAndExposesStats", mutation_runner)
        self.assertIn("HEV_PINNED_REVISION", jni)
        self.assertIn("hevNativeBridgeLoadsPinnedRevisionAndExposesStats", vpn_test.read_text(encoding="utf-8"))

    def test_emulator_startup_diagnostics_do_not_weaken_acceptance_gate(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn("disk-size: 4G", workflow)
        self.assertNotIn("Install libpulse and verify emulator runtime", workflow)
        prelaunch = workflow.split("pre-emulator-launch-script: |", 1)[1].split("disable-animations:", 1)[0]
        self.assertLess(
            prelaunch.index("python3 .github/scripts/ensure_emulator_runtime.py"),
            prelaunch.index("python3 .github/scripts/normalize_avd_userdata_size.py"),
        )
        self.assertLess(
            prelaunch.index("python3 .github/scripts/normalize_avd_userdata_size.py"),
            prelaunch.index("python3 .github/scripts/free_emulator_runner_space.py"),
        )
        self.assertLess(
            prelaunch.index("python3 .github/scripts/free_emulator_runner_space.py"),
            prelaunch.index("python3 .github/scripts/capture_emulator_setup.py"),
        )
        self.assertLess(
            prelaunch.index("python3 .github/scripts/capture_emulator_setup.py"),
            prelaunch.index("python3 .github/scripts/install_emulator_log_wrapper.py"),
        )
        self.assertIn("Capture emulator and instrumentation failure diagnostics", workflow)
        self.assertIn("if: failure()", workflow)
        self.assertIn("artifacts/emulator-runtime-diagnostics.txt", workflow)
        self.assertIn("artifacts/avd-disk-normalization.txt", workflow)
        self.assertIn("artifacts/runner-disk-diagnostics.txt", workflow)
        self.assertIn("artifacts/emulator-startup-diagnostics.txt", workflow)
        cleanup_script = (ROOT / ".github" / "scripts" / "free_emulator_runner_space.py").read_text(encoding="utf-8")
        self.assertIn('Path("/usr/share/dotnet")', cleanup_script)
        self.assertIn('Path("/opt/ghc")', cleanup_script)
        self.assertIn("MIN_FREE_KB = 9_000_000", cleanup_script)
        self.assertIn("emulator-process.log", (ROOT / ".github" / "scripts" / "install_emulator_log_wrapper.py").read_text(encoding="utf-8"))
        self.assertIn("artifacts/emulator-boot-failure.txt", workflow)
        failure_collector = (ROOT / ".github" / "scripts" / "capture_emulator_boot_failure.py").read_text(encoding="utf-8")
        self.assertIn('"logcat"', failure_collector)
        self.assertIn("AndroidRuntime|FATAL EXCEPTION", failure_collector)
        self.assertIn("instrumentation-logcat.txt", failure_collector)
        acceptance_runner = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn("logcat -b main -b system -b crash -v brief", acceptance_runner)
        self.assertIn("trap cleanup EXIT", acceptance_runner)
        self.assertIn("vpn_http_fixture.py", acceptance_runner)
        self.assertIn("run_android_acceptance.sh", workflow)
        self.assertIn("Test Android SDK package bootstrap", workflow)
        self.assertEqual(workflow.count("bash .github/scripts/ensure_android_sdk_packages.sh"), 3)
        self.assertIn("Cache API 35 Google APIs emulator image", workflow)
        self.assertIn("actions/cache@0057852bfaa89a56745cba8c7296529d2fc39830", workflow)
        self.assertIn("system-images/android-35/google_apis/x86_64", workflow)
        self.assertIn("artifacts/instrumentation-logcat.txt", acceptance_runner)
        self.assertIn("artifacts/android-acceptance-gradle.log", acceptance_runner)
        self.assertIn("artifacts/emulator-resource-pressure.txt", acceptance_runner)
        self.assertIn("org.gradle.caching=true", (ROOT / "gradle.properties").read_text(encoding="utf-8"))
        validator_service = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "ByedpiValidatorService.kt").read_text(encoding="utf-8")
        for stage in ("Starting parse-only validation", "Calling native parser", "Native validation returned", "ResultReceiver send returned"):
            self.assertIn(stage, validator_service)
        runtime_script = (ROOT / ".github" / "scripts" / "ensure_emulator_runtime.py").read_text(encoding="utf-8")
        self.assertIn('"libpulse0"', runtime_script)
        self.assertIn('"libpulse0t64"', runtime_script)
        self.assertIn('"-version"', runtime_script)
        self.assertIn("title=Android emulator runtime dependencies::", runtime_script)
        self.assertIn("github_annotation(\"notice\" if status == 0 else \"error\", report)", runtime_script)
        diagnostic_script = (ROOT / ".github" / "scripts" / "capture_emulator_setup.py").read_text(encoding="utf-8")
        self.assertIn("::notice title=Android emulator pre-launch diagnostics::", diagnostic_script)
        self.assertEqual(sum("DpiNativeLifecycleAcceptanceTest#" in selector for selector in manifest_selectors()), 8)
        self.assertIn("workflow_dispatch:", workflow)
        self.assertIn("- q29-diagnostic", workflow)
        self.assertIn("android-q29-diagnostic-{0}", workflow)
        diagnostic_job = workflow.split("  q29-diagnostic:", 1)[1]
        self.assertIn("github.event_name == 'workflow_dispatch' && inputs.lane == 'q29-diagnostic'", diagnostic_job)
        self.assertIn("cores: 2", diagnostic_job)
        self.assertIn("ANDROID_ACCEPTANCE_PROFILE: q29-diagnostic", diagnostic_job)
        self.assertIn("artifacts/emulator-resource-pressure.txt", acceptance_runner)
        self.assertIn(".github/android-acceptance-manifest.json", acceptance_runner)
        self.assertIn("--profile \"$TEST_PROFILE\"", acceptance_runner)
        self.assertIn("NON-GATING", acceptance_runner)

    def test_vpn_mutation_gate_distinguishes_fresh_state_from_adb_failure(self):
        runner = (ROOT / ".github" / "scripts" / "run_vpn_acceptance_mutations.py").read_text(encoding="utf-8")
        harness = (PROJECT / "acceptance" / "tests" / "test_vpn_acceptance_mutations.py").read_text(encoding="utf-8")
        self.assertIn("def _ensure_adb_ready", runner)
        self.assertIn('"get-state"', runner)
        self.assertIn('"sys.boot_completed"', runner)
        self.assertIn("android_target_state.query_installed_package", runner)
        shared_state = (ROOT / ".github" / "scripts" / "android_target_state.py").read_text(encoding="utf-8")
        self.assertNotIn('"pm", "path", PACKAGE', runner)

    def test_android_entrypoints_fail_closed_on_ambiguous_adb_target(self):
        for script_name in ("run_i02_hev_acceptance.sh", "run_android_acceptance.sh"):
            script = (ROOT / ".github" / "scripts" / script_name).read_text(encoding="utf-8")
            self.assertIn("wait-for-device", script)
            self.assertIn("--require-only-online-device", script)
            self.assertIn("android_target_state.py", script)

    def test_release_and_i02_acceptance_evidence_are_kept_separate(self):
        release = (ROOT / ".github" / "workflows" / "android-release.yml").read_text(encoding="utf-8")
        increment = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        later_increment = (PROJECT / "increments" / "increment-07-ux-automation-and-release.md").read_text(encoding="utf-8")
        roadmap = (PROJECT / "roadmap.md").read_text(encoding="utf-8")
        test_step = release.index("      - name: Run Gradle JVM unit tests")
        summary_step = release.index("      - name: Strictly summarize exact JVM test results")
        assemble_step = release.index("      - name: Assemble signed release APK")
        stage_step = release.index("      - name: Create draft release and upload APK/checksum")
        publish_step = release.index("      - name: Verify staged assets, publish release, and check downloaded checksum")
        self.assertLess(test_step, summary_step)
        self.assertLess(summary_step, assemble_step)
        self.assertLess(assemble_step, stage_step)
        self.assertLess(stage_step, publish_step)
        self.assertIn("run_gradle_with_diagnostics.sh --no-daemon :app:testDebugUnitTest", release)
        self.assertIn('apksigner" verify', release)
        self.assertIn("SHA256SUMS", release)
        self.assertIn("--prerelease", release)
        self.assertIn("release workflow is distribution-only", increment)
        for phrase in ("ByeZapret-RC-I02", "Nothing Phone (3a)", "install that exact checksum", "all planned I02 device tests"):
            self.assertIn(phrase, increment)
        self.assertIn("final non-RC OSS APK", later_increment)
        self.assertIn("Release → install", roadmap)


    def test_local_stub_engine_client_literals_match_product(self):
        """The local-JVM harness stub of ByedpiEngineClient must mirror the real pure
        members 1:1 — REVISION and the neutral argv are behavior-bearing literals."""
        product = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/ByedpiCliImporter.kt").read_text(encoding="utf-8")
        defaults = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/EngineDefaults.kt").read_text(encoding="utf-8")
        stub = (ROOT / "scripts/local_jvm/stubs/ByedpiEngineClient.kt").read_text(encoding="utf-8")
        revision = re.search(r'const val ENGINE_REVISION = "([0-9a-f]+)"', product).group(1)
        self.assertIn(f'"{revision}"', stub)
        self.assertIn('"--ip", "127.0.0.1"', stub)
        self.assertIn('"--port", "1080"', stub)
        self.assertIn('"--ip", "127.0.0.1"', defaults)


if __name__ == "__main__":
    unittest.main()
