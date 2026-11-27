from __future__ import annotations

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / ".github" / "scripts"
sys.path.insert(0, str(SCRIPTS))
import capture_emulator_boot_failure as failure_diagnostics  # noqa: E402
import install_emulator_log_wrapper as log_wrapper  # noqa: E402


class EmulatorProcessDiagnosticsTest(unittest.TestCase):
    def test_wrapper_captures_process_output_and_preserves_exit_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            android_home = root / "sdk"
            emulator = android_home / "emulator" / "emulator"
            emulator.parent.mkdir(parents=True)
            emulator.write_text("#!/usr/bin/env bash\necho 'qemu boot failure marker'\nexit 23\n", encoding="utf-8")
            emulator.chmod(0o755)
            workspace = root / "workspace"

            installed = log_wrapper.install_wrapper(android_home, workspace)
            result = subprocess.run(
                [str(installed), "-avd", "test-avd"],
                check=False,
                capture_output=True,
                text=True,
                env=os.environ | {"ANDROID_HOME": str(android_home), "GITHUB_WORKSPACE": str(workspace)},
                timeout=10,
            )

            self.assertEqual(result.returncode, 23)
            self.assertTrue((android_home / "emulator" / "emulator.original").is_file())
            log = (workspace / "artifacts" / "emulator-process.log").read_text(encoding="utf-8")
            self.assertIn("-avd test-avd", log)
            self.assertIn("qemu boot failure marker", log)

    def test_file_scanning_bounds_oversized_lines_without_leaking_values(self):
        with tempfile.TemporaryDirectory() as temporary:
            logcat = Path(temporary) / "oversized-logcat.txt"
            secret = "secret-native-argument"
            logcat.write_text(
                "I/ByedpiValidator: invalid value: " + secret * 20_000 + "\n"
                + "AndroidRuntime: FATAL EXCEPTION: main\n"
                + "AndroidRuntime: java.lang.IllegalStateException\n",
                encoding="utf-8",
            )

            focused = failure_diagnostics.validator_logcat_file(logcat)
            context = failure_diagnostics.exception_context_file(logcat)
            tail = failure_diagnostics.tail(logcat)

            self.assertLessEqual(len(focused), 3_500)
            self.assertLessEqual(len(context), 1_800)
            for excerpt in (focused, context, tail):
                self.assertNotIn(secret, excerpt)
            self.assertIn("invalid value: <redacted>", focused)
            self.assertIn("FATAL EXCEPTION: main", context)

    def test_failure_report_contains_qemu_tail_and_device_state(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            workspace = root / "workspace"
            avd_home = root / "avd"
            log_dir = workspace / "artifacts"
            log_dir.mkdir(parents=True)
            (log_dir / "emulator-process.log").write_text(
                "old diagnostic line\nPANIC: userdata image could not be opened\n", encoding="utf-8"
            )
            engine_lines = (
                "01-01 00:00:00.010 I/ByedpiEngine: Starting native engine with 2 arguments",
                "01-01 00:00:00.011 I/ByedpiEngine: SOCKS5 readiness greeting accepted",
                "01-01 00:00:00.012 ActivityManager: Process io.github.firstagentdev.byezapret:engine has died: cch CEM",
            )
            stage_lines = (
                "01-01 00:00:00.000 I/ByedpiValidator: Starting parse-only validation with 2 arguments",
                "01-01 00:00:00.001 I/ByedpiValidator: Calling native parser invalid value: confidential-native-argument",
                "01-01 00:00:00.002 I/ByedpiValidator: Native validation returned status=-1 failure=false; response=2",
                "01-01 00:00:00.003 I/ByedpiValidator: ResultReceiver send returned for response=2",
                "01-01 00:00:00.004 ActivityManager: Killing isolated validator process",
            )
            noisy_lines = tuple(
                f"01-01 00:00:01.{index:03d} I/TestNoise: validator background chatter {index}"
                for index in range(1_500)
            )
            process_chatter = tuple(
                f"01-01 00:00:01.{index:03d} I/ByedpiValidator: lifecycle detail {index} {'x' * 450}"
                for index in range(12)
            )
            (log_dir / "instrumentation-logcat.txt").write_text(
                "\n".join(
                    (
                        *noisy_lines,
                        *process_chatter,
                        *engine_lines,
                        *stage_lines,
                        "01-01 00:00:02.000 AndroidRuntime: FATAL EXCEPTION: main",
                        "01-01 00:00:02.001 AndroidRuntime: java.lang.IllegalStateException: native validation failed",
                        "01-01 00:00:02.002 AndroidRuntime:     at io.github.firstagentdev.byezapret.ByedpiValidatorService.onStartCommand(ByedpiValidatorService.kt:24)",
                        "01-01 00:00:02.003 AndroidRuntime: Caused by: java.lang.IllegalArgumentException: invalid value: confidential-crash-argument",
                        "01-01 00:00:02.004 AndroidRuntime:     at io.github.firstagentdev.byezapret.NativeValidator.parse(NativeValidator.kt:11)",
                    )
                )
                + "\n",
                encoding="utf-8",
            )
            avd_log = avd_home / "test.avd" / "emulator.log"
            avd_log.parent.mkdir(parents=True)
            avd_log.write_text("AVD boot error marker\n", encoding="utf-8")

            def fake_runner(command: list[str]) -> tuple[int, str]:
                if command[0] == "df":
                    return 0, "5.8G free"
                if command[0] == "du":
                    return 0, "4.0G"
                if command[0] == "adb" and "logcat" in command:
                    return 0, "01-01 00:00:00.000 AndroidRuntime: FATAL EXCEPTION: main\n01-01 00:00:00.001 AndroidRuntime: validator service crashed"
                if command[0] == "adb":
                    return 0, "List of devices attached"
                if command[0] == "pgrep":
                    return 1, "<no process>"
                raise AssertionError(f"unexpected command: {command}")

            report = failure_diagnostics.collect_report(workspace, avd_home, fake_runner)
            annotation = failure_diagnostics.github_annotation(report)

            self.assertIn("PANIC: userdata image could not be opened", report)
            self.assertIn("AVD boot error marker", report)
            self.assertIn("FATAL EXCEPTION: main", report)
            self.assertIn("Killing isolated validator process", report)
            self.assertIn("5.8G free", report)
            self.assertIn("Validator-specific stage/process evidence:", report)
            self.assertIn("Engine-specific stage/process evidence:", report)
            self.assertIn("SOCKS5 readiness greeting accepted", report)
            self.assertIn("Crash/exception and validator stack-frame context:", report)
            self.assertIn("IllegalStateException: native validation failed", report)
            self.assertIn("Caused by: java.lang.IllegalArgumentException: invalid value: <redacted>", report)
            self.assertIn("ByedpiValidatorService.onStartCommand(ByedpiValidatorService.kt:24)", report)
            self.assertIn("NativeValidator.parse(NativeValidator.kt:11)", report)
            self.assertIn("ByedpiValidatorService.onStartCommand(ByedpiValidatorService.kt:24)", annotation)
            self.assertNotIn("confidential-native-argument", report)
            self.assertNotIn("confidential-crash-argument", report)
            self.assertIn("invalid value: <redacted>", report)
            self.assertIn("invalid value: <redacted>", annotation)
            focused = failure_diagnostics.validator_logcat("\n".join(stage_lines))
            engine_focused = failure_diagnostics.engine_logcat("\n".join(engine_lines))
            self.assertIn("SOCKS5 readiness greeting accepted", engine_focused)
            self.assertIn("has died", engine_focused)
            general = failure_diagnostics.relevant_logcat(
                "01-01 00:00:00.000 AndroidRuntime: invalid value: confidential-general-argument"
            )
            for excerpt, secret in (
                (focused, "confidential-native-argument"),
                (general, "confidential-general-argument"),
            ):
                self.assertNotIn(secret, excerpt)
                self.assertIn("invalid value: <redacted>", excerpt)
            context = failure_diagnostics.exception_context_file(log_dir / "instrumentation-logcat.txt")
            self.assertLessEqual(len(context), 1_800)
            self.assertIn("ByedpiValidatorService.onStartCommand", context)
            self.assertIn(
                "no crash/exception or validator stack-frame context",
                failure_diagnostics.exception_context(
                    "\n".join(
                        (
                            "I/TestNoise: no crash markers",
                            "I/AndroidRuntime: RuntimeInit noise",
                            "I/ActivityManager: Process io.example.ByedpiValidatorService has died",
                        )
                    )
                ),
            )
            for stage_line in stage_lines:
                if "invalid value:" in stage_line:
                    self.assertNotIn("confidential-native-argument", annotation)
                else:
                    self.assertIn(stage_line, report)
            self.assertIn("Native validation returned status=-1 failure=false; response=2", annotation)

            bounded = failure_diagnostics.validator_logcat(
                "\n".join(f"I/ByedpiValidator: stage {index} {'x' * 700}" for index in range(100))
            )
            self.assertLessEqual(len(bounded), 3_500)
            self.assertIn("older validator lines truncated", bounded)
            self.assertIn(
                "no validator-tag/process lifecycle lines",
                failure_diagnostics.validator_logcat("I/TestNoise: no matching stage marker"),
            )
            self.assertIn("::error title=Emulator boot failure diagnostics::", annotation)
            self.assertNotIn("\n", annotation)


if __name__ == "__main__":
    unittest.main()
