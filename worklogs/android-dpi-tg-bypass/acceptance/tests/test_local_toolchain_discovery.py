"""Host-only checks for execution-probed local Windows gate tool discovery."""
from __future__ import annotations

import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import run_i02_hev_acceptance as orchestrator


class LocalToolchainDiscoveryTest(unittest.TestCase):
    def _executable(self, folder: Path, name: str, body: str) -> Path:
        path = folder / name
        path.write_text("#!/bin/sh\n" + body + "\n", encoding="utf-8")
        path.chmod(0o755)
        return path

    def test_java_requires_an_execution_probed_version_17_or_newer(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            java_bin = root / "bin"
            java_bin.mkdir()
            java = self._executable(java_bin, "java", 'echo \'openjdk version "17.0.12" 2024-07-16\' >&2')
            self._executable(java_bin, "javac", 'echo \'javac 17.0.12\' >&2')
            resolved, home = orchestrator._resolve_java({"JAVA_HOME": str(root), "PATH": ""})
            self.assertEqual(resolved, java.resolve())
            self.assertEqual(home, root.resolve())

            self._executable(java_bin, "java", 'echo \'openjdk version "11.0.23" 2024-04-16\' >&2')
            with self.assertRaisesRegex(ValueError, "required 17"):
                orchestrator._resolve_java({"JAVA_HOME": str(root), "PATH": ""})

            self._executable(java_bin, "java", 'echo \'openjdk version "17.0.12" 2024-07-16\' >&2')
            self._executable(java_bin, "javac", "exit 13")
            with self.assertRaisesRegex(ValueError, "JDK compiler javac"):
                orchestrator._resolve_java({"JAVA_HOME": str(root), "PATH": ""})

    def test_adb_prefers_the_selected_sdk_and_requires_successful_version_probe(self):
        with tempfile.TemporaryDirectory() as temporary:
            sdk = Path(temporary) / "sdk"
            tools = sdk / "platform-tools"
            tools.mkdir(parents=True)
            adb = self._executable(tools, "adb", 'echo "Android Debug Bridge version 1.0.41"')
            args = argparse.Namespace(adb="adb")
            self.assertEqual(orchestrator._resolve_adb(args, sdk, {"PATH": ""}), adb.resolve())

            other_sdk = Path(temporary) / "other-sdk"
            other_sdk.mkdir()
            explicit = argparse.Namespace(adb=str(adb))
            with self.assertRaisesRegex(ValueError, "ADB/SDK mismatch"):
                orchestrator._resolve_adb(explicit, other_sdk, {"PATH": ""})

            self._executable(tools, "adb", 'echo "bad stub"; exit 1')
            with self.assertRaisesRegex(ValueError, "ADB setup error"):
                orchestrator._resolve_adb(args, sdk, {"PATH": ""})

    def test_child_environment_pins_absolute_tools_and_keeps_parent_unchanged(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk = root / "sdk"
            sdk.mkdir()
            java_home = root / "jdk"
            args = argparse.Namespace(adb="old-adb")
            inherited = {"ANDROID_HOME": "stale", "JAVA_HOME": "old-jdk", "PATH": "old-path", "KEEP": "yes"}
            env = orchestrator._gate_environment(
                args, inherited, sdk, adb=sdk / "platform-tools" / "adb.exe", java_home=java_home,
                python=root / "python.exe",
            )
            self.assertEqual(env["ANDROID_HOME"], str(sdk.resolve()).replace("\\", "/"))
            self.assertEqual(env["ANDROID_ADB"], str(sdk / "platform-tools" / "adb.exe").replace("\\", "/"))
            self.assertEqual(env["GATE_PYTHON"], str(root / "python.exe").replace("\\", "/"))
            self.assertEqual(env["JAVA_HOME"], str(java_home).replace("\\", "/"))
            self.assertTrue(env["PATH"].startswith(str(sdk / "platform-tools")))
            self.assertEqual(env["KEEP"], "yes")
            self.assertEqual(inherited["JAVA_HOME"], "old-jdk")

    def test_windows_bootstrap_excludes_store_aliases_and_probes_candidates(self):
        bootstrap = (ROOT / ".github" / "scripts" / "run_i02_hev_acceptance.ps1").read_text(encoding="utf-8")
        batch = (ROOT / "gradlew.bat").read_text(encoding="utf-8")
        posix = (ROOT / "gradlew").read_text(encoding="utf-8")
        self.assertIn("WindowsApps", bootstrap)
        self.assertIn("py.exe", bootstrap)
        self.assertIn("& $pyLauncher.Source -0p", bootstrap)
        self.assertIn("Test-PythonExecutable", bootstrap)
        self.assertIn("& $Path -I -c", bootstrap)
        self.assertIn("sys.version_info", bootstrap)
        self.assertIn("$env:PATH -split [IO.Path]::PathSeparator", bootstrap)
        self.assertIn("Join-Path $directory 'python.exe'", bootstrap)
        self.assertIn("Get-Command python.exe -All", bootstrap)
        self.assertIn("Get-Command python -All", bootstrap)
        self.assertIn("no executable Python >=3.10 found", bootstrap)
        self.assertIn("Candidates: $searched", bootstrap)
        path_scan_mutant = bootstrap.replace("foreach ($directory in ($env:PATH -split [IO.Path]::PathSeparator)) {", "if ($false) {")
        with self.assertRaises(AssertionError):
            self.assertIn("foreach ($directory in ($env:PATH -split [IO.Path]::PathSeparator)) {", path_scan_mutant)
        self.assertIn("GATE_PYTHON", bootstrap)
        self.assertIn("-ge 10", bootstrap)
        self.assertIn("where py.exe", batch.lower())
        self.assertIn("py -3 -c \"import sys\"", batch)
        self.assertIn("ANDROID_LOG_BUNDLE_MANAGED", batch)
        self.assertIn("GATE_PYTHON", batch)
        self.assertIn("-c \"import sys\"", batch)
        self.assertIn("GATE_PYTHON", posix)
        self.assertIn("-c 'import sys'", posix)

    def test_posix_wrapper_falls_back_to_gradle_when_python_alias_cannot_execute(self):
        wrapper = ROOT / "gradlew"
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            aliases = root / "aliases"
            java_bin = root / "jdk" / "bin"
            aliases.mkdir()
            java_bin.mkdir(parents=True)
            java_log = root / "java-invocation.txt"
            for name in ("python", "python3"):
                alias = aliases / name
                alias.write_text("#!/bin/sh\necho 'Python was not found' >&2\nexit 49\n", encoding="utf-8")
                alias.chmod(0o755)
            java = java_bin / "java"
            java.write_text("#!/bin/sh\nprintf '%s\\n' \"$*\" > \"$JAVA_INVOCATION_LOG\"\nexit 17\n", encoding="utf-8")
            java.chmod(0o755)
            for publish_mode in ("0", "1"):
                env = os.environ.copy()
                env.update({
                    "PATH": f"{aliases}{os.pathsep}{env['PATH']}",
                    "JAVA_HOME": str(root / "jdk"),
                    "JAVA_INVOCATION_LOG": str(java_log),
                    "GRADLE_AUTO_LOG_PUBLISH": publish_mode,
                })
                java_log.unlink(missing_ok=True)
                result = subprocess.run(
                    [str(wrapper), "--version"], cwd=ROOT, env=env,
                    capture_output=True, text=True, timeout=15, check=False,
                )
                self.assertEqual(result.returncode, 17, result.stdout + result.stderr)
                self.assertTrue(java_log.is_file(), "Gradle's Java command must run despite the Python alias")
                self.assertIn("gradle-wrapper.jar", java_log.read_text(encoding="utf-8"))

    def test_acceptance_uses_project_launcher_with_checked_offline_override(self):
        runner = (ROOT / ".github" / "scripts" / "run_android_acceptance.sh").read_text(encoding="utf-8")
        launcher = (ROOT / "scripts" / "gradle.sh").read_text(encoding="utf-8")
        self.assertIn('readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/scripts/gradle.sh"', runner)
        self.assertIn('exec "$ROOT/gradlew" "$@"', launcher, "default path remains the checked-in Gradle wrapper")
        self.assertIn('provided_gradle="${ANDROID_GRADLE_BIN:-}"', launcher)
        self.assertNotIn('provided_gradle="${GRADLE_BIN:-}"', launcher)
        self.assertIn('expected_version', launcher, "offline binaries must match the pinned wrapper version")

    def test_setup_failure_is_reported_before_shell_gate_launch(self):
        args = argparse.Namespace(adb="adb", sdk=None, bash=None, no_publish_logs=True)
        with mock.patch.object(orchestrator, "_find_bash", return_value=None), \
                mock.patch.object(orchestrator, "_stream_gate") as stream:
            self.assertEqual(orchestrator.run_full_gate(args), 2)
            stream.assert_not_called()


if __name__ == "__main__":
    unittest.main()
