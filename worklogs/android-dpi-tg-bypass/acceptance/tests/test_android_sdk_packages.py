"""Tests for skipping repeated Android SDK package installation on hosted runners."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
HELPER = ROOT / ".github" / "scripts" / "ensure_android_sdk_packages.sh"

PACKAGES = {
    "platforms/android-37.0": None,
    "build-tools/37.0.0": None,
    "platform-tools/adb": "file",
    "ndk/27.2.12479018/source.properties": "file",
    "cmake/3.22.1/bin/cmake": "file",
}


class AndroidSdkPackagesTest(unittest.TestCase):
    def make_sdk(self, root: Path, installed: set[str], sdkmanager_exit: int = 0) -> tuple[Path, Path]:
        sdk = root / "sdk"
        manager = sdk / "cmdline-tools" / "latest" / "bin" / "sdkmanager"
        manager.parent.mkdir(parents=True)
        log = root / "sdkmanager.log"
        manager.write_text(
            "#!/usr/bin/env bash\nprintf '%s\\n' \"$@\" >> \"$SDKMANAGER_LOG\"\nexit \"$SDKMANAGER_EXIT\"\n",
            encoding="utf-8",
        )
        manager.chmod(0o755)
        for relative, file_marker in PACKAGES.items():
            if relative not in installed:
                continue
            path = sdk / relative
            if file_marker == "file":
                path.parent.mkdir(parents=True, exist_ok=True)
                path.touch()
            else:
                path.mkdir(parents=True, exist_ok=True)
        return sdk, log

    def run_helper(self, sdk: Path, log: Path, sdkmanager_exit: int = 0) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", str(HELPER)],
            cwd=ROOT,
            env=os.environ | {
                "ANDROID_HOME": str(sdk),
                "ANDROID_SDK_ROOT": str(sdk),
                "SDKMANAGER_LOG": str(log),
                "SDKMANAGER_EXIT": str(sdkmanager_exit),
            },
            capture_output=True,
            text=True,
            check=False,
            timeout=10,
        )

    def test_skips_sdkmanager_when_all_pinned_packages_exist(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk, log = self.make_sdk(root, set(PACKAGES))

            result = self.run_helper(sdk, log)

            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("skipping sdkmanager install", result.stdout)
            self.assertFalse(log.exists())

    def test_installs_only_missing_package_and_preserves_sdkmanager_status(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            missing = "platform-tools/adb"
            sdk, log = self.make_sdk(root, set(PACKAGES) - {missing})

            result = self.run_helper(sdk, log)

            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual(log.read_text(encoding="utf-8").splitlines(), ["--install", "platform-tools"])

        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            sdk, log = self.make_sdk(root, set(PACKAGES) - {"build-tools/37.0.0"})

            result = self.run_helper(sdk, log, sdkmanager_exit=29)

            self.assertEqual(result.returncode, 29)
            self.assertIn("build-tools;37.0.0", log.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
