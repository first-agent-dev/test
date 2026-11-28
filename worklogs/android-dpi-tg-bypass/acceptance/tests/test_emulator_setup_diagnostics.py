from __future__ import annotations

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "capture_emulator_setup.py"


class EmulatorSetupDiagnosticsTest(unittest.TestCase):
    def test_captures_configured_partition_before_emulator_launch(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            avd_home = root / "avd"
            config = avd_home / "test.avd" / "config.ini"
            config.parent.mkdir(parents=True)
            config.write_text(
                "hw.cpu.ncore=4\nhw.ramSize=4096M\nvm.heapSize=512M\ndisk.dataPartition.size=4G\nsdcard.size=512M\n",
                encoding="utf-8",
            )
            android_home = root / "sdk"
            emulator = android_home / "emulator" / "emulator"
            emulator.parent.mkdir(parents=True)
            emulator.write_text("#!/bin/sh\necho 'Android emulator version test'\n", encoding="utf-8")
            emulator.chmod(0o755)
            diagnostics = root / "diagnostics.txt"
            env = os.environ | {
                "ANDROID_AVD_HOME": str(avd_home),
                "ANDROID_HOME": str(android_home),
                "EMULATOR_DIAGNOSTICS_FILE": str(diagnostics),
                "DIAGNOSTIC_TEST_SECRET": "must-not-be-captured",
                "GITHUB_ACTIONS": "true",
            }

            result = subprocess.run(
                [sys.executable, str(SCRIPT)],
                cwd=ROOT,
                env=env,
                check=False,
                capture_output=True,
                text=True,
                timeout=30,
            )

            self.assertEqual(result.returncode, 0, result.stderr)
            report = diagnostics.read_text(encoding="utf-8")
            self.assertIn("disk.dataPartition.size=4G", report)
            self.assertIn("hw.cpu.ncore=4", report)
            self.assertIn("hw.ramSize=4096M", report)
            self.assertIn("Android emulator version test", report)
            self.assertIn("df -h", report)
            self.assertIn("no credentials or environment dump", report)
            self.assertNotIn("must-not-be-captured", report)
            self.assertIn("disk.dataPartition.size=4G", result.stdout)
            self.assertIn("::notice title=Android emulator pre-launch diagnostics::", result.stdout)
            self.assertNotIn("must-not-be-captured", result.stdout)


if __name__ == "__main__":
    unittest.main()
