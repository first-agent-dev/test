"""The local I02 full gate publishes one bundle containing both mutation and full-suite logs."""
from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.py"
spec = importlib.util.spec_from_file_location("run_i02_hev_acceptance", SCRIPT)
assert spec and spec.loader
full_gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(full_gate)


class FullGateLogPublicationTest(unittest.TestCase):
    def setUp(self):
        self.preflight = patch.object(
            full_gate,
            "_preflight_local_toolchain",
            side_effect=self._fake_preflight,
        )
        self.preflight.start()
        self.addCleanup(self.preflight.stop)

    @staticmethod
    def _fake_preflight(args, _environ):
        return (
            "C:/Git/bin/bash.exe",
            Path(args.sdk or tempfile.gettempdir()),
            Path(args.adb),
            Path("C:/Program Files/Java/jdk-17"),
            Path(sys.executable),
        )

    def test_publishes_after_whole_gate_and_preserves_failure_status(self):
        events: list[str] = []
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir(), "--adb", r"D:\Android\Sdk\platform-tools\adb.exe"])

        def run(command, env):
            events.append("gate")
            self.assertEqual(command[-1], ".github/scripts/run_i02_hev_acceptance.sh")
            self.assertEqual(env["ANDROID_ADB"], r"D:\Android\Sdk\platform-tools\adb.exe")
            return 7

        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)

            def publish(**kwargs):
                events.append("publish")
                self.assertEqual(kwargs["test_exit_code"], 7)
                self.assertEqual(kwargs["before"], {"sentinel.log": (3, 4, "hash")})
                bundle = Path("bundle")
                manifest = root / bundle / "run-manifest.json"
                manifest.parent.mkdir(parents=True)
                manifest.write_text(json.dumps({"omitted": []}), encoding="utf-8")
                return bundle

            with (
                patch.object(full_gate, "ROOT", root),
                patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
                patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={"sentinel.log": (3, 4, "hash")}),
                patch.object(full_gate.publish_android_test_logs, "publish_run_logs", side_effect=publish),
                patch.object(full_gate, "_stream_gate", side_effect=run),
            ):
                self.assertEqual(full_gate.run_full_gate(args), 7)

        self.assertEqual(events, ["gate", "publish"])

    def test_publisher_failure_does_not_mask_gate_failure_but_fails_a_green_gate(self):
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir()])
        with (
            patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
            patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={}),
            patch.object(full_gate.publish_android_test_logs, "publish_run_logs", side_effect=OSError("push unavailable")),
            patch.object(full_gate, "_stream_gate", return_value=9),
        ):
            self.assertEqual(full_gate.run_full_gate(args), 9)

        with (
            patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
            patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={}),
            patch.object(full_gate.publish_android_test_logs, "publish_run_logs", side_effect=OSError("push unavailable")),
            patch.object(full_gate, "_stream_gate", return_value=0),
        ):
            self.assertEqual(full_gate.run_full_gate(args), 1)

    def test_generated_artifacts_are_published_then_workspace_state_is_restored(self):
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir()])
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            artifacts = root / "artifacts"
            artifacts.mkdir()
            (artifacts / "user-file.txt").write_text("keep me", encoding="utf-8")

            def run(_command, _env):
                (artifacts / "full-i02-gate-console.log").write_text("gate output", encoding="utf-8")
                generated = artifacts / "vpn-acceptance-mutations" / "baseline"
                generated.mkdir(parents=True)
                (generated / "gradle.log").write_text("phase output", encoding="utf-8")
                return 4

            def publish(**_kwargs):
                self.assertTrue((artifacts / "full-i02-gate-console.log").is_file())
                self.assertTrue((artifacts / "vpn-acceptance-mutations" / "baseline" / "gradle.log").is_file())
                bundle = Path("bundle")
                manifest = root / bundle / "run-manifest.json"
                manifest.parent.mkdir(parents=True)
                manifest.write_text(json.dumps({"omitted": []}), encoding="utf-8")
                return bundle

            with (
                patch.object(full_gate, "ROOT", root),
                patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
                patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={}),
                patch.object(full_gate.publish_android_test_logs, "publish_run_logs", side_effect=publish),
                patch.object(full_gate, "_stream_gate", side_effect=run),
            ):
                self.assertEqual(full_gate.run_full_gate(args), 4)

            self.assertEqual(sorted(path.relative_to(artifacts).as_posix() for path in artifacts.rglob("*")), ["user-file.txt"])
            self.assertEqual((artifacts / "user-file.txt").read_text(encoding="utf-8"), "keep me")

    def test_failed_publication_preserves_generated_artifacts_for_recovery(self):
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir()])
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            artifacts = root / "artifacts"
            artifacts.mkdir()
            original = artifacts / "user-file.txt"
            original.write_text("keep me", encoding="utf-8")
            generated = artifacts / "new-suite" / "trace.unknown"

            def run(_command, _env):
                generated.parent.mkdir(parents=True)
                generated.write_text("preserve for re-publication", encoding="utf-8")
                return 0

            with (
                patch.object(full_gate, "ROOT", root),
                patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
                patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={}),
                patch.object(
                    full_gate.publish_android_test_logs,
                    "publish_run_logs",
                    side_effect=full_gate.publish_android_test_logs.LogPublicationError("incomplete bundle"),
                ),
                patch.object(full_gate, "_stream_gate", side_effect=run),
            ):
                self.assertEqual(full_gate.run_full_gate(args), 1)

            self.assertEqual(original.read_text(encoding="utf-8"), "keep me")
            self.assertEqual(generated.read_text(encoding="utf-8"), "preserve for re-publication")

    def test_any_omitted_output_fails_gate_instead_of_claiming_complete_publication(self):
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir()])
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)

            def publish(**_kwargs):
                bundle = Path("bundle")
                manifest = root / bundle / "run-manifest.json"
                manifest.parent.mkdir(parents=True)
                manifest.write_text(json.dumps({"omitted": [{"path": "new-suite/raw.trace"}]}), encoding="utf-8")
                return bundle

            with (
                patch.object(full_gate, "ROOT", root),
                patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=True),
                patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs", return_value={}),
                patch.object(full_gate.publish_android_test_logs, "publish_run_logs", side_effect=publish),
                patch.object(full_gate, "_stream_gate", return_value=0),
            ):
                self.assertEqual(full_gate.run_full_gate(args), 1)

    def test_ci_keeps_artifact_backend_without_local_git_publication(self):
        args = full_gate.parse_args(["--sdk", tempfile.gettempdir()])
        with (
            patch.object(full_gate.publish_android_test_logs, "should_publish_local_logs", return_value=False),
            patch.object(full_gate.publish_android_test_logs, "snapshot_log_inputs") as snapshot,
            patch.object(full_gate.publish_android_test_logs, "publish_run_logs") as publish,
            patch.object(full_gate, "_stream_gate", return_value=0),
        ):
            self.assertEqual(full_gate.run_full_gate(args), 0)
        snapshot.assert_not_called()
        publish.assert_not_called()

    def test_streaming_capture_keeps_full_gate_console_even_on_nonzero_exit(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with patch.object(full_gate, "ROOT", root):
                status = full_gate._stream_gate(
                    [sys.executable, "-c", "print('full-gate-console-marker'); raise SystemExit(6)"],
                    os.environ.copy(),
                )
            self.assertEqual(status, 6)
            self.assertIn("full-gate-console-marker", (root / full_gate.CONSOLE_LOG).read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
