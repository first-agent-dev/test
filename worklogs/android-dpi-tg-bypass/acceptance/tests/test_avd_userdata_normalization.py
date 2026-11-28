from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / ".github" / "scripts"
sys.path.insert(0, str(SCRIPTS))
import normalize_avd_userdata_size as normalizer  # noqa: E402


class AvdUserdataNormalizationTest(unittest.TestCase):
    def test_collapses_duplicate_action_and_default_storage_and_ram_entries(self):
        with tempfile.TemporaryDirectory() as temporary:
            config = Path(temporary) / "config.ini"
            config.write_text(
                "hw.cpu.ncore=4\nhw.ramSize=2G\ndisk.dataPartition.size=6G\n# keep this comment\ndisk.dataPartition.size=4G\nhw.ramSize=4096M\nsdcard.size=512M\n",
                encoding="utf-8",
            )

            before, after = normalizer.normalize_config(config)
            text = config.read_text(encoding="utf-8")

            self.assertEqual(before, ["disk.dataPartition.size=6G", "disk.dataPartition.size=4G"])
            self.assertEqual(after, ["disk.dataPartition.size=4G"])
            self.assertEqual(text.count("disk.dataPartition.size="), 1)
            self.assertIn("# keep this comment", text)
            self.assertIn("hw.cpu.ncore=4", text)
            self.assertEqual(text.count("hw.ramSize="), 1)
            self.assertIn("hw.ramSize=4096M", text)
            self.assertIn("sdcard.size=512M", text)


if __name__ == "__main__":
    unittest.main()
