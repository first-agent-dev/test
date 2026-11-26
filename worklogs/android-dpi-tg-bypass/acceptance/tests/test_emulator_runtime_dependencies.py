from __future__ import annotations

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "ensure_emulator_runtime.py"
sys.path.insert(0, str(SCRIPT.parent))
import ensure_emulator_runtime as runtime  # noqa: E402


class EmulatorRuntimeDependencyTest(unittest.TestCase):
    def test_falls_back_to_t64_package_and_verifies_emulator(self):
        commands: list[list[str]] = []
        seen_ldconfig = 0

        def fake_runner(command: list[str]) -> tuple[int, str]:
            nonlocal seen_ldconfig
            commands.append(command)
            if command == ["ldconfig", "-p"]:
                seen_ldconfig += 1
                return (0, "") if seen_ldconfig == 1 else (0, "libpulse.so.0 => /lib/libpulse.so.0")
            if command == ["sudo", "apt-get", "update"]:
                return 0, "package indexes updated"
            if command == ["sudo", "apt-get", "install", "-y", "libpulse0"]:
                return 100, "package unavailable"
            if command == ["sudo", "apt-get", "install", "-y", "libpulse0t64"]:
                return 0, "libpulse0t64 installed"
            if command[-1:] == ["-version"]:
                return 0, "Android emulator version 37.0"
            raise AssertionError(f"unexpected command: {command}")

        status, report = runtime.collect_diagnostics(Path("/test/sdk"), fake_runner)

        self.assertEqual(status, 0)
        self.assertIn("libpulse0t64 installed", report)
        self.assertIn("Android emulator version 37.0", report)
        self.assertIn("libpulse.so.0 => /lib/libpulse.so.0", report)
        self.assertNotIn("libc.so.6", report)
        self.assertIn(["sudo", "apt-get", "install", "-y", "libpulse0t64"], commands)

    def test_emulator_failure_collects_missing_shared_library_details(self):
        seen_ldconfig = 0

        def fake_runner(command: list[str]) -> tuple[int, str]:
            nonlocal seen_ldconfig
            if command == ["ldconfig", "-p"]:
                seen_ldconfig += 1
                return (0, "") if seen_ldconfig == 1 else (0, "libpulse.so.0 => /lib/libpulse.so.0")
            if command == ["sudo", "apt-get", "update"]:
                return 0, "updated"
            if command[-2:] == ["-y", "libpulse0"]:
                return 0, "installed"
            if command[-1:] == ["-version"]:
                return 127, "qemu: error while loading a shared library"
            if command[0] == "ldd":
                return 0, "libmissing-runtime.so.0 => not found"
            raise AssertionError(f"unexpected command: {command}")

        status, report = runtime.collect_diagnostics(Path("/test/sdk"), fake_runner)
        annotation = runtime.github_annotation("error", report)

        self.assertEqual(status, 127)
        self.assertIn("libmissing-runtime.so.0 => not found", report)
        self.assertIn("::error title=Android emulator runtime dependencies::", annotation)
        self.assertNotIn("\n", annotation)


if __name__ == "__main__":
    unittest.main()
