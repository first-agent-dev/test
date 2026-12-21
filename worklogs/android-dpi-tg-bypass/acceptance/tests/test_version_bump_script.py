import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
BUMP = ROOT / "scripts" / "bump_version.py"

BUILD_TEMPLATE = '''android {
    defaultConfig {
        applicationId = "dev.firstagent.androidbypass"
        versionCode = __CODE__
        versionName = "__NAME__"
    }
}
'''


def build_text(code: int, name: str) -> str:
    return BUILD_TEMPLATE.replace("__CODE__", str(code)).replace("__NAME__", name)


def run_bump(build_file: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(
        [sys.executable, str(BUMP), "--file", str(build_file), *args],
        capture_output=True,
        text=True,
    )


class VersionBumpScriptTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.build_file = Path(self.tmp.name) / "build.gradle.kts"
        self.build_file.write_text(build_text(7, "0.6.1-rc-2"), encoding="utf-8")

    def test_bumps_code_by_one_and_sets_name_and_prints_the_tag(self):
        result = run_bump(self.build_file, "--version-name", "0.6.1-rc-3")
        self.assertEqual(result.returncode, 0, result.stderr)
        text = self.build_file.read_text(encoding="utf-8")
        self.assertIn("versionCode = 8", text)
        self.assertIn('versionName = "0.6.1-rc-3"', text)
        self.assertIn("suggested release tag: v0.6.1-rc-3", result.stdout)

    def test_dry_run_never_writes(self):
        result = run_bump(self.build_file, "--version-name", "0.6.1-rc-3", "--dry-run")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.build_file.read_text(encoding="utf-8"), build_text(7, "0.6.1-rc-2"))

    def test_rejects_version_code_regression(self):
        result = run_bump(self.build_file, "--version-name", "0.6.1-rc-3", "--version-code", "7")
        self.assertEqual(result.returncode, 2)
        self.assertIn("strictly increase", result.stderr)
        self.assertIn('versionName = "0.6.1-rc-2"', self.build_file.read_text(encoding="utf-8"))

    def test_rejects_malformed_version_name(self):
        result = run_bump(self.build_file, "--version-name", "0.6.1 rc 3")
        self.assertEqual(result.returncode, 2)
        self.assertIn("does not match", result.stderr)


if __name__ == "__main__":
    unittest.main()
