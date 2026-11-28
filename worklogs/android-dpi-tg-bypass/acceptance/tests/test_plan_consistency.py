"""Executable checks for the planning artifacts only (not app behavior)."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[4]
PROJECT = ROOT / "worklogs" / "android-dpi-tg-bypass"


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
                r"^(?:(?:\./gradlew|gradle) :app:(?:testDebugUnitTest --tests '[\w.]+'|connectedDebugAndroidTest -Pandroid\.testInstrumentationRunnerArguments\.class='[\w.]+#[A-Za-z0-9_]+')|PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest (?:test_android_acceptance_runner\.AndroidAcceptanceRunnerTest\.test_workflow_helper_preserves_selectors_logcat_and_exit_status|test_gradle_diagnostics|test_android_test_result_summarizer))$",
                test_id,
            )
            self.assertIn(test_id, text.split("STEP-EXIT-CHECKS:", 1)[1], f"{test_id} is not connected to a step exit check")
        for ct_id in ct_ids:
            self.assertIsNotNone(
                re.search(rf"^- {re.escape(ct_id)} \| TEST-I02-[^|]+ \| SITE:", text, re.MULTILINE),
                f"{ct_id} lacks a producer/EDGE kill target",
            )

    def test_android_runner_e2e_is_planned_and_wired(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        increment = (PROJECT / "increments" / "increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        command = "PYTHONPATH=worklogs/android-dpi-tg-bypass/acceptance/tests python3 -m unittest test_android_acceptance_runner.AndroidAcceptanceRunnerTest.test_workflow_helper_preserves_selectors_logcat_and_exit_status"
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

    def test_jvm_workflow_and_summarizer_use_exact_unit_selectors(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn(":app:testDebugUnitTest", workflow)
        unit_command = workflow.split(":app:testDebugUnitTest", 1)[1].split("- name: Summarize collected JVM tests", 1)[0]
        methods = (
            "ApplicationIdentityTest.applicationIdMatchesApprovedIdentity",
            "ByedpiCliImporterTest.parsesCommunityLineToTypedOrderedGroupsAndCanonicalArgv",
            "ByedpiCliImporterTest.lowersAuditedTypedOperationsInInputOrder",
            "ByedpiCliImporterTest.rejectsInvalidRepeatAndStepInsteadOfClampingLowerBounds",
            "ByedpiCliImporterTest.rejectsOutOfRangeNonClampableSourceOptions",
            "ByedpiCliImporterTest.rejectsIpSetUnknownOptionsAndShellSyntax",
            "ByedpiCliImporterTest.preservesExactSniPlaceholderAndRequiresValidatedBindingForLowering",
            "ByedpiCliImporterTest.retainsMd5AsCapabilityRequirementInsteadOfDroppingIt",
        )
        summarizer = (ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py").read_text(encoding="utf-8")
        for method in methods:
            self.assertIn(f"--tests 'dev.firstagent.androidbypass.acceptance.{method}'", unit_command)
            class_name, method_name = method.split(".", 1)
            self.assertIn(f'("dev.firstagent.androidbypass.acceptance.{class_name}", "{method_name}")', summarizer)

    def test_i02_android_workflow_uses_instrumentation_runner_filters(self):
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn("script: bash .github/scripts/run_android_acceptance.sh", workflow)
        runner = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn("gradle --no-daemon :app:connectedDebugAndroidTest", runner)
        self.assertNotIn("--tests", runner, "Gradle --tests is not an instrumentation-task selector")
        self.assertIn("-Pandroid.testInstrumentationRunnerArguments.class=", runner)
        methods = (
            "AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName",
            "DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest",
            "DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest",
            "DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood",
            "DpiPresetAcceptanceTest#importBoundedCommunityLineAndShowTypedGroups",
            "DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener",
            "DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset",
            "DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener",
            "DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted",
            "DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            "DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
            "DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke",
        )
        summarizer = (ROOT / ".github" / "scripts" / "summarize_android_test_results.py").read_text(encoding="utf-8")
        for method in methods:
            class_name, method_name = method.split("#", 1)
            self.assertIn(method, runner, f"missing exact AndroidJUnitRunner filter: {method}")
            self.assertIn(
                f'("dev.firstagent.androidbypass.acceptance.{class_name}", "{method_name}")',
                summarizer,
                f"summarizer does not require: {method}",
            )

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
        self.assertIn("artifacts/emulator-process.log", workflow)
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
        self.assertEqual(workflow.count("bash .github/scripts/ensure_android_sdk_packages.sh"), 2)
        self.assertIn("Cache API 37 Google APIs emulator image", workflow)
        self.assertIn("actions/cache@0057852bfaa89a56745cba8c7296529d2fc39830", workflow)
        self.assertIn("system-images/android-37.0/google_apis/x86_64", workflow)
        self.assertIn("artifacts/instrumentation-logcat.txt", workflow)
        self.assertIn("artifacts/android-acceptance-gradle.log", workflow)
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
        self.assertEqual(acceptance_runner.count("DpiNativeLifecycleAcceptanceTest#"), 4)


if __name__ == "__main__":
    unittest.main()
