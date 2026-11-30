"""Tests for the host-owned process-death instrumentation handoff."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_adb_instrumentation.py"
SPEC = importlib.util.spec_from_file_location("run_adb_instrumentation", SCRIPT)
assert SPEC and SPEC.loader
RUNNER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUNNER)

PREP = "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath"
VERIFY = "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath"


class DirectInstrumentationHandoffTest(unittest.TestCase):
    def test_android_runner_protocol_generates_passing_junit_case(self):
        output = "\n".join(
            (
                "INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest",
                "INSTRUMENTATION_STATUS: test=prepareInterruptedCandidateForProcessDeath",
                "INSTRUMENTATION_STATUS_CODE: 1",
                "INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest",
                "INSTRUMENTATION_STATUS: test=prepareInterruptedCandidateForProcessDeath",
                "INSTRUMENTATION_STATUS_CODE: 0",
                "INSTRUMENTATION_CODE: -1",
            )
        )
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "TEST-process-death.xml"
            self.assertTrue(RUNNER.write_junit_report(report, PREP, output, True, 1.25))
            import xml.etree.ElementTree as ET
            root = ET.parse(report).getroot()
            self.assertEqual(root.attrib["tests"], "1")
            self.assertEqual(root.attrib["failures"], "0")
            self.assertEqual(root.find("testcase").attrib["name"], PREP.rsplit("#", 1)[1])

    def test_failure_and_wrong_selector_are_not_reported_as_pass(self):
        failed = "\n".join(
            (
                "INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest",
                "INSTRUMENTATION_STATUS: test=restoreInterruptedCandidateAfterProcessDeath",
                "INSTRUMENTATION_STATUS: stack=expected 300, got 20",
                "INSTRUMENTATION_STATUS_CODE: -2",
                "INSTRUMENTATION_CODE: -1",
            )
        )
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "failed.xml"
            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, failed, True, 0.1))
            root = __import__("xml.etree.ElementTree", fromlist=["ElementTree"]).parse(report).getroot()
            self.assertEqual(root.attrib["failures"], "1")
            self.assertIn("expected 300, got 20", root.find("testcase/failure").text)

            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, "INSTRUMENTATION_CODE: -1", True, 0.1))
            root = __import__("xml.etree.ElementTree", fromlist=["ElementTree"]).parse(report).getroot()
            self.assertEqual(root.attrib["errors"], "1")

            skipped = "\n".join(
                (
                    "INSTRUMENTATION_STATUS: class=dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest",
                    "INSTRUMENTATION_STATUS: test=restoreInterruptedCandidateAfterProcessDeath",
                    "INSTRUMENTATION_STATUS_CODE: -4",
                    "INSTRUMENTATION_CODE: -1",
                )
            )
            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, skipped, True, 0.1))
            root = __import__("xml.etree.ElementTree", fromlist=["ElementTree"]).parse(report).getroot()
            self.assertEqual(root.attrib["skipped"], "1")

    def test_runner_uses_direct_instrumentation_and_installs_before_recovery(self):
        source = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn("install -r \"$app_apk\"", source)
        self.assertIn("install -r \"$test_apk\"", source)
        self.assertIn("run_process_death_instrumentation_phase recovery-prepare", source)
        self.assertIn("run_process_death_instrumentation_phase recovery-verify", source)
        self.assertNotIn("run_gradle_phase recovery-prepare", source)
        self.assertNotIn("run_gradle_phase recovery-verify", source)
        self.assertIn("run_adb_instrumentation.py", source)


if __name__ == "__main__":
    unittest.main()
