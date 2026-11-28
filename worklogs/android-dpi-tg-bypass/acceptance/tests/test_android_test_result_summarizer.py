"""Contract tests for exact Android result collection and UI infrastructure classification."""
from __future__ import annotations

import ast
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
SUMMARIZER = ROOT / ".github" / "scripts" / "summarize_android_test_results.py"


def expected_selectors() -> set[tuple[str, str]]:
    tree = ast.parse(SUMMARIZER.read_text(encoding="utf-8"))
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(
            isinstance(target, ast.Name) and target.id == "EXPECTED" for target in node.targets
        ):
            return ast.literal_eval(node.value)
    raise AssertionError("summarizer EXPECTED selector set missing")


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
                    time="1.25" if method == "mainActivityLaunchesAndShowsProductName" else "0",
                )
                if method == "engineReportsReadyAfterSocksGreetingAndStopReleasesPort":
                    failure = ET.SubElement(
                        case,
                        "failure",
                        message="androidx.test.espresso.base.RootViewPicker$RootViewWithoutFocusException: no focused root",
                    )
                    failure.text = "\n at androidx.test.espresso.base.RootViewPicker.waitForRoot\n at DpiNativeLifecycleAcceptanceTest.kt:62\n"
                if method == "startHevVpnExcludeTelegramAndRelayAndRevoke":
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
            self.assertIn("Collected 14 tests: 12 passed, 1 failed, 1 errors", completed.stdout)
            self.assertIn("::error title=Android instrumentation summary::collected=14 pass=12 fail=1 error=1", completed.stdout)
            self.assertIn("DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke=FAIL", completed.stdout)
            self.assertIn("Reported instrumentation test time: 1.2s total", completed.stdout)
            self.assertIn("mainActivityLaunchesAndShowsProductName` (1.25s)", completed.stdout)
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
            self.assertIn("Collected 14 tests: 14 passed, 0 failed, 0 errors, 0 skipped", completed.stdout)
            self.assertNotIn("Android failure diagnostics", completed.stdout)

    def test_product_failure_also_publishes_logs_without_reclassifying_or_weakening_gate(self):
        with tempfile.TemporaryDirectory() as temporary:
            sandbox = Path(temporary)
            report_root = sandbox / "connected"
            report_root.mkdir()
            suite = ET.Element("testsuite", tests=str(len(expected_selectors())))
            for class_name, method in sorted(expected_selectors()):
                case = ET.SubElement(suite, "testcase", classname=class_name, name=method, time="0")
                if method == "startHevVpnExcludeTelegramAndRelayAndRevoke":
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
            self.assertIn("collected=14 pass=13 fail=1 error=0", completed.stdout)
            self.assertIn("Non-PASS selectors:", completed.stdout)
            self.assertIn("startHevVpnExcludeTelegramAndRelayAndRevoke=FAIL", completed.stdout)
            self.assertIn("Process io.github.firstagentdev.byezapret:engine has died", completed.stdout)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", completed.stdout)
            self.assertIn("1 instrumentation test(s) failed", completed.stdout)


if __name__ == "__main__":
    unittest.main()
