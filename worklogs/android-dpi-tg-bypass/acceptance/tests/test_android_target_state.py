"""Host contract tests for exact ADB device/package-state handling."""
from __future__ import annotations

import subprocess
import unittest
from unittest.mock import patch

import android_target_state


class AndroidTargetStateTest(unittest.TestCase):
    def test_requires_selected_serial_to_be_only_online_device(self):
        completed = subprocess.CompletedProcess(
            args=[], returncode=0,
            stdout="List of devices attached\nemulator-5554 device product:sdk\n", stderr="",
        )
        with patch.object(android_target_state.subprocess, "run", return_value=completed) as run:
            android_target_state.require_only_online_device(["adb"], "emulator-5554")
        self.assertEqual(run.call_args.args[0], ["adb", "devices", "-l"])

    def test_rejects_multiple_or_mismatched_online_devices(self):
        for output in (
            "List of devices attached\nemulator-5554 device\nphone-1 device\n",
            "List of devices attached\nemulator-5555 device\n",
        ):
            with self.subTest(output=output), patch.object(
                android_target_state.subprocess,
                "run",
                return_value=subprocess.CompletedProcess(args=[], returncode=0, stdout=output, stderr=""),
            ), self.assertRaises(android_target_state.TargetStateError):
                android_target_state.require_only_online_device(["adb"], "emulator-5554")

    def test_ignores_non_online_transports_but_rejects_malformed_records(self):
        offline = subprocess.CompletedProcess(
            args=[], returncode=0,
            stdout="List of devices attached\nemulator-5554 device\nphone-1 offline\n", stderr="",
        )
        with patch.object(android_target_state.subprocess, "run", return_value=offline):
            android_target_state.require_only_online_device(["adb"], "emulator-5554")
        malformed = subprocess.CompletedProcess(
            args=[], returncode=0,
            stdout="List of devices attached\nphone-without-state\n", stderr="",
        )
        with patch.object(android_target_state.subprocess, "run", return_value=malformed), self.assertRaises(
            android_target_state.TargetStateError
        ):
            android_target_state.require_only_online_device(["adb"], "emulator-5554")

    def test_exact_package_query_does_not_match_similar_names(self):
        result = subprocess.CompletedProcess(
            args=[], returncode=0,
            stdout="package:io.github.firstagentdev.byezapret.debug\n", stderr="",
        )
        with patch.object(android_target_state.subprocess, "run", return_value=result) as run:
            installed = android_target_state.query_installed_package(
                ["adb"], "emulator-5554", "io.github.firstagentdev.byezapret"
            )
        self.assertFalse(installed)
        self.assertEqual(
            run.call_args.args[0],
            ["adb", "-s", "emulator-5554", "shell", "pm", "list", "packages", "io.github.firstagentdev.byezapret"],
        )

    def test_query_failure_and_malformed_output_fail_closed(self):
        failures = (
            subprocess.CompletedProcess(args=[], returncode=1, stdout="", stderr="device offline"),
            subprocess.CompletedProcess(args=[], returncode=0, stdout="Failure\n", stderr=""),
            subprocess.CompletedProcess(args=[], returncode=0, stdout="package:bad package name\n", stderr=""),
        )
        for result in failures:
            with self.subTest(result=result), patch.object(
                android_target_state.subprocess, "run", return_value=result
            ), self.assertRaises(android_target_state.TargetStateError):
                android_target_state.query_installed_package(
                    ["adb"], "emulator-5554", "io.github.firstagentdev.byezapret"
                )

    def test_clear_only_when_exact_package_is_installed_and_requires_success(self):
        absent = subprocess.CompletedProcess(args=[], returncode=0, stdout="", stderr="")
        with patch.object(android_target_state.subprocess, "run", return_value=absent) as run:
            self.assertFalse(android_target_state.clear_package_if_installed(
                ["adb"], "emulator-5554", "io.github.firstagentdev.byezapret"
            ))
        self.assertEqual(run.call_count, 1)

        installed = subprocess.CompletedProcess(
            args=[], returncode=0, stdout="package:io.github.firstagentdev.byezapret\n", stderr=""
        )
        clear_ok = subprocess.CompletedProcess(args=[], returncode=0, stdout="Success\n", stderr="")
        with patch.object(android_target_state.subprocess, "run", side_effect=(installed, clear_ok)) as run:
            self.assertTrue(android_target_state.clear_package_if_installed(
                ["adb"], "emulator-5554", "io.github.firstagentdev.byezapret"
            ))
        self.assertEqual(run.call_count, 2)

        clear_failed = subprocess.CompletedProcess(args=[], returncode=0, stdout="Failed\n", stderr="")
        with patch.object(android_target_state.subprocess, "run", side_effect=(installed, clear_failed)) as run:
            with self.assertRaises(android_target_state.TargetStateError):
                android_target_state.clear_package_if_installed(
                    ["adb"], "emulator-5554", "io.github.firstagentdev.byezapret"
                )
        self.assertEqual(run.call_count, 2)


if __name__ == "__main__":
    unittest.main()
