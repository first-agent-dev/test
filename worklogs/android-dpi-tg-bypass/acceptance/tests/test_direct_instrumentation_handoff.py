"""Tests for the host-owned process-death instrumentation handoff."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_adb_instrumentation.py"
SPEC = importlib.util.spec_from_file_location("run_adb_instrumentation", SCRIPT)
assert SPEC and SPEC.loader
RUNNER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUNNER)

PREP = "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath"
VERIFY = "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath"


def runner_output(selector: str, result_code: str = "0") -> str:
    test_class, method = selector.split("#", 1)
    return "\r\n".join(
        (
            f"INSTRUMENTATION_STATUS: class={test_class}",
            f"INSTRUMENTATION_STATUS: test={method}",
            "INSTRUMENTATION_STATUS_CODE: 1",
            f"INSTRUMENTATION_STATUS: class={test_class}",
            f"INSTRUMENTATION_STATUS: test={method}",
            f"INSTRUMENTATION_STATUS_CODE: {result_code}",
            "INSTRUMENTATION_CODE: -1",
        )
    )


class DirectInstrumentationHandoffTest(unittest.TestCase):
    def test_captured_androidjunitrunner_protocol_passes_exact_prepare_and_verify(self):
        # This is the status-bundle format captured from the successful direct
        # adb handoff logs on API 37 (including Windows CRLF line endings).
        for selector in (PREP, VERIFY):
            with self.subTest(selector=selector), tempfile.TemporaryDirectory() as temporary:
                report = Path(temporary) / "TEST-process-death.xml"
                self.assertTrue(RUNNER.write_junit_report(report, selector, runner_output(selector), True, 1.25))
                root = ET.parse(report).getroot()
                self.assertEqual(root.attrib["tests"], "1")
                self.assertEqual(root.attrib["failures"], "0")
                self.assertEqual(root.attrib["errors"], "0")
                case = root.find("testcase")
                self.assertEqual(case.attrib["classname"], selector.split("#")[0])
                self.assertEqual(case.attrib["name"], selector.split("#")[1])

    def test_summary_only_junit_output_is_not_accepted_as_selector_evidence(self):
        # am instrument without -r reformats the result as this human summary;
        # it omits the exact method status and terminal instrumentation marker.
        # A generic OK must never pass.
        output = "DpiRecoveryAcceptanceTest:.\n\nTime: 15.996\n\nOK (1 test)\n"
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "summary-only.xml"
            self.assertFalse(RUNNER.write_junit_report(report, PREP, output, True, 0.1))
            root = ET.parse(report).getroot()
            self.assertEqual(root.attrib["errors"], "1")

    def test_adb_command_requests_raw_exact_selector_status_protocol(self):
        command = RUNNER.build_instrumentation_command("adb.exe", "emulator-5554", PREP)
        self.assertIn("-r", command)
        self.assertEqual(command[command.index("-e") + 1 : command.index(RUNNER.INSTRUMENTATION)], ["class", PREP])
        self.assertEqual(command[-1], RUNNER.INSTRUMENTATION)
        self.assertLess(command.index("-w"), command.index("-r"))

    def test_failure_wrong_selector_and_extra_collected_test_are_not_pass(self):
        failed = runner_output(VERIFY, "-2").replace(
            "INSTRUMENTATION_STATUS_CODE: -2",
            "INSTRUMENTATION_STATUS: stack=expected 300, got 20\r\nINSTRUMENTATION_STATUS_CODE: -2",
        )
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "failed.xml"
            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, failed, True, 0.1))
            root = ET.parse(report).getroot()
            self.assertEqual(root.attrib["failures"], "1")
            self.assertIn("expected 300, got 20", root.find("testcase/failure").text)

            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, runner_output(PREP), True, 0.1))
            self.assertEqual(ET.parse(report).getroot().attrib["errors"], "1")

            extra = runner_output(VERIFY) + "\n" + runner_output(PREP)
            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, extra, True, 0.1))
            root = ET.parse(report).getroot()
            self.assertEqual(root.attrib["errors"], "1")

    def test_runner_requires_one_successful_unambiguous_terminal_event_and_exit(self):
        with tempfile.TemporaryDirectory() as temporary:
            report = Path(temporary) / "result.xml"
            passing = runner_output(PREP)
            for output, process_ok in (
                (passing.replace("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_CODE: 0"), True),
                (passing + "\nINSTRUMENTATION_CODE: -1", True),
                (passing.replace("INSTRUMENTATION_CODE: -1", "INSTRUMENTATION_FAILED: no runner result"), True),
                (passing, False),
            ):
                with self.subTest(output=output[-50:], process_ok=process_ok):
                    self.assertFalse(RUNNER.write_junit_report(report, PREP, output, process_ok, 0.1))
                    self.assertEqual(ET.parse(report).getroot().attrib["errors"], "1")

            skipped = runner_output(VERIFY, "-4")
            self.assertFalse(RUNNER.write_junit_report(report, VERIFY, skipped, True, 0.1))
            self.assertEqual(ET.parse(report).getroot().attrib["skipped"], "1")

    def test_timeout_retains_partial_stdout_and_stderr_for_bundle_raw_output(self):
        timeout = __import__("subprocess").TimeoutExpired(
            cmd=["adb"], timeout=3, output=b"INSTRUMENTATION_STATUS: test=partial\n", stderr=b"device still running"
        )
        with mock.patch.object(RUNNER.subprocess, "run", side_effect=timeout):
            output, process_ok, elapsed = RUNNER.run_instrumentation(["adb"], timeout=3)
        self.assertFalse(process_ok)
        self.assertGreaterEqual(elapsed, 0)
        self.assertIn("INSTRUMENTATION_STATUS: test=partial", output)
        self.assertIn("device still running", output)
        self.assertIn("timed out after 3 seconds", output)
        with tempfile.TemporaryDirectory() as temporary:
            phase_dir = Path(temporary)
            (phase_dir / "instrumentation-output.txt").write_text(output, encoding="utf-8")
            saved = (phase_dir / "instrumentation-output.txt").read_text(encoding="utf-8")
            self.assertEqual(saved, output)

    def test_orphaned_engine_failure_is_consumed_by_candidate_recovery(self):
        source = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "MainActivity.kt").read_text(encoding="utf-8")
        decision = (ROOT / "app" / "src" / "main" / "kotlin" / "io" / "github" / "firstagentdev" / "byezapret" / "CandidateEngineResult.kt").read_text(encoding="utf-8")
        # The routing moved from an inline `when` in MainActivity to the pure
        # decision table in CandidateEngineResult.kt: a failed Stop at
        # STOPPING_BASELINE must still start the candidate, and an orphaned
        # FAILED at RECOVERING must still be consumed by recovery.
        self.assertRegex(
            decision,
            r"CandidatePhase\.STOPPING_BASELINE\s*->\s*if \(resultCode == ByedpiEngineService\.RESULT_STOPPED \|\| resultCode == ByedpiEngineService\.RESULT_FAILED\)",
        )
        self.assertIn("CandidateResultAction.START_CANDIDATE_ENGINE -> startCandidateEngine()", source)
        self.assertRegex(
            decision,
            r"CandidatePhase\.RECOVERING\s*->\s*if \(resultCode == ByedpiEngineService\.RESULT_STOPPED \|\| resultCode == ByedpiEngineService\.RESULT_FAILED\)",
        )
        self.assertIn("CandidateResultAction.CONTINUE_RECOVERY -> continueRecovery()", source)
        self.assertIn("if (!validationPending && !presetValidationPending && candidatePhase == CandidatePhase.IDLE)", source)
        self.assertIn("private fun startCandidateEngine()", source)
        self.assertIn("waitForEngineProcessExit(", source)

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
