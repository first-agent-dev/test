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

    def test_i07_is_active_i06_is_closed_and_the_old_outline_moved_to_i08(self):
        roadmap = (PROJECT / "roadmap.md").read_text(encoding="utf-8")
        increments = PROJECT / "increments"
        active = (increments / "increment-07-relay-journal-and-strategy-check.md").read_text(encoding="utf-8")
        closed = (increments / "increment-06-telemetry-lab-and-staged-apply.md").read_text(encoding="utf-8")
        former = (increments / "increment-08-ux-automation-and-release.md").read_text(encoding="utf-8")
        adr = (PROJECT / "notes" / "adr-0001-lab-strategy-search-and-telemetry.md").read_text(encoding="utf-8")
        self.assertEqual(
            sorted(path.name for path in increments.glob("increment-0[678]-*.md")),
            [
                "increment-06-telemetry-lab-and-staged-apply.md",
                "increment-07-relay-journal-and-strategy-check.md",
                "increment-08-ux-automation-and-release.md",
            ],
        )
        self.assertIn("active-increment: RM-android-bypass-I07", roadmap)
        self.assertEqual(re.findall(r"^## Active increment: (\S+)$", roadmap, re.MULTILINE), ["I07"])
        self.assertIn("status: ACTIVE", active.split("---", 2)[1])
        self.assertIn("status: CLOSED", closed.split("---", 2)[1])
        self.assertIn("Increment-ID: RM-android-bypass-I08", former.split("---", 2)[1])
        self.assertIn("status: OUTLINED", former.split("---", 2)[1])
        self.assertIn("RM-android-bypass-I07", former.split("---", 2)[1])
        self.assertIn("Mechanical rename notice", former)
        for prefix in ("CT-", "TEST-", "STEP-", "SLICE-"):
            for increment in ("I06", "I07"):
                self.assertNotIn(f"{prefix}{increment}-", former, "the moved outline must not own another increment's ids")
        self.assertIn("**Версия ADR:** 1.5", adr)
        self.assertIn("2026-12-19 (repository-effective date)", adr)
        for name in ("increment-06-telemetry-lab-and-staged-apply.md", "increment-07-relay-journal-and-strategy-check.md", "increment-08-ux-automation-and-release.md"):
            self.assertIn(name, adr)
        for plan in (active, closed):
            self.assertIn("canonical-adr: ../notes/adr-0001-lab-strategy-search-and-telemetry.md", plan)
        root_readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertEqual(re.findall(r"\*\*Active increment (I\d+):\*\*", root_readme), ["I07"])
        questions = (PROJECT / "notes" / "open-questions.md").read_text(encoding="utf-8")
        self.assertNotIn("I06 per-app routing CTs", questions)
        self.assertIn("DEFERRED TO I08", questions)

    def _assert_contracts_are_traceable(self, increment, plan, slices):
        """Every CT has one INV, one JVM test with an exact selector and one mutation; slices declare their files."""
        contracts = re.findall(
            rf"^- (CT-{increment}-([\d.]+)) \[(FUNCTIONAL|CONSTRAINT|PRESERVATION)\] INV: (INV\d+) — .+$",
            plan,
            re.MULTILINE,
        )
        primary_inv = {ct: inv for ct, _, _, inv in contracts}
        self.assertEqual(len(primary_inv), len(contracts), f"duplicate {increment} CT definition")
        self.assertEqual({int(number.split(".")[0]) for _, number, _, _ in contracts}, set(slices))

        rows = re.findall(
            rf"^\| (CT-{increment}-[\d.]+) \| (INV\d+) \| (TEST-{increment}-[^ |]+(?: / [^|]+)?) \| ([^|]+?) \| (.+) \|$",
            plan,
            re.MULTILINE,
        )
        test_ids = [test_cell.strip() for _, _, test_cell, _, _ in rows]
        self.assertEqual(len(test_ids), len(set(test_ids)), f"duplicate {increment} TEST-ID")
        primary_jvm = {}
        for ct, inv, test_cell, layer, evidence in rows:
            test_id = test_cell.strip()
            self.assertIn(ct, primary_inv, f"{test_id} maps to unknown {ct}")
            self.assertEqual(inv, primary_inv[ct], f"{ct} changed its primary INV across layers")
            number = ct.removeprefix(f"CT-{increment}-")
            base_id = test_id.split(" / ", 1)[0]
            self.assertRegex(base_id, rf"^TEST-{increment}-{re.escape(number)}(?:-[AD])?$")
            if layer.strip() == "JVM TDD":
                self.assertEqual(base_id, f"TEST-{increment}-{number}")
                self.assertNotIn(number, primary_jvm, f"multiple primary JVM tests for {ct}")
                match = re.fullmatch(r"`([A-Za-z][A-Za-z0-9]*)#([A-Za-z][A-Za-z0-9_]*)`", evidence.strip())
                self.assertIsNotNone(match, f"{test_id} must declare one exact Class#method selector")
                primary_jvm[number] = match.groups()
            elif base_id.endswith("-A"):
                match = re.search(r"`([A-Za-z][A-Za-z0-9]*)#([A-Za-z][A-Za-z0-9_]*)`", evidence)
                self.assertIsNotNone(match, f"{test_id} lacks exact Android Class#method selector")
        self.assertEqual(set(primary_jvm), {number for _, number, _, _ in contracts}, f"every {increment} CT needs one primary JVM selector")
        for slice_number in slices:
            self.assertIn(f"### SLICE-{increment}-{slice_number} ", plan)
            self.assertIn(f"**ALLOWED FILES (Slice {slice_number}", plan)

        mutations = re.findall(rf"^- (CT-{increment}-[\d.]+) \| (TEST-{increment}-[^|]+) \| SITE: (.+) \| KILL: (.+)$", plan, re.MULTILINE)
        mutation_cts = [row[0] for row in mutations]
        self.assertEqual(len(mutation_cts), len(set(mutation_cts)), f"duplicate {increment} mutation row")
        self.assertEqual(set(mutation_cts), set(primary_inv), f"every {increment} CT needs a mutation target")
        return primary_jvm

    def test_i07_contracts_have_tests_and_mutations_and_closed_steps_have_real_tests(self):
        plan = (PROJECT / "increments" / "increment-07-relay-journal-and-strategy-check.md").read_text(encoding="utf-8")
        selectors = self._assert_contracts_are_traceable("I07", plan, range(1, 24))
        tests = ROOT / "app/src/test/kotlin/dev/firstagent/androidbypass/acceptance"
        for step, contracts in re.findall(r"^- \[x\] \*\*(STEP-I07-[\d.]+):\*\*[^\n(]*\(([\d., –]+)\)", plan, re.MULTILINE):
            for number in re.findall(r"\d+\.\d+", contracts):
                name, method = selectors[number]
                source = (tests / f"{name}.kt").read_text(encoding="utf-8")
                self.assertIn(f"fun {method}(", source, f"{step} is closed without its test for CT-I07-{number}")

    def test_i06_contract_traceability_exact_selectors_and_mutations_are_complete(self):
        plan = (PROJECT / "increments" / "increment-06-telemetry-lab-and-staged-apply.md").read_text(encoding="utf-8")
        self._assert_contracts_are_traceable("I06", plan, range(1, 7))
        for token in (":app:testDebugUnitTest --tests", "summarize_jvm_test_results.py", "FULL_TEST_SELECTORS", "summarize_android_test_results.py"):
            self.assertIn(token, plan)

    def test_files_leave_the_app_only_through_the_file_provider(self):
        """CT-I06-6.3 and CT-I07-1.5: the user shares the vote history and the journal himself."""
        app = ROOT / "app/src/main"
        kotlin = app / "kotlin/io/github/firstagentdev/byezapret"
        activity = (kotlin / "DiagnosticsActivity.kt").read_text(encoding="utf-8")
        manifest = (app / "AndroidManifest.xml").read_text(encoding="utf-8")
        gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('implementation("androidx.core:core:1.15.0")', gradle)
        provider = manifest.split('android:name="androidx.core.content.FileProvider"', 1)[1].split("</provider>", 1)[0]
        for attribute in (
            'android:authorities="${applicationId}.diagnostics"', 'android:exported="false"',
            'android:grantUriPermissions="true"', 'android:name="android.support.FILE_PROVIDER_PATHS"',
        ):
            self.assertIn(attribute, provider)
        paths = (app / "res/xml/diagnostics_share_paths.xml").read_text(encoding="utf-8")
        self.assertRegex(paths, r'<cache-path\s+name="diagnostics"\s+path="diagnostic_reports/"')
        self.assertIn("FileProvider.getUriForFile", activity)
        self.assertIn("FLAG_GRANT_READ_URI_PERMISSION", activity)
        self.assertNotIn("file://", activity)
        self.assertIn("JournalSharePlan.plan", activity)  # CT-I07-15.3: file names live in the plan
        self.assertNotIn('text = "', activity, "display copy belongs in resources")

    def test_the_journal_stays_in_the_engine_process_and_out_of_backups(self):
        """CT-I07-1.2/1.5/3.7: one writer per directory, private storage. The writer itself is covered by ConnectionJournalTest."""
        kotlin = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        writers = [path.name for path in kotlin.glob("*.kt")
                   if re.search(r"(?<!class )\bConnectionJournal\(", path.read_text(encoding="utf-8"))]
        self.assertEqual(sorted(writers), ["EngineRelay.kt", "LabService.kt"])
        lab = (kotlin / "LabService.kt").read_text(encoding="utf-8")
        self.assertIn('File(noBackupFilesDir, "lab")', lab, "the check writes a journal of its own")
        self.assertIn("ConnectionJournal(labJournalDirectory())", lab)
        manifest = (ROOT / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
        service = manifest.split('android:name=".LabService"', 1)[1].split("</service>", 1)[0]
        for attribute in ('android:exported="false"', 'android:process=":lab"', 'android:foregroundServiceType="specialUse"'):
            self.assertIn(attribute, service)
        service = (kotlin / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        self.assertIn("File(noBackupFilesDir, ConnectionJournal.DIRECTORY)", service)
        creators = [path.name for path in kotlin.glob("*.kt")
                    if re.search(r"(?<!class )\bEngineRelay\(", path.read_text(encoding="utf-8"))]
        self.assertEqual(creators, ["ByedpiEngineService.kt"])

    def test_every_vote_goes_through_the_history(self):
        """CT-I06-6.3: Android caller edges that have no JVM layer."""
        app = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        self.assertIn("feedbackHistory().accept(", (app / "SaveVote.kt").read_text(encoding="utf-8"))
        for filename in ("MainActivity.kt", "VpnModeService.kt"):
            caller = (app / filename).read_text(encoding="utf-8")
            self.assertIn("saveVote(record, line)", caller, f"{filename} saves votes through the one shared entry point")
            self.assertNotIn(".toggleTyped(", caller, f"{filename} must not save a vote past the history")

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

    # STEP-I06-5.3: the three device-source witness pins (DpiPreset/DpiConfig/DpiData)
    # retired with their androidTest bodies; the clauses are JVM-pinned at
    # ByedpiCliImporterTest/SessionStateStoreTest, PresetStoreTest, DomainSetStoreTest.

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
                candidate.count("fixture.assertObservedExpectedHealthRequest()") == 1
                and candidate.count("HttpFixture.EXPECTED_RESPONSE, response") == 1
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
        self.assertIn("if (!isEngineProcessRunning(context))", query_client)
        self.assertLess(query_client.index("if (!isEngineProcessRunning(context))"), query_client.index("context.startService("),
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
        # The plan document keeps its literal per-module command; the workflow now runs
        # the whole suite by discovery, which is a superset of the five named modules
        # that used to be pinned here by hand.
        self.assertIn(
            "PYTHONPATH=.github/scripts:worklogs/android-dpi-tg-bypass/acceptance/tests "
            "python3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests",
            workflow,
        )
        self.assertIn("TEST-I02-CI.4", increment)
        self.assertIn("bash .github/scripts/run_gradle_with_diagnostics.sh", workflow)
        self.assertIn(":app:lintDebug", workflow)
        self.assertIn(":app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest", workflow)
        self.assertIn("TEST-I02-CI.5", increment)
        self.assertIn("TEST-I02-CI.6", increment)
        self.assertIn("DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn", increment)
        self.assertIn("TEST-I02-CI.7", increment)
        self.assertIn("TEST-I02-CI.8", increment)
        vpn_runner = (ROOT / ".github" / "scripts" / "run_vpn_acceptance_mutations.py").read_text(encoding="utf-8")
        mutation_suite = vpn_runner.split("def run_mutation_suite(", 1)[1].split("def run_test_uid_preflight", 1)[0]
        self.assertIn("_run_preflight_phase(root, gradle, adb)", mutation_suite)
        self.assertLess(mutation_suite.index("_run_preflight_phase(root, gradle, adb)"), mutation_suite.index('_run_phase(root, gradle, adb, "baseline", "pass")'))
        self.assertIn("_assert_fixture_requests(", vpn_runner)
        for module in (
            "test_android_acceptance_runner",
            "test_gradle_diagnostics",
            "test_android_test_result_summarizer",
            "test_hev_smoke_mutations",
            "test_vpn_acceptance_mutations",
        ):
            with self.subTest(module=module):
                self.assertTrue(
                    (PROJECT / "acceptance" / "tests" / f"{module}.py").is_file(),
                    f"{module} must exist so unittest discovery runs it",
                )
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
        self.assertIn("--notes-file", workflow, "release notes use the curated file when present")
        self.assertIn("worklogs/android-dpi-tg-bypass/release/", workflow)
        self.assertIn("--generate-notes", workflow, "auto-changelog fallback stays when no curated notes exist")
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
        self.assertIn("if: ${{ github.event_name == 'workflow_dispatch' }}", android_ci)
        self.assertNotIn("inputs.lane", android_ci)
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
        gradle_step = workflow.split("- name: Build APKs and run full JVM unit-test discovery", 1)[1].split(
            "- name: Surface Kotlin compiler warnings as annotations", 1
        )[0]
        self.assertIn(":app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest", gradle_step)
        self.assertNotIn("--tests", gradle_step, "CI must let Gradle discover every JVM test, not maintain a manual subset")
        self.assertIn("Strictly summarize full JVM test results", workflow)
        summarizer = (ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py").read_text(encoding="utf-8")
        self.assertIn("discover_source_test_methods", summarizer)
        self.assertIn("read_junit_results", summarizer)
        expected, source_errors = discover_source_test_methods(ROOT / "app" / "src" / "test")
        self.assertEqual(source_errors, [])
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
            ),
            "DpiNativeLifecycleAcceptanceTest.kt": (
                "engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "occupiedPortAndStartupCancellationDoNotReportRunning",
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
        api_job = workflow.split("  emulator-acceptance:", 1)[1].split("  publish-failed-logs:", 1)[0]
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
        self.assertNotIn(
            "script: bash .github/scripts/run_android_acceptance.sh",
            workflow,
            "the full gate enters through run_i02_hev_acceptance.sh, which calls run_android_acceptance.sh",
        )
        self.assertNotIn("a24-diagnostic", workflow, "A24 retained-vote lane retired (SLICE-I06-5.3): clause JVM-pinned at TelemetryAttributionCoordinatorTest")
        wrapper = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn("run_vpn_acceptance_mutations.py", wrapper)
        self.assertNotIn("run_hev_smoke_mutations.py", wrapper, "HEV runtime mutation gate is already recorded in ledger E194")
        self.assertLess(wrapper.index("run_vpn_acceptance_mutations.py"), wrapper.index("run_android_acceptance.sh"))
        runner = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn('"$GRADLE_EXECUTABLE" :app:connectedDebugAndroidTest', runner)
        self.assertNotIn("--tests", runner, "Gradle --tests is not an instrumentation-task selector")
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.class=", runner)
        self.assertIn(".github/android-acceptance-manifest.json", runner)
        self.assertIn('--profile "$TEST_PROFILE"', runner)
        self.assertIn("--format selectors", runner)
        self.assertNotIn("readonly FULL_TEST_SELECTORS", runner)
        methods = (
            "DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest",
            "DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener",
            "DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
            "DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning",
            "DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            "DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
            "DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",
            "EnginePortsAcceptanceTest#sixCopiesRunTogetherAndFiftySwapsLeakNothing",
            "LabAcceptanceTest#theCheckRunsInItsOwnProcessAndLeavesWithIt",
            # CT-I04-8.3 (CZ-09): the TG restart smoke joins the gating full profile (A21);
            # it lived as an orphan outside the manifest until SLICE-I04-8.
            "TgRelayServiceInstrumentationTest#startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash",
            "TgRelayServiceInstrumentationTest#secondStartAdoptsGenerationWhileFirstIsStartingAndOtherPortFailsHonestly",
            "TgRelayServiceInstrumentationTest#stopImmediatelyAfterStartReleasesThePortAndSuppressesLateReady",
            # SLICE-I07-23 (A24/A26): the INV18 collision-rotation drill (incl. the shade button
            # witness) and the INV19 held-socket witness join the gating full profile.
            # Adversarial F6 fix: the held-socket selector replaces the restart-smoke duplicate
            # that previously carried TEST-I07-23.10-A without exercising a held socket.
            "TgCollisionRotationInstrumentationTest#badInitStormRotatesPortPersistsAndConnectActionOpensMainActivity",
            "TgSessionHoldAcceptanceTest#heldSocketSurvivesUntilSchedulerClosesIt",
        )
        actual_methods = tuple(selector.split(".acceptance.", 1)[1] for selector in manifest_selectors())
        self.assertEqual(tuple(methods), actual_methods, "full Android selector order/set changed")
        self.assertEqual(len(actual_methods), 14)
        self.assertEqual(len(manifest_selectors()), 14)
        self.assertTrue(
            {
                "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            }.issubset(set(manifest_selectors())),
            "the former two-selector diagnostic pair stays inside the full profile",
        )
        android_test_root = ROOT / "app" / "src" / "androidTest" / "java" / "dev" / "firstagent" / "androidbypass" / "acceptance"
        for selector in actual_methods:
            class_name, method_name = selector.split("#", 1)
            source = (android_test_root / f"{class_name}.kt").read_text(encoding="utf-8")
            self.assertRegex(
                source,
                rf"\bfun\s+{re.escape(method_name)}\s*\(",
                f"selector method missing from {class_name}.kt: {method_name}",
            )
        # STEP-I06-5.4: the E383 bounded-run-id source pin retired with the deleted
        # TEST-I02-1.21 device body and its dispatchEngineResult seam; the orchestrator
        # result path is JVM-pinned through EngineOrchestratorTest's Fixture.

        summarizer = (ROOT / ".github" / "scripts" / "summarize_android_test_results.py").read_text(encoding="utf-8")
        self.assertIn("from android_test_manifest import load_manifest, profile_for, profile_summary", summarizer)
        self.assertIn("profile_for(load_manifest(), profile)", summarizer)
        self.assertIn("profile_summary(selected)", summarizer)
        self.assertNotIn("FULL_EXPECTED", summarizer)

    def test_plan_jvm_row_targets_resolve_to_discovered_source_tests(self):
        """#REV-3-05-1: every `testDebugUnitTest --tests 'Class[.method]'` row target must
        resolve to the live app/src/test source inventory (review round 3, R3-05)."""
        increment = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        discovered, source_errors = discover_source_test_methods(ROOT / "app" / "src" / "test")
        self.assertEqual(source_errors, [], "app/src/test sources must parse for the inventory")
        classes = {class_name for class_name, _method in discovered}
        targets = re.findall(r"testDebugUnitTest --tests '([\w.]+)'", increment)
        self.assertTrue(targets, "increment-02 must carry JVM twin row targets")
        for target in targets:
            tail = target.rsplit(".", 1)[-1]
            if tail[:1].islower():
                class_part, method = target.rsplit(".", 1)
                self.assertIn(
                    (class_part, method),
                    discovered,
                    f"row target method not in app/src/test discovery: {target}",
                )
            else:
                self.assertIn(target, classes, f"row target class not in app/src/test discovery: {target}")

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
        self.assertIn("run_i02_hev_acceptance.sh", workflow)
        self.assertIn("Run Python gate tests (unittest discovery)", workflow)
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
        self.assertEqual(sum("DpiNativeLifecycleAcceptanceTest#" in selector for selector in manifest_selectors()), 3)
        self.assertIn("workflow_dispatch:", workflow)
        # The separate two-selector diagnostic job is gone: it always rendered as a
        # skipped line and re-ran two selectors the full profile already covers.
        self.assertNotIn("q29", workflow.lower())
        self.assertNotIn("inputs.lane", workflow)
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
        later_increment = (PROJECT / "increments" / "increment-08-ux-automation-and-release.md").read_text(encoding="utf-8")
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
        self.assertIn("run_gradle_with_diagnostics.sh :app:testDebugUnitTest", release)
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

    def test_superseded_tg_accept_task_never_clears_shared_run_state(self):
        """CT-I04-8.2 (INV6, CZ-03): only the owning run clears shared flags/resources."""
        service = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TgRelayService.kt").read_text(encoding="utf-8")
        self.assertIn("transportResources === resources", service)
        self.assertIn("runClients.isNotEmpty()", service)
        self.assertIn("if (activeRunToken === runToken) startingOrRunning.set(false)", service)
        # rc17 (H3): the init-failure guard is a fifth site, and it is token-guarded like the rest.
        self.assertEqual(service.count("startingOrRunning.set(false)"), 5)
        entry = service.split("acceptExecutor.execute {", 1)[1].split("val effectiveDomains", 1)[0]
        self.assertNotIn("startingOrRunning.set(false)", entry)
        catch_block = service.split("} catch (failure: Throwable) {", 1)[1].split("mainHandler.post {", 1)[0]
        self.assertIn("if (activeRunToken === runToken) {", catch_block)

    def test_rc18_stale_init_failure_cannot_stop_a_newer_run(self):
        """RC18-N5: every side effect of an init failure belongs to the run that failed."""
        service = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TgRelayService.kt").read_text(encoding="utf-8")
        init_failure = service.split("TG relay init failed:", 1)[1].split("private fun reportListenerDeath", 1)[0]
        posted = init_failure.split("mainHandler.post {", 1)[1]
        self.assertIn("TgRunLifecycle.mayPublish(stopRequested, activeRunToken === runToken)", posted)
        self.assertLess(posted.index("TgRunLifecycle.mayPublish"), posted.index("sendResult(RESULT_FAILED"))
        self.assertLess(posted.index("TgRunLifecycle.mayPublish"), posted.index("stopSelf()"))

    def test_rc18_process_restore_uses_the_same_non_mutating_store_authorisation(self):
        """RC18-N2: sticky recovery may not mint/rotate a config behind the normal start path."""
        service = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TgRelayService.kt").read_text(encoding="utf-8")
        restore = service.split("private fun restoreAfterProcessDeath", 1)[1].split("private fun startRelay", 1)[0]
        self.assertIn("TgStartConfig.resolve", restore)
        self.assertIn(".peek()", restore)
        self.assertNotIn(".load()", restore)

    def test_rc18_settings_save_failure_cannot_report_success_or_restart(self):
        """RC18-N1: persistence and the active-run side effects have separate typed outcomes."""
        main = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt").read_text(encoding="utf-8")
        accepted = main.split("is TgConfigValidation.Accepted ->", 1)[1].split("private fun ensureNotificationPermission", 1)[0]
        self.assertIn("TgConfigSave.save", accepted)
        saved = accepted.split("is TgConfigSave.Saved", 1)[1].split("is TgConfigSave.PersistFailed", 1)[0]
        failed = accepted.split("is TgConfigSave.PersistFailed", 1)[1]
        self.assertIn("tg_settings_saved", saved)
        self.assertIn("TgRelayService.stop", saved)
        self.assertNotIn("tg_settings_saved", failed)
        self.assertNotIn("TgRelayService.stop", failed)
        self.assertIn("tg_config_persist_failed", failed)

    def test_second_tg_start_adopts_generation_while_first_is_starting(self):
        """CT-I04-9.1 (INV6, H-03) + rc16 (D-rc16-1): the busy decision is named, never a port comparison."""
        pkg = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        service = (pkg / "TgRelayService.kt").read_text(encoding="utf-8")
        decision = (pkg / "TgBusyStart.kt").read_text(encoding="utf-8")
        self.assertIn("activeRunToken !== runToken", service)
        # rc16 (D-rc16-1): the old `busyPort == config.port` adopted a different config on the same port
        # and announced READY for a run that did not exist. The service may only delegate now.
        self.assertNotIn("busyPort == config.port", service)
        self.assertIn("TgBusyStart.decide(activeConfig, config)", service)
        self.assertIn("is TgBusyStart.Refuse ->", service)
        refusal = service.split("is TgBusyStart.Refuse ->", 1)[1].split("return", 1)[0]
        self.assertIn("activeConfig?.port ?: config.port", refusal)
        self.assertIn("active = isActive", refusal)
        self.assertIn("activeGeneration = activeGeneration", refusal)
        self.assertIn("sendResult(RESULT_READY, config.port, null, generation)", service)
        self.assertIn("active.sameRunAs(incoming) -> Adopt", decision)
        self.assertIn("active.port != incoming.port -> Refuse", decision)
        # D-rc16-5: a busy relay with no known config used to match neither branch and answer nothing.
        self.assertIn("active == null -> Refuse(REASON_NO_ACTIVE)", decision)

    def test_rc16_config_authority_persist_reporting_and_honest_stop(self):
        """rc16 (D-rc16-1..5): one named decision per defect, each with its JVM witness."""
        pkg = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        service = (pkg / "TgRelayService.kt").read_text(encoding="utf-8")
        store = (pkg / "TgConfigStore.kt").read_text(encoding="utf-8")
        storage = (pkg / "TgConfigStorage.kt").read_text(encoding="utf-8")
        journal = (pkg / "TgJournal.kt").read_text(encoding="utf-8")
        lifecycle = (pkg / "TgRunLifecycle.kt").read_text(encoding="utf-8")

        # D-rc16-2: a failed write is reported, not swallowed into a crash and not ignored.
        self.assertIn("fun save(config: TgRelayConfig): Boolean", store)
        self.assertIn("val persisted = save(fresh)", store)
        self.assertIn("if (written) knownRev = rev", store)
        self.assertIn("PERSIST_FAILED", store)
        self.assertIn('.put("persisted", persisted)', journal)
        self.assertIn("persisted = durable", service)

        # D-rc16-3, superseded by SLICE-I07-23 (INV16 v2): garbage is not a value, so it cannot cost
        # the legacy owner its life. The rc15 two-location migration is demolished; the one-time
        # adoption keeps the same rule against the private file.
        self.assertNotIn("TgConfigMigration", storage)
        self.assertIn("current != null && !current.isBlank() && TgConfigText.isConfigValue(current)", storage)
        self.assertIn("if (legacyRead.isFailure) return Outcome.UNREADABLE", storage)
        self.assertIn("legacy.isNullOrBlank() || !TgConfigText.isConfigValue(legacy)", storage)
        self.assertIn("TgConfigStore.STORE_PRIVATE", storage)

        # D-rc16-4: existence decides whether a stop is delivered, never `isActive`.
        self.assertIn("TgRunLifecycle.stopAction(serviceAlive, startPending)", service)
        self.assertIn("fun stopAction(serviceAlive: Boolean, startPending: Boolean = false): StopAction", lifecycle)
        self.assertIn("serviceAlive || startPending", lifecycle)
        self.assertIn("fun mayPublish(stopRequested: Boolean, ownsToken: Boolean): Boolean", lifecycle)
        self.assertIn("if (!claimListener(runToken, socket)) {", service)
        self.assertIn("if (!claimActive(runToken)) {", service)
        self.assertNotIn("if (!isActive) {\n                val bundle", service)


    def test_rc17_transport_cleanup_and_atomic_probes(self):
        """rc17 (RC14-07/10/11): one owner for the upstream, a claimed probe budget, a locked admission."""
        pkg = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        session = (pkg / "TgRelaySession.kt").read_text(encoding="utf-8")
        probe = (pkg / "TgDialProbe.kt").read_text(encoding="utf-8")
        cooldown = (pkg / "TgRouteCooldown.kt").read_text(encoding="utf-8")

        # RC14-07: a rejected pump submission is part of the run's ownership.
        self.assertIn("fun submitPump(pump: () -> Unit): Future<*>", session)
        self.assertEqual(2, session.count("val u2cFuture = submitPump {"), "both pumps submit through the guarded helper")
        self.assertNotIn("val u2cFuture = relayExecutor.submit {", session)
        self.assertIn("tearDownBoth()", session)
        self.assertIn("throw rejected", session)

        # RC14-10: the probe budget is a claim. A plain mutable field cannot express that, so its
        # absence is the enforcer - a concurrency witness cannot deterministically reproduce the window.
        self.assertIn("lastStartMs.compareAndSet(last, now)", probe)
        self.assertNotIn("private var lastStartMs", probe)
        self.assertIn("const val PROBE_EXTRA_MS = 10_000L", probe)

        # RC14-11: admission happens in the same critical section as the failure update, and the single
        # post-cooldown probe is reserved.
        self.assertGreaterEqual(cooldown.count("synchronized(entry)"), 2)
        self.assertIn("if (now < entry.probeUntilMs) return false", cooldown)
        self.assertIn("entry.probeUntilMs = now + PROBE_LEASE_MS", cooldown)
        self.assertIn("entry.probeUntilMs = 0L", cooldown)

    def test_rc17_journal_ownership_and_run_scoped_storm_state(self):
        """rc17 (RC14-12, H1-H3): one lock per journal file, unique prune temp, run-scoped storm state."""
        pkg = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        journal = (pkg / "TgJournal.kt").read_text(encoding="utf-8")
        service = (pkg / "TgRelayService.kt").read_text(encoding="utf-8")
        shape = (pkg / "TgRejectShape.kt").read_text(encoding="utf-8")

        # RC14-12: the file is the resource, so the lock belongs to the file; the prune temp is unique.
        self.assertIn("private val lock: Any = lockFor(File(directory, FILE_NAME))", journal)
        self.assertIn("internal fun lockFor(file: File): Any", journal)
        self.assertIn("pruneCounter.incrementAndGet()", journal)
        self.assertNotIn('File(file.path + ".tmp")', journal)

        # H1: a storm rate belongs to a run, so a new run starts from zero rather than inheriting it.
        self.assertGreaterEqual(service.count("rejectWindow = TgRejectWindow()"), 2)
        self.assertIn("liveSinceStorm.set(0)", service)
        # SLICE-I07-23 STEP-23.1 (CT-I07-23.14, INV10): the storm-owner instrument is rolled back -
        # the platform never names a foreign loopback socket on the target device, so the per-run
        # owner sample it reset is gone with the instrument.
        self.assertNotIn("lastOwnerSample", service)
        self.assertNotIn("TgPeerOwner", service)
        self.assertNotIn("recordRejectOwner", journal)

        # H2: the shape hints say "похоже" - the app cannot name the sender from the handshake alone.
        self.assertIn("похоже, в Telegram осталась ссылка", shape)
        self.assertIn("похоже, на порт приходит HTTP-клиент", shape)

        # H3: nothing between the bind and the accept loop escapes unguarded.
        self.assertIn("} catch (failure: Throwable) {", service)
        self.assertIn("TG relay init failed:", service)

        # rc17 (found by the review of rc16): a refused start while the relay keeps running is neither
        # READY nor FAILED, and the screen must not claim a failure that did not happen.
        self.assertIn("const val RESULT_REFUSED = 33", service)
        self.assertIn("const val EXTRA_ACTIVE_GENERATION", service)
        main = (pkg / "MainActivity.kt").read_text(encoding="utf-8")
        self.assertIn("TgRelayService.RESULT_REFUSED -> tgController.onStartRefused(", main)
        self.assertIn("TgRelayService.EXTRA_ACTIVE_GENERATION", main)

    def test_debug_media_mode_is_visible_in_the_shade_line(self):
        """SLICE-I07-18 (INV8, Q1): a non-default debug media mode rides into the shade line."""
        service = (ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TgRelayService.kt").read_text(encoding="utf-8")
        # Adversarial F5 fix: the accept task's config local is `runConfig` (a re-picked mint
        # port becomes the run's port); the pinned behavior - mode suffix rides into the line
        # with the actually bound port - is unchanged.
        self.assertIn('updateNotification("TG-прокси активен: 127.0.0.1:${runConfig.port}$modeSuffix")', service)


    def test_production_readiness_and_health_use_no_synthetic_socks_probe(self):
        """SLICE-I07-22 (INV11.28): readiness is engines-serving evidence and service health is real-flow records — no synthetic SOCKS dial in either path."""
        main = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        service = (main / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        self.assertNotIn("awaitSocks5Readiness", service, "the tautological greeting probe must not return (INV11.28)")
        self.assertNotIn("byteArrayOf(0x05, 0x01, 0x00)", service, "no synthetic SOCKS greeting bytes in the engine service")
        for name in ("ServiceHealth.kt", "LiveTraffic.kt"):
            text = (main / name).read_text(encoding="utf-8")
            for needle in ("java.net.Socket", "InetSocketAddress", "127.0.0.1", "openConnection"):
                self.assertNotIn(needle, text, f"{name} judges by relay records only (INV11.28)")

    def test_local_gate_covers_every_test_class_or_excludes_it_explicitly(self):
        """SLICE-I07-19 (INV14, R-1): Tg*/seam witnesses run in the local gate; the rest is explicitly excluded."""
        script = (ROOT / "scripts/_local_jvm_run.py").read_text(encoding="utf-8")
        gate = set(re.findall(r'"(\w+)"', script.split("GATE_CLASSES = (", 1)[1].split("\n)", 1)[0]))
        excluded = set(re.findall(r'"(\w+)":', script.split("GATE_EXCLUDED = {", 1)[1].split("\n}", 1)[0]))
        classes = {path.stem for path in (ROOT / "app/src/test").rglob("*Test.kt")}
        self.assertEqual(classes, gate | excluded, "a test class drifted out of the local gate without an explicit exclusion")
        self.assertFalse(gate & excluded, "a test class is both gated and excluded")
        tg_excluded_ok = {c for c in excluded if c.startswith("Tg")}
        self.assertTrue({c for c in classes if c.startswith("Tg")} <= gate | tg_excluded_ok, "every Tg* witness must run in the gate or carry an explicit exclusion")
        for tg in ("TgBridgeLoopbackTest", "TgConfigAndLinkTest", "TgControllerTest", "TgDialBudgetTest", "TgFrontingTest", "TgJournalTest", "TgLogCensorTest", "TgNetworkGenerationTrackerTest", "TgTransportFallbackTest", "TgWsPoolTest"):
            self.assertIn(tg, gate)
        for witness in ("LabCheckBindingTest", "LabSettingsTest", "DomainSetStoreTest", "PoolLadderPortTest", "StrategySnapshotTest", "FeedbackHistoryLogTest"):
            self.assertIn(witness, gate)


    def test_adversarial_cz_bind_pairing_domain_admission_and_future_stamps(self):
        """CT-I07-16.3/16.9/16.8 (INV11.24/INV9.13/INV13.4): Android-side wiring of the pure gates."""
        pkg = ROOT / "app/src/main/kotlin/io/github/firstagentdev/byezapret"
        engine = (pkg / "ByedpiEngineService.kt").read_text(encoding="utf-8")
        self.assertEqual(engine.count("unbindService(check)"), 1)
        self.assertIn("labBinding.bound(LabService.bind(this, check))", engine)
        self.assertIn("if (labBinding.end()) unbindService(check)", engine)

        main = (pkg / "MainActivity.kt").read_text(encoding="utf-8")
        save_block = main.split("private fun saveDomainSet()", 1)[1].split("private fun ", 1)[0]
        self.assertLess(
            save_block.index("DomainSaveAdmission.persist(admitted)"),
            save_block.index("domainSetStore.save(draft)"),
            "CT-I07-16.9: the draft is persisted only after the owner admission",
        )
        self.assertIn("liveLine = orchestrator?.liveStrategyLine", save_block)

        live = (pkg / "LiveTraffic.kt").read_text(encoding="utf-8")
        self.assertIn("it.time <= now", live)


if __name__ == "__main__":
    unittest.main()
