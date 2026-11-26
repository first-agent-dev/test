from __future__ import annotations

import shutil
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / ".github" / "scripts"
sys.path.insert(0, str(SCRIPTS))
import free_emulator_runner_space as disk_cleanup  # noqa: E402


def df_output(available: int) -> str:
    return (
        "Filesystem 1024-blocks Used Available Capacity Mounted on\n"
        f"/dev/root 72000000 66000000 {available} 92% /"
    )


class EmulatorRunnerDiskSpaceTest(unittest.TestCase):
    def test_removes_only_unused_toolchains_and_enforces_minimum_free_space(self):
        with tempfile.TemporaryDirectory() as temporary:
            dotnet = Path(temporary) / "dotnet"
            ghc = Path(temporary) / "ghc"
            dotnet.mkdir()
            ghc.mkdir()
            (dotnet / "marker").write_text("unused", encoding="utf-8")
            (ghc / "marker").write_text("unused", encoding="utf-8")
            df_calls = 0
            removed: list[str] = []

            def fake_runner(command: list[str]) -> tuple[int, str]:
                nonlocal df_calls
                if command[:3] == ["df", "-Pk", "/"]:
                    df_calls += 1
                    return 0, df_output(5_800_000 if df_calls == 1 else 10_200_000)
                if command[:2] == ["du", "-sk"]:
                    return 0, f"100000 {command[2]}"
                if command[:4] == ["sudo", "rm", "-rf", "--"]:
                    path = Path(command[4])
                    removed.append(str(path))
                    shutil.rmtree(path)
                    return 0, ""
                if command == ["sudo", "apt-get", "clean"]:
                    return 0, ""
                raise AssertionError(f"unexpected command: {command}")

            status, report = disk_cleanup.free_runner_space([dotnet, ghc], fake_runner)

            self.assertEqual(status, 0)
            self.assertEqual(set(removed), {str(dotnet), str(ghc)})
            self.assertFalse(dotnet.exists())
            self.assertFalse(ghc.exists())
            self.assertIn("Available after cleanup: 10200000 KiB", report)
            self.assertIn("required minimum: 9000000 KiB", report)

    def test_fails_fast_when_cleanup_does_not_free_enough_space(self):
        df_calls = 0

        def fake_runner(command: list[str]) -> tuple[int, str]:
            nonlocal df_calls
            if command[:3] == ["df", "-Pk", "/"]:
                df_calls += 1
                return 0, df_output(5_800_000 if df_calls == 1 else 8_500_000)
            if command == ["sudo", "apt-get", "clean"]:
                return 0, ""
            raise AssertionError(f"unexpected command: {command}")

        status, report = disk_cleanup.free_runner_space([], fake_runner)
        annotation = disk_cleanup.github_annotation("error", report)

        self.assertEqual(status, 1)
        self.assertIn("required minimum: 9000000 KiB", report)
        self.assertIn("::error title=Android emulator runner disk capacity::", annotation)


if __name__ == "__main__":
    unittest.main()
