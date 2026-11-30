"""Host-only regressions for SDK discovery and Windows-to-Bash environment handoff."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import run_i02_hev_acceptance as orchestrator


class WindowsAndroidOrchestratorTest(unittest.TestCase):
    def test_sdk_root_is_inferred_from_explicit_adb_platform_tools_path(self):
        with tempfile.TemporaryDirectory() as temporary:
            sdk = Path(temporary)
            platform_tools = sdk / "platform-tools"
            platform_tools.mkdir()
            adb = platform_tools / ("adb.exe" if os.name == "nt" else "adb")
            adb.touch()
            args = argparse.Namespace(sdk=None, adb=str(adb))

            self.assertEqual(orchestrator._resolve_sdk_root(args, {}), sdk.resolve())

    def test_explicit_sdk_overrides_environment_and_is_forwarded_to_both_children(self):
        with tempfile.TemporaryDirectory() as temporary:
            sdk = Path(temporary) / "sdk-root"
            sdk.mkdir()
            args = argparse.Namespace(sdk=str(sdk), adb="C:\\sdk\\platform-tools\\adb.exe")
            inherited = {"ANDROID_HOME": "stale-sdk", "ANDROID_SDK_ROOT": "other-stale-sdk", "KEEP_ME": "yes"}

            resolved = orchestrator._resolve_sdk_root(args, inherited)
            child_env = orchestrator._gate_environment(args, inherited, resolved)

            expected_sdk = orchestrator._windows_friendly_path(str(sdk.resolve()))
            self.assertEqual(child_env["ANDROID_HOME"], expected_sdk)
            self.assertEqual(child_env["ANDROID_SDK_ROOT"], expected_sdk)
            self.assertEqual(child_env["ANDROID_ADB"], orchestrator._windows_friendly_path(args.adb))
            self.assertEqual(child_env["KEEP_ME"], "yes")
            self.assertEqual(inherited["ANDROID_HOME"], "stale-sdk", "do not mutate the parent environment")
            self.assertEqual(child_env["GRADLE_AUTO_LOG_PUBLISH"], "0")

    def test_environment_sdk_is_fallback_when_adb_is_not_in_platform_tools(self):
        with tempfile.TemporaryDirectory() as temporary:
            sdk = Path(temporary) / "sdk"
            sdk.mkdir()
            args = argparse.Namespace(sdk=None, adb="custom-adb-wrapper")

            self.assertEqual(
                orchestrator._resolve_sdk_root(args, {"ANDROID_SDK_ROOT": str(sdk)}),
                sdk.resolve(),
            )

    def test_missing_or_invalid_sdk_fails_before_gate_launch(self):
        args = argparse.Namespace(sdk=None, adb="adb-not-found")
        with self.assertRaisesRegex(ValueError, "Pass --sdk"):
            orchestrator._resolve_sdk_root(args, {})

        with tempfile.TemporaryDirectory() as temporary:
            args.sdk = temporary + "-missing"
            with self.assertRaisesRegex(ValueError, "SDK root is unavailable"):
                orchestrator._resolve_sdk_root(args, {"ANDROID_HOME": temporary})

    def test_shell_gate_checks_sdk_before_waiting_for_device_or_running_mutations(self):
        gate = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.sh").read_text(encoding="utf-8")
        self.assertIn('readonly sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"', gate)
        self.assertIn('[[ -z "$sdk_root" || ! -d "$sdk_root" ]]', gate)
        self.assertIn("Android SDK visible to full gate", gate)
        self.assertLess(gate.index("SDK visible to full gate"), gate.index("am wait-for-broadcast-idle"))
        self.assertLess(gate.index("SDK visible to full gate"), gate.index("run_vpn_acceptance_mutations.py"))
        orchestrator_source = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.py").read_text(encoding="utf-8")
        self.assertIn('"--sdk"', orchestrator_source)
        self.assertIn("str(sdk_root)", orchestrator_source)


if __name__ == "__main__":
    unittest.main()
