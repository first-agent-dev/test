"""Tests for the shared top-level local test/gate log wrapper."""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[4]
SCRIPT_DIR = ROOT / ".github" / "scripts"
sys.path.insert(0, str(SCRIPT_DIR))
import run_test_with_logs  # noqa: E402


class RunTestWithLogsTest(unittest.TestCase):
    def test_local_wrapper_captures_console_and_publishes_even_after_failure(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with (
                patch.object(run_test_with_logs.publisher, "should_publish_local_logs", return_value=True),
                patch.object(run_test_with_logs.publisher, "snapshot_log_inputs", return_value={}) as snapshot_logs,
                patch.object(
                    run_test_with_logs.publisher,
                    "snapshot_source_provenance",
                    return_value={"source_commit": "abc123"},
                ) as snapshot_source,
                patch.object(run_test_with_logs.publisher, "publish_run_logs", return_value=Path("run-logs/test-bundle")) as publish,
            ):
                status = run_test_with_logs.run(
                    [sys.executable, "-c", "import sys; print('captured failure'); sys.exit(23)"],
                    root=root,
                )

            self.assertEqual(status, 23)
            logs = list((root / "artifacts" / "test-gate-console").glob("*.log"))
            self.assertEqual(len(logs), 1)
            self.assertIn("captured failure", logs[0].read_text(encoding="utf-8"))
            snapshot_logs.assert_called_once_with(root)
            snapshot_source.assert_called_once_with(root)
            publish.assert_called_once()
            self.assertEqual(publish.call_args.kwargs["test_exit_code"], 23)
            self.assertEqual(publish.call_args.kwargs["source_provenance"], {"source_commit": "abc123"})

    def test_publication_failure_fails_a_green_command_but_does_not_mask_red_command(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with (
                patch.object(run_test_with_logs.publisher, "should_publish_local_logs", return_value=True),
                patch.object(run_test_with_logs.publisher, "snapshot_log_inputs", return_value={}),
                patch.object(run_test_with_logs.publisher, "snapshot_source_provenance", return_value={}),
                patch.object(
                    run_test_with_logs.publisher,
                    "publish_run_logs",
                    side_effect=run_test_with_logs.publisher.LogPublicationError("remote unavailable"),
                ),
            ):
                green = run_test_with_logs.run([sys.executable, "-c", "pass"], root=root)
                red = run_test_with_logs.run([sys.executable, "-c", "raise SystemExit(19)"], root=root)

            self.assertEqual(green, 1)
            self.assertEqual(red, 19)

    def test_ci_pass_through_preserves_child_status_without_branch_publishing(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with (
                patch.object(run_test_with_logs.publisher, "should_publish_local_logs", return_value=False),
                patch.object(run_test_with_logs.subprocess, "call", return_value=17) as call,
            ):
                self.assertEqual(run_test_with_logs.run(["gate-command"], root=root), 17)
            call.assert_called_once()
            self.assertEqual(call.call_args.args[0], ["gate-command"])
            self.assertEqual(call.call_args.kwargs["cwd"], root)
            self.assertEqual(call.call_args.kwargs["env"]["ANDROID_LOG_BUNDLE_MANAGED"], "1")


if __name__ == "__main__":
    unittest.main()
