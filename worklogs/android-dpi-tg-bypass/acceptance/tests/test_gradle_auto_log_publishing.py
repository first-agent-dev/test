"""Gradle wrapper auto-publication runs for arbitrary local test selectors."""
from __future__ import annotations

import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT_DIR = Path(__file__).resolve().parents[4] / ".github" / "scripts"
sys.path.insert(0, str(SCRIPT_DIR))
import run_gradle_with_logs as runner  # noqa: E402


class GradleAutoLogPublishingTest(unittest.TestCase):
    def test_detects_test_and_verification_task_names(self):
        self.assertTrue(runner._looks_like_test_task(["java", "-jar", "gradle.jar", ":app:testDebugUnitTest"]))
        self.assertTrue(runner._looks_like_test_task(["gradle", ":app:verifyCustomSuite"]))
        self.assertTrue(runner._looks_like_test_task(["gradle", "check"]))
        self.assertFalse(runner._looks_like_test_task(["gradle", "assembleDebug"]))

    def test_targeted_success_publishes_captured_console_and_preserves_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            command = [sys.executable, "-c", "print('selector passed')", ":app:testDebugUnitTest"]
            with (
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs", return_value=Path("bundle")) as publish,
            ):
                status = runner.run(command, root)

            self.assertEqual(status, 0)
            publish.assert_called_once()
            self.assertEqual(publish.call_args.kwargs["test_exit_code"], 0)
            console_logs = list((root / "artifacts" / "gradle-console").glob("*.log"))
            self.assertEqual(len(console_logs), 1)
            self.assertIn("selector passed", console_logs[0].read_text(encoding="utf-8"))

    def test_failing_targeted_test_still_publishes_diagnostics_and_keeps_test_exit(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            command = [sys.executable, "-c", "print('compile failed'); raise SystemExit(7)", ":app:testDebugUnitTest"]
            with (
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs", return_value=Path("bundle")) as publish,
            ):
                status = runner.run(command, root)

            self.assertEqual(status, 7)
            publish.assert_called_once()
            self.assertEqual(publish.call_args.kwargs["test_exit_code"], 7)
            console_logs = list((root / "artifacts" / "gradle-console").glob("*.log"))
            self.assertEqual(len(console_logs), 1)
            self.assertIn("compile failed", console_logs[0].read_text(encoding="utf-8"))

    def test_failure_only_mode_suppresses_successful_nested_bundle(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            command = [sys.executable, "-c", "print('gate phase passed')", ":app:connectedDebugAndroidTest"]
            with (
                patch.dict(os.environ, {"GRADLE_AUTO_LOG_FAILURES_ONLY": "1"}),
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs") as publish,
            ):
                status = runner.run(command, root)

            self.assertEqual(status, 0)
            publish.assert_not_called()
            self.assertFalse((root / "artifacts" / "gradle-console").exists())

    def test_failure_only_mode_still_publishes_failed_nested_bundle(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            command = [sys.executable, "-c", "print('gate phase failed'); raise SystemExit(7)", ":app:connectedDebugAndroidTest"]
            with (
                patch.dict(os.environ, {"GRADLE_AUTO_LOG_FAILURES_ONLY": "1"}),
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs", return_value=Path("bundle")) as publish,
            ):
                status = runner.run(command, root)

            self.assertEqual(status, 7)
            publish.assert_called_once()
            self.assertEqual(publish.call_args.kwargs["test_exit_code"], 7)

    def test_run_acceptance_scopes_failure_only_mode_to_both_gradle_phases(self):
        root = Path(__file__).resolve().parents[4]
        script = (root / ".github" / "scripts" / "run_acceptance.ps1").read_text(encoding="utf-8")
        build_call = script.index("& .\\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest")
        test_call = script.index("& .\\gradlew.bat @testArgs")
        set_mode = script.index("$env:GRADLE_AUTO_LOG_FAILURES_ONLY = '1'")
        restore_mode = script.index("Remove-Item Env:GRADLE_AUTO_LOG_FAILURES_ONLY", test_call)
        self.assertLess(set_mode, build_call)
        self.assertLess(build_call, test_call)
        self.assertLess(test_call, restore_mode)
        self.assertIn("$previousGradleFailureOnly = [Environment]::GetEnvironmentVariable", script)
        self.assertIn("$env:GRADLE_AUTO_LOG_FAILURES_ONLY = $previousGradleFailureOnly", script)

    def test_non_test_command_without_fresh_reports_is_not_published(self):
        with tempfile.TemporaryDirectory() as temporary:
            command = [sys.executable, "-c", "print('help')", "help"]
            with (
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs") as publish,
            ):
                status = runner.run(command, Path(temporary))
            self.assertEqual(status, 0)
            publish.assert_not_called()

    def test_publication_failure_does_not_mask_failed_gradle_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            command = [sys.executable, "-c", "raise SystemExit(9)", ":app:testDebugUnitTest"]
            with (
                patch.object(runner.publisher, "_is_ci", return_value=False),
                patch.object(runner.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(runner.publisher, "_changed_log_inputs", return_value=[]),
                patch.object(runner.publisher, "publish_run_logs", side_effect=runner.publisher.LogPublicationError("offline")),
            ):
                status = runner.run(command, Path(temporary))
            self.assertEqual(status, 9)


if __name__ == "__main__":
    unittest.main()
