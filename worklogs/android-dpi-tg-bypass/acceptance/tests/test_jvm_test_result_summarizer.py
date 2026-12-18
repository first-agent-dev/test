"""Contract tests for full Gradle discovery and strict JVM JUnit XML collection."""
from __future__ import annotations

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[4]
SUMMARIZER = ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py"


class JvmTestResultSummarizerTest(unittest.TestCase):
    def setUp(self):
        self._temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self._temporary.cleanup)
        self.root = Path(self._temporary.name)
        self.sources = self.root / "src" / "test"
        self.reports = self.root / "reports"
        self.sources.mkdir(parents=True)
        self.reports.mkdir()

    def write_source(self, class_name: str, *methods: str, package: str = "example.acceptance") -> None:
        package_dir = self.sources.joinpath(*package.split("."))
        package_dir.mkdir(parents=True, exist_ok=True)
        declarations = "\n".join(f"    @Test\n    fun {method}() {{}}" for method in methods)
        source = (
            f"package {package}\n\n"
            "import org.junit.Test\n\n"
            f"class {class_name} {{\n{declarations}\n}}\n"
        )
        (package_dir / f"{class_name}.kt").write_text(source, encoding="utf-8")

    def write_report(
        self,
        cases: list[tuple[str, str, str]],
        *,
        filename: str = "TEST-synthetic.xml",
        suite_overrides: dict[str, str] | None = None,
    ) -> Path:
        counts = {"tests": len(cases), "failures": 0, "errors": 0, "skipped": 0}
        for _, _, outcome in cases:
            if outcome in {"failure", "error", "skipped"}:
                counts[{"failure": "failures", "error": "errors", "skipped": "skipped"}[outcome]] += 1
        if suite_overrides:
            counts.update({key: int(value) for key, value in suite_overrides.items()})
        suite = ET.Element("testsuite", {key: str(value) for key, value in counts.items()})
        for classname, method, outcome in cases:
            case = ET.SubElement(suite, "testcase", classname=classname, name=method, time="0.01")
            if outcome != "pass":
                marker = ET.SubElement(case, outcome, message=f"synthetic {outcome}")
                marker.text = f"contract-level {outcome} detail"
        path = self.reports / filename
        ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)
        return path

    def run_summarizer(self, *, summary_path: Path | None = None) -> subprocess.CompletedProcess[str]:
        environment = os.environ.copy()
        if summary_path is not None:
            environment["GITHUB_STEP_SUMMARY"] = str(summary_path)
        return subprocess.run(
            [
                sys.executable,
                str(SUMMARIZER),
                "--report-root",
                str(self.reports),
                "--source-root",
                str(self.sources),
            ],
            cwd=ROOT,
            env=environment,
            capture_output=True,
            text=True,
            check=False,
            timeout=10,
        )

    def test_full_discovered_source_inventory_matches_real_xml_and_step_summary(self):
        self.write_source("AlphaTest", "parsesValue", "rejectsMalformedValue")
        self.write_source("BetaTest", "persistsLastGood")
        self.write_report(
            [
                ("example.acceptance.AlphaTest", "parsesValue", "pass"),
                ("example.acceptance.AlphaTest", "rejectsMalformedValue", "pass"),
                ("example.acceptance.BetaTest", "persistsLastGood", "pass"),
            ]
        )
        summary_path = self.root / "step-summary.md"

        completed = self.run_summarizer(summary_path=summary_path)

        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("Declared 3 JVM @Test method(s)", completed.stdout)
        self.assertIn("Collected 3 tests: 3 passed, 0 failed, 0 errors, 0 skipped", completed.stdout)
        self.assertIn("example.acceptance.AlphaTest#rejectsMalformedValue", completed.stdout)
        self.assertIn("GATE: PASS", completed.stdout)
        self.assertIn("GATE: PASS", summary_path.read_text(encoding="utf-8"))

    def test_missing_xml_is_a_hard_failure_even_when_sources_exist(self):
        self.write_source("AlphaTest", "parsesValue")

        completed = self.run_summarizer()

        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("No JVM test XML reports found", completed.stdout)
        self.assertIn("No JVM testcase results were collected", completed.stdout)

    def test_zero_collected_results_fails_instead_of_treating_empty_suite_as_pass(self):
        self.write_source("AlphaTest", "parsesValue")
        self.write_report([])

        completed = self.run_summarizer()

        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("No JVM testcase results were collected", completed.stdout)
        self.assertIn("source/XML inventory mismatch", completed.stdout)

    def test_missing_or_unexpected_source_selector_fails_exact_collection_check(self):
        self.write_source("AlphaTest", "parsesValue", "rejectsMalformedValue")
        self.write_report([("example.acceptance.AlphaTest", "parsesValue", "pass")])

        missing = self.run_summarizer()

        self.assertEqual(missing.returncode, 1, missing.stdout + missing.stderr)
        self.assertIn("missing=[('example.acceptance.AlphaTest', 'rejectsMalformedValue')]", missing.stdout)

        self.write_report(
            [
                ("example.acceptance.AlphaTest", "parsesValue", "pass"),
                ("example.acceptance.AlphaTest", "rejectsMalformedValue", "pass"),
                ("example.acceptance.AlphaTest", "notDeclared", "pass"),
            ]
        )
        unexpected = self.run_summarizer()
        self.assertEqual(unexpected.returncode, 1, unexpected.stdout + unexpected.stderr)
        self.assertIn("unexpected=[('example.acceptance.AlphaTest', 'notDeclared')]", unexpected.stdout)

    def test_duplicate_xml_selector_is_rejected(self):
        self.write_source("AlphaTest", "parsesValue")
        self.write_report(
            [
                ("example.acceptance.AlphaTest", "parsesValue", "pass"),
                ("example.acceptance.AlphaTest", "parsesValue", "pass"),
            ]
        )

        completed = self.run_summarizer()

        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("Duplicate JVM testcase selector", completed.stdout)

    def test_failure_error_and_skip_each_fail_the_gate(self):
        for outcome, expected_message in (
            ("failure", "JVM test(s) failed"),
            ("error", "JVM test(s) errored"),
            ("skipped", "JVM test(s) were skipped"),
        ):
            with self.subTest(outcome=outcome):
                for report in self.reports.glob("TEST-*.xml"):
                    report.unlink()
                self.write_source("AlphaTest", "parsesValue")
                self.write_report([("example.acceptance.AlphaTest", "parsesValue", outcome)])

                completed = self.run_summarizer()

                self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
                self.assertIn(expected_message, completed.stdout)
                expected_outcome = {"failure": "FAIL", "error": "ERROR", "skipped": "SKIPPED"}[outcome]
                self.assertIn(f"**{expected_outcome}**", completed.stdout)

    def test_malformed_xml_and_inconsistent_suite_counters_are_rejected(self):
        self.write_source("AlphaTest", "parsesValue")
        (self.reports / "TEST-broken.xml").write_text("<testsuite><testcase>", encoding="utf-8")
        malformed = self.run_summarizer()
        self.assertEqual(malformed.returncode, 1, malformed.stdout + malformed.stderr)
        self.assertIn("Could not parse", malformed.stdout)

        (self.reports / "TEST-broken.xml").unlink()
        self.write_report(
            [("example.acceptance.AlphaTest", "parsesValue", "failure")],
            suite_overrides={"failures": "0"},
        )
        inconsistent = self.run_summarizer()
        self.assertEqual(inconsistent.returncode, 1, inconsistent.stdout + inconsistent.stderr)
        self.assertIn("JUnit XML suite counter mismatch", inconsistent.stdout)

    def test_source_annotation_without_a_matching_test_class_fails_inventory_scan(self):
        self.write_source("AlphaTest", "parsesValue")
        file_path = self.sources / "example" / "acceptance" / "AlphaTest.kt"
        file_path.write_text(
            "package example.acceptance\nimport org.junit.Test\nclass DifferentTest {\n @Test\n fun parsesValue() {}\n}\n",
            encoding="utf-8",
        )

        completed = self.run_summarizer()

        self.assertEqual(completed.returncode, 1, completed.stdout + completed.stderr)
        self.assertIn("test source class does not match filename", completed.stdout)


if __name__ == "__main__":
    unittest.main()
