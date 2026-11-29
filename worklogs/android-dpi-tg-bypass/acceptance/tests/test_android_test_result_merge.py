"""Contract tests for strict merging of isolated Android instrumentation phases."""
from __future__ import annotations

from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
MERGER = ROOT / ".github" / "scripts" / "merge_android_test_results.py"


class AndroidTestResultMergeTest(unittest.TestCase):
    def test_merges_phase_cases_and_preserves_assertion_status_and_time(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            first = root / "full" / "TEST-one.xml"
            second = root / "recovery" / "TEST-two.xml"
            first.parent.mkdir()
            second.parent.mkdir()
            first.write_text(
                '<testsuite tests="1"><testcase classname="example.Full" name="works" time="1.25" /></testsuite>',
                encoding="utf-8",
            )
            second.write_text(
                '<testsuite tests="1"><testcase classname="example.Recovery" name="restores" time="2.5">'
                '<failure message="expected recovery assertion">journal missing</failure></testcase></testsuite>',
                encoding="utf-8",
            )
            output = root / "merged" / "TEST-phased.xml"
            completed = subprocess.run(
                [sys.executable, str(MERGER), "--output", str(output), str(first), str(second)],
                cwd=ROOT,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            suite = ET.parse(output).getroot()
            self.assertEqual(suite.attrib["tests"], "2")
            self.assertEqual(suite.attrib["failures"], "1")
            self.assertEqual(suite.attrib["time"], "3.750")
            cases = suite.findall("testcase")
            self.assertEqual([(c.attrib["classname"], c.attrib["name"]) for c in cases], [
                ("example.Full", "works"),
                ("example.Recovery", "restores"),
            ])
            self.assertEqual(cases[1].find("failure").attrib["message"], "expected recovery assertion")

    def test_duplicate_selector_across_phases_fails_closed_without_replacing_output(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            inputs = []
            for name in ("full", "recovery"):
                report = root / name / "TEST-duplicate.xml"
                report.parent.mkdir()
                report.write_text(
                    '<testsuite><testcase classname="example.Duplicate" name="same" /></testsuite>',
                    encoding="utf-8",
                )
                inputs.append(report)
            output = root / "merged.xml"
            output.write_text("previous verified output", encoding="utf-8")
            completed = subprocess.run(
                [sys.executable, str(MERGER), "--output", str(output), *(str(item) for item in inputs)],
                cwd=ROOT,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 1)
            self.assertIn("duplicate Android selector across phases", completed.stderr)
            self.assertEqual(output.read_text(encoding="utf-8"), "previous verified output")

    def test_empty_or_malformed_phase_report_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            empty = root / "empty.xml"
            empty.write_text("<testsuite tests=\"0\" />", encoding="utf-8")
            output = root / "merged.xml"
            completed = subprocess.run(
                [sys.executable, str(MERGER), "--output", str(output), str(empty)],
                cwd=ROOT,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 1)
            self.assertIn("contains no testcases", completed.stderr)
            self.assertFalse(output.exists())


if __name__ == "__main__":
    unittest.main()
