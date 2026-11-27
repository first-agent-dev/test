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
            ET.ElementTree(suite).write(report_root / "TEST-acceptance.xml", encoding="utf-8", xml_declaration=True)
            diagnostics_root = sandbox / "artifacts"
            diagnostics_root.mkdir()
            (diagnostics_root / "instrumentation-logcat.txt").write_text(
                chr(10).join([
                    "I ActivityTaskManager: START u0 {act=android.intent.action.MAIN}",
                    "I WindowManager: Focus changed to com.example/.MainActivity",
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
            self.assertIn("Collected 13 tests: 12 passed, 0 failed, 1 errors", completed.stdout)
            self.assertIn("::error title=Android instrumentation summary::collected=13 pass=12 fail=0 error=1", completed.stdout)
            self.assertIn("DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke=PASS", completed.stdout)
            self.assertIn("Reported instrumentation test time: 1.2s total", completed.stdout)
            self.assertIn("mainActivityLaunchesAndShowsProductName` (1.25s)", completed.stdout)
            self.assertIn("::error title=Android instrumentation result::ERROR", completed.stdout)
            self.assertIn("RootViewPicker.waitForRoot", completed.stdout)
            self.assertIn("DpiNativeLifecycleAcceptanceTest.kt:62", completed.stdout)
            self.assertIn("::notice title=Android UI focus diagnostics::", completed.stdout)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", completed.stdout)
            self.assertIn("Focus changed to com.example/.MainActivity", completed.stdout)
            self.assertIn("1 instrumentation test(s) errored", completed.stdout)
            summary_text = summary_file.read_text(encoding="utf-8")
            self.assertIn("RootViewWithoutFocusException", summary_text)
            self.assertIn("mCurrentFocus=Window{launcher/NexusLauncherActivity}", summary_text)


if __name__ == "__main__":
    unittest.main()
