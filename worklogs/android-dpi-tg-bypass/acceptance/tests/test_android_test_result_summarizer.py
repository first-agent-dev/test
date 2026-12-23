"""Contract tests for exact Android result collection and UI infrastructure classification."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
SUMMARIZER = ROOT / ".github" / "scripts" / "summarize_android_test_results.py"
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

import android_attempt_journal as attempt_journal  # noqa: E402
from android_test_manifest import load_manifest, profile_for  # noqa: E402


def expected_selectors(profile: str = "full") -> set[tuple[str, str]]:
    selected = profile_for(load_manifest(), profile)
    result: set[tuple[str, str]] = set()
    for entry in selected.selectors:
        class_name, method = entry.selector.split("#", 1)
        result.add((class_name, method))
    return result


class AndroidTestResultSummarizerTest(unittest.TestCase):
    def test_root_view_focus_failure_is_error_not_product_fail_and_keeps_stack_context(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            suite = ET.Element("testsuite", tests=str(len(expected_selectors())))
            for class_name, method in sorted(expected_selectors()):
                case = ET.SubElement(
                    suite,
                    "testcase",
                    classname=class_name,
                    name=method,
                    time="1.25" if method == "startProxyAndCompleteRealSocksRequest" else "0",
                )
                if method == "engineReportsReadyAfterSocksGreetingAndStopReleasesPort":
                    failure = ET.SubElement(
                        case,
                        "failure",
                        message="androidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException: no focused root",
                    )
                    failure.text = "\n at androidx.test.espresso.base.RootViewPicker.waitForRoot\n at DpiNativeLifecycleAcceptanceTest.kt:62\n"
                if method == "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke":
                    failure = ET.SubElement(
                        case,
                        "failure",
                        message="VPN mode must be produced by an app-owned VpnService",
                    )
                    failure.text = "at DpiVpnAcceptanceTest.kt:78"
            ET.ElementTree(suite).write(report_root / "TEST-acceptance.xml", encoding="utf-8", xml_declaration=True)
            diagnostics_root = sandbox / "artifacts"
            diagnostics_root.mkdir()
            (diagnostics_root / "instrumentation-logcat.txt").write_text(
                chr(10).join([
                    "I ActivityTaskManager: START u0 {act=android.intent.action.MAIN cmp=io.github.firstagentdev.byezapret/.MainActivity}",
                    "I WindowManager: Focus changed to io.github.firstagentdev.byezapret/.MainActivity",
                    "I AndroidRuntime: VM exiting with result code 0",
                    "I ActivityManager: Killing 3066:com.android.externalstorage/u0a113 (adj 975)",
                    "I ActivityManager: Process io.github.firstagentdev.byezapret:engine has died",
                    "I ActivityManager: Killing 5711:io.github.firstagentdev.byezapret:validator/u0a234i10: isolated not needed",
                    "I ActivityManager: Killing app due to finished inst",
                    "W/GLSUser ( 3913): Caused by: unrelated parsing noise",
                    "E AndroidRuntime: FATAL EXCEPTION: main",
                    "E AndroidRuntime: java.lang.IllegalStateException: synthetic failure",
                    "E AndroidRuntime: Caused by: java.lang.IllegalArgumentException: nested cause",
                ]),
                encoding="utf-8",
            )
            (diagnostics_root / "window-focus-diagnostics.txt").write_text(
                chr(10).join([
                    "mCurrentFocus=Window{launcher/NexusLauncherActivity}",
                    "mResumedActivity: ActivityRecord{launcher/NexusLauncherActivity}",
                ]),
                encoding="utf-8",
            )
            (diagnostics_root / "vpn-http-fixture.log").write_text(
                chr(10).join([
                    'vpn-fixture "GET /vpn-check HTTP/1.1" 200 -',
                    'vpn-fixture "GET /other?token=private HTTP/1.1" 404 -',
                ]),
                encoding="utf-8",
            )
            summary_file = sandbox / "step-summary.md"
            env = os.environ.copy()
            env["GITHUB_STEP_SUMMARY"] = str(summary_file)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root), str(diagnostics_root)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
            collected = len(expected_selectors())
            self.assertIn(f"Collected {collected} tests: {collected - 2} passed, 1 failed, 1 errors", completed.stdout)
            self.assertIn(
                f"::error title=Android instrumentation summary::collected={collected} pass={collected - 2} fail=1 error=1",
                completed.stdout,
            )
            self.assertIn("DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke=FAIL", completed.stdout)
            self.assertIn("Reported instrumentation test time: 1.2s total", completed.stdout)
            self.assertIn("startProxyAndCompleteRealSocksRequest` (1.25s)", completed.stdout)
            self.assertIn("::error title=Android instrumentation result::ERROR", completed.stdout)
            self.assertIn("RootViewPicker.waitForRoot", completed.stdout)
            self.assertIn("DpiNativeLifecycleAcceptanceTest.kt:62", completed.stdout)
            self.assertIn("::notice title=Android failure diagnostics::", completed.stdout)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", completed.stdout)
            self.assertIn("FATAL EXCEPTION: main", completed.stdout)
            self.assertIn("Process io.github.firstagentdev.byezapret:engine has died", completed.stdout)
            self.assertNotIn("VM exiting with result code 0", completed.stdout)
            self.assertNotIn("com.android.externalstorage", completed.stdout)
            self.assertNotIn("unrelated parsing noise", completed.stdout)
            self.assertNotIn("isolated not needed", completed.stdout)
            self.assertNotIn("due to finished inst", completed.stdout)
            self.assertIn("nested cause", completed.stdout)
            self.assertIn("fixture GET /vpn-check -> 200", completed.stdout)
            self.assertIn("fixture GET <other> -> 404", completed.stdout)
            self.assertNotIn("token=private", completed.stdout)
            self.assertIn("1 instrumentation test(s) failed", completed.stdout)
            self.assertIn("1 instrumentation test(s) errored", completed.stdout)
            summary_text = summary_file.read_text(encoding="utf-8")
            self.assertIn("RootViewWithoutFocusException", summary_text)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", summary_text)

    def test_successful_suite_does_not_emit_failure_diagnostics(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            suite = ET.Element("testsuite", tests=str(len(expected_selectors())))
            for class_name, method in sorted(expected_selectors()):
                ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
            ET.ElementTree(suite).write(report_root / "TEST-acceptance.xml", encoding="utf-8", xml_declaration=True)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root), str(sandbox / "missing-artifacts")],
                cwd=ROOT,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn(
                f"Collected {len(expected_selectors())} tests: {len(expected_selectors())} passed, 0 failed, 0 errors, 0 skipped",
                completed.stdout,
            )
            self.assertNotIn("Android failure diagnostics", completed.stdout)

    def _summarize_phased_run(self, failing: str | None) -> subprocess.CompletedProcess[str]:
        """The merged report next to the raw report Gradle leaves of the last selector."""
        with tempfile.TemporaryDirectory() as temporary:
            connected = Path(temporary) / "connected"
            selectors = sorted(expected_selectors())
            for path, collected in (
                (connected / "i02-phased" / "TEST-i02-phased.xml", selectors),
                (connected / "debug" / "TEST-test(AVD) - 15.xml", selectors[-1:]),
            ):
                path.parent.mkdir(parents=True)
                suite = ET.Element("testsuite")
                for class_name, method in collected:
                    case = ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
                    if method == failing:
                        ET.SubElement(case, "failure", message="synthetic")
                ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)
            env = {key: value for key, value in os.environ.items() if key != "GITHUB_STEP_SUMMARY"}
            return subprocess.run(
                [sys.executable, str(SUMMARIZER), str(connected), temporary],
                cwd=ROOT, env=env, capture_output=True, text=True, check=False, timeout=10,
            )

    def test_leftover_report_of_the_last_selector_is_not_counted_twice(self):
        completed = self._summarize_phased_run(failing=None)
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn(f"Collected {len(expected_selectors())} tests", completed.stdout)

    def test_failure_in_the_merged_report_still_fails_the_gate(self):
        first = sorted(expected_selectors())[0][1]
        completed = self._summarize_phased_run(failing=first)
        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn(f"#{first}=FAIL", completed.stdout)

    def test_product_failure_also_publishes_logs_without_reclassifying_or_weakening_gate(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            suite = ET.Element("testsuite", tests=str(len(expected_selectors())))
            for class_name, method in sorted(expected_selectors()):
                case = ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
                if method == "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke":
                    failure = ET.SubElement(case, "failure", message="missing app-owned VpnService")
                    failure.text = "at DpiVpnAcceptanceTest.kt:78"
            ET.ElementTree(suite).write(report_root / "TEST-acceptance.xml", encoding="utf-8", xml_declaration=True)
            diagnostics_root = sandbox / "artifacts"
            diagnostics_root.mkdir()
            (diagnostics_root / "instrumentation-logcat.txt").write_text(
                "I ActivityManager: Process io.github.firstagentdev.byezapret:engine has died",
                encoding="utf-8",
            )
            (diagnostics_root / "window-focus-diagnostics.txt").write_text(
                "mCurrentFocus=Window{launcher/NexusLauncherActivity}",
                encoding="utf-8",
            )
            summary_file = sandbox / "step-summary.md"
            env = os.environ.copy()
            env["GITHUB_STEP_SUMMARY"] = str(summary_file)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root), str(diagnostics_root)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 1)
            collected = len(expected_selectors())
            self.assertIn(f"collected={collected} pass={collected - 1} fail=1 error=0", completed.stdout)
            self.assertIn("Non-PASS selectors:", completed.stdout)
            self.assertIn("startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke=FAIL", completed.stdout)
            self.assertIn("Process io.github.firstagentdev.byezapret:engine has died", completed.stdout)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", completed.stdout)
            self.assertIn("1 instrumentation test(s) failed", completed.stdout)

    def test_q29_diagnostic_requires_exact_two_and_is_explicitly_non_gating(self):
        focused = expected_selectors("q29-diagnostic")
        self.assertEqual(
            focused,
            {
                ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "engineReportsReadyAfterSocksGreetingAndStopReleasesPort"),
                ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "hevNativeBridgeLoadsPinnedRevisionAndExposesStats"),
            },
        )
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            suite = ET.Element("testsuite", tests="2")
            for class_name, method in sorted(focused):
                ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
            ET.ElementTree(suite).write(report_root / "TEST-q29.xml", encoding="utf-8", xml_declaration=True)
            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_PROFILE"] = "q29-diagnostic"
            summary_file = sandbox / "summary.md"
            env["GITHUB_STEP_SUMMARY"] = str(summary_file)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root), str(sandbox / "artifacts")],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("Collected 2 tests: 2 passed, 0 failed, 0 errors, 0 skipped", completed.stdout)
            self.assertIn("NON-GATING Q29 focused diagnostic", completed.stdout)
            self.assertIn("not Android acceptance", completed.stdout)
            self.assertIn("not Android acceptance, VPN/data-path/device acceptance, or release evidence", completed.stdout)
            self.assertNotIn("CI gate:", completed.stdout)
            self.assertIn("not Android acceptance, VPN/data-path/device acceptance, or release evidence", summary_file.read_text(encoding="utf-8"))

    # STEP-I06-5.3: the a24-diagnostic profile retired (clause JVM-pinned at
    # TelemetryAttributionCoordinatorTest); the diagnostic-profile summary contract
    # stays pinned by the q29 tests above.
    def test_q29_profile_rejects_missing_unexpected_and_skipped_results(self):
        focused = sorted(expected_selectors("q29-diagnostic"))
        app_class, app_method = focused[0]
        extra = ("dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest", "startProxyAndCompleteRealSocksRequest")
        mutations = ("missing", "unexpected", "skipped", "duplicate")
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_PROFILE"] = "q29-diagnostic"
            for mutation in mutations:
                with self.subTest(mutation=mutation):
                    report_root = sandbox / mutation
                    report_root.mkdir()
                    selected = list(focused)
                    if mutation == "missing":
                        selected = selected[:-1]
                    elif mutation == "unexpected":
                        selected[0] = extra
                    suite = ET.Element("testsuite", tests=str(len(selected) + (1 if mutation == "duplicate" else 0)))
                    for index, (class_name, method) in enumerate(selected):
                        case = ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
                        if mutation == "skipped" and index == 1:
                            ET.SubElement(case, "skipped", message="synthetic skip")
                    if mutation == "duplicate":
                        ET.SubElement(suite, "testcase", classname=app_class, name=app_method, time="0")
                    ET.ElementTree(suite).write(report_root / "TEST-mutated.xml", encoding="utf-8", xml_declaration=True)
                    completed = subprocess.run(
                        [sys.executable, str(SUMMARIZER), str(report_root), str(sandbox / "artifacts")],
                        cwd=ROOT,
                        env=env,
                        capture_output=True,
                        text=True,
                        check=False,
                        timeout=10,
                    )
                    self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
                    self.assertIn("NON-GATING Q29 focused diagnostic", completed.stdout)
                    if mutation == "skipped":
                        self.assertIn("instrumentation test(s) were skipped", completed.stdout)
                    else:
                        self.assertIn("Selector collection mismatch", completed.stdout)
                    if mutation == "duplicate":
                        self.assertIn("Duplicate instrumentation test cases", completed.stdout)

    def test_completed_runner_distinguishes_unlaunched_selector_from_missing_result(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            selectors = [entry.selector for entry in profile_for(load_manifest(), "full").selectors]
            missing = selectors[-1]
            suite = ET.Element("testsuite", tests=str(len(selectors) - 1))
            for selector in selectors[:-1]:
                class_name, method = selector.split("#", 1)
                ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
            ET.ElementTree(suite).write(report_root / "TEST-partial.xml", encoding="utf-8", xml_declaration=True)

            journal_path = sandbox / "attempts.jsonl"
            attempt_journal.append_event(
                journal_path,
                "run_started",
                profile="full",
                phase="full",
                expected_selectors=selectors,
            )
            for index, selector in enumerate(selectors[:-1], start=1):
                attempt_journal.append_event(
                    journal_path,
                    "selector_started",
                    profile="full",
                    phase="full",
                    selector=selector,
                    selector_index=index,
                )
                attempt_journal.append_event(
                    journal_path,
                    "selector_finished",
                    profile="full",
                    phase="full",
                    selector=selector,
                    selector_index=index,
                    exit_code=0,
                    xml_files=[f"TEST-sel{index}.xml"],
                )
            attempt_journal.append_event(
                journal_path,
                "run_finished",
                profile="full",
                phase="full",
                exit_code=1,
            )

            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_PROFILE"] = "full"
            env["ANDROID_ATTEMPT_JOURNAL"] = str(journal_path)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )

            self.assertEqual(completed.returncode, 1)
            self.assertIn(f"{missing}=NOT_LAUNCHED", completed.stdout)
            self.assertIn("NOT LAUNCHED: selector was not launched", completed.stdout)
            self.assertIn("Selector collection mismatch", completed.stdout)

    def test_started_selector_without_finish_is_unresolved_not_harness_failure(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            selectors = [entry.selector for entry in profile_for(load_manifest(), "full").selectors]
            interrupted = selectors[-1]
            suite = ET.Element("testsuite", tests=str(len(selectors) - 1))
            for selector in selectors[:-1]:
                class_name, method = selector.split("#", 1)
                ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
            ET.ElementTree(suite).write(report_root / "TEST-before-interruption.xml", encoding="utf-8", xml_declaration=True)

            journal_path = sandbox / "attempts.jsonl"
            attempt_journal.append_event(
                journal_path,
                "run_started",
                profile="full",
                phase="full",
                expected_selectors=selectors,
            )
            for index, selector in enumerate(selectors[:-1], start=1):
                attempt_journal.append_event(
                    journal_path,
                    "selector_started",
                    profile="full",
                    phase="full",
                    selector=selector,
                    selector_index=index,
                )
                attempt_journal.append_event(
                    journal_path,
                    "selector_finished",
                    profile="full",
                    phase="full",
                    selector=selector,
                    selector_index=index,
                    exit_code=0,
                    xml_files=[f"TEST-sel{index}.xml"],
                )
            attempt_journal.append_event(
                journal_path,
                "selector_started",
                profile="full",
                phase="full",
                selector=interrupted,
                selector_index=len(selectors),
            )

            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_PROFILE"] = "full"
            env["ANDROID_ATTEMPT_JOURNAL"] = str(journal_path)
            completed = subprocess.run(
                [sys.executable, str(SUMMARIZER), str(report_root)],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )

            self.assertEqual(completed.returncode, 1)
            self.assertIn(f"{interrupted}=ATTEMPT_INCOMPLETE", completed.stdout)
            self.assertIn("result is unresolved", completed.stdout)
            self.assertNotIn("NOT LAUNCHED: selector was not launched", completed.stdout)

    def test_unknown_profile_is_rejected_instead_of_falling_back_to_full_or_subset(self):
        env = os.environ.copy()
        env["ANDROID_ACCEPTANCE_PROFILE"] = "q29-diagnostic,full"
        completed = subprocess.run(
            [sys.executable, str(SUMMARIZER)],
            cwd=ROOT,
            env=env,
            capture_output=True,
            text=True,
            check=False,
            timeout=10,
        )
        self.assertEqual(completed.returncode, 2)
        self.assertIn("Unsupported ANDROID_ACCEPTANCE_PROFILE", completed.stdout)


if __name__ == "__main__":
    unittest.main()
