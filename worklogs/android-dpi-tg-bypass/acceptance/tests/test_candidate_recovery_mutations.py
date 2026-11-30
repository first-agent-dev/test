"""Host harness tests for the Android candidate-recovery sensitivity runner."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_candidate_recovery_mutations.py"
spec = importlib.util.spec_from_file_location("run_candidate_recovery_mutations", SCRIPT)
assert spec and spec.loader
mutation = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = mutation
spec.loader.exec_module(mutation)


class CandidateRecoveryMutationRunnerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        source = self.root / mutation.ACTIVITY
        source.parent.mkdir(parents=True)
        source.write_bytes(
            b"activity setup\n"
            + mutation.UI_CALLER + b"\n"
            + mutation.JOURNAL_PRODUCER + b"\n"
            + mutation.STOPPED_RUNTIME_ANCHOR + b"\n"
        )
        self.original = source.read_bytes()
        self.gradle_calls: list[list[str]] = []
        self.expected_selectors = [
            mutation.SELECTOR,
            mutation.SELECTOR,
            mutation.SELECTOR,
            mutation.SELECTOR,
            mutation.STOPPED_SELECTOR,
            mutation.STOPPED_SELECTOR,
            mutation.STOPPED_SELECTOR,
        ]
        self.adb_calls: list[list[str]] = []
        self.package_queries = 0
        self.clear_calls = 0
        self.app_installed = False
        self.package_query_status = 0
        self.clear_status = 0
        self.package_output_override: str | None = None

    def tearDown(self):
        self.temp.cleanup()

    def fake_run(self, command, cwd, **kwargs):
        command = list(command)
        self.assertEqual(Path(cwd), self.root)
        if command[0] == "fake-adb":
            self.adb_calls.append(command)
            if "list" in command and "packages" in command:
                self.package_queries += 1
                output = self.package_output_override
                if output is None:
                    output = f"package:{mutation.PACKAGE}\n" if self.app_installed else ""
                if self.package_query_status:
                    output = "device offline"
                return type("Completed", (), {"returncode": self.package_query_status, "stdout": output})()
            if "clear" in command:
                self.clear_calls += 1
                status = self.clear_status if self.app_installed else 1
                output = "Success" if status == 0 else "Failed"
                return type("Completed", (), {"returncode": status, "stdout": output})()
            self.fail(f"Unexpected fake adb command: {command}")

        self.gradle_calls.append(command)
        self.app_installed = True  # connectedAndroidTest installs the app before executing selectors
        self.assertIn(":app:connectedDebugAndroidTest", command)
        selected = next(arg.split("=", 1)[1] for arg in command if arg.startswith("-Pandroid.testInstrumentationRunnerArguments.class="))
        self.assertEqual(selected, self.expected_selectors[len(self.gradle_calls) - 1])
        source = (self.root / mutation.ACTIVITY).read_bytes()
        if mutation.JOURNAL_BYPASS in source:
            passed, message = False, "The durable recovery journal must be committed before host-side process interruption"
        elif mutation.UI_BYPASS in source:
            passed, message = False, "Process-death preparation must reach a running candidate"
        elif selected == mutation.STOPPED_SELECTOR and mutation.STOPPED_RUNTIME_BYPASS in source:
            passed, message = False, mutation.STOPPED_RUNTIME_ORACLE
        else:
            passed, message = True, ""

        result_dir = self.root / mutation.RESULTS / "test-device" / "debug"
        result_dir.mkdir(parents=True, exist_ok=True)
        failure = "" if passed else f'<failure message="{message}">{message}</failure>'
        selected_class, selected_method = selected.rsplit("#", 1)
        (result_dir / "TEST-exact.xml").write_text(
            "<testsuites><testsuite tests=\"1\" failures=\"{}\" errors=\"0\" skipped=\"0\">"
            "<testcase classname=\"{}\" name=\"{}\">{}</testcase>"
            "</testsuite></testsuites>".format(
                0 if passed else 1,
                selected_class,
                selected_method,
                failure,
            ),
            encoding="utf-8",
        )
        self.app_installed = False  # model connected-test teardown/uninstall at a lane boundary
        return type("Completed", (), {"returncode": 0 if passed else 1, "stdout": "synthetic Gradle output"})()

    def test_baseline_targeted_mutations_and_restoration_are_fail_closed(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")

        self.assertEqual(len(self.gradle_calls), 7)
        self.assertEqual(self.package_queries, 8)
        self.assertEqual(self.clear_calls, 0, "an absent package is clean at each connected-test lane boundary")
        self.assertEqual(len(self.adb_calls), 8)
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)
        for phase in (
            "baseline",
            "candidate-journal-producer-removed",
            "candidate-ui-caller-bypassed",
            "restored",
            "stopped-baseline",
            "stopped-runtime-marker-omitted",
            "stopped-restored",
        ):
            artifacts = list((self.root / mutation.ARTIFACTS / phase).glob("junit-*.xml"))
            self.assertEqual(len(artifacts), 1, phase)
            self.assertTrue((self.root / mutation.ARTIFACTS / phase / "gradle.log").is_file())
        self.assertEqual(list((self.root / mutation.RESULTS).rglob("TEST-*.xml")), [])

    def test_body_only_android_assertion_header_counts_as_the_exact_targeted_kill(self):
        expected = mutation.MUTATIONS[0].expected_failure

        def android_reporter_format(command, cwd, **kwargs):
            completed = self.fake_run(command, cwd, **kwargs)
            command = list(command)
            source = (self.root / mutation.ACTIVITY).read_bytes()
            if command[0] != "fake-adb" and mutation.JOURNAL_BYPASS in source:
                report = next((self.root / mutation.RESULTS).rglob("TEST-*.xml"))
                xml_root = ET.parse(report).getroot()
                failure = xml_root.find(".//failure")
                self.assertIsNotNone(failure)
                assert failure is not None
                failure.attrib.pop("message", None)
                failure.text = (
                    f"\njava.lang.AssertionError: {expected}\n"
                    "    at dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest"
                    "(DpiRecoveryAcceptanceTest.kt:88)\n"
                )
                ET.ElementTree(xml_root).write(report, encoding="unicode")
            return completed

        with patch.object(mutation.subprocess, "run", side_effect=android_reporter_format):
            mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")

        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)

    def test_wrong_assertion_reason_does_not_count_as_a_mutation_kill(self):
        def wrong_reason(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                if "list" in command and "packages" in command:
                    output = f"package:{mutation.PACKAGE}\n" if self.app_installed else ""
                    return type("Completed", (), {"returncode": 0, "stdout": output})()
                if "clear" in command:
                    return type("Completed", (), {"returncode": 0, "stdout": "Success"})()
                self.fail(f"Unexpected fake adb command: {command}")
            self.gradle_calls.append(command)
            phase_number = len(self.gradle_calls)
            result_dir = self.root / mutation.RESULTS / "test" / "debug"
            result_dir.mkdir(parents=True, exist_ok=True)
            failure = (
                '<failure message="unrelated assertion">not the intended oracle</failure>'
                if phase_number == 2 else ""
            )
            (result_dir / "TEST-wrong.xml").write_text(
                f'<testsuite><testcase classname="{mutation.SELECTOR_CLASS}" name="{mutation.SELECTOR_METHOD}">'
                f"{failure}</testcase></testsuite>",
                encoding="utf-8",
            )
            return type("Completed", (), {"returncode": 1 if failure else 0, "stdout": "synthetic Gradle output"})()

        with patch.object(mutation.subprocess, "run", side_effect=wrong_reason):
            with self.assertRaisesRegex(mutation.MutationError, "expected exact collected assertion message"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)

    def test_missing_exact_selector_is_not_accepted_and_restores_source(self):
        def no_xml(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                if "list" in command and "packages" in command:
                    output = f"package:{mutation.PACKAGE}\n" if self.app_installed else ""
                    return type("Completed", (), {"returncode": 0, "stdout": output})()
                if "clear" in command:
                    return type("Completed", (), {"returncode": 0, "stdout": "Success"})()
                self.fail(f"Unexpected fake adb command: {command}")
            self.gradle_calls.append(command)
            return type("Completed", (), {"returncode": 1, "stdout": "instrumentation did not collect"})()

        with patch.object(mutation.subprocess, "run", side_effect=no_xml):
            with self.assertRaisesRegex(mutation.MutationError, "expected exactly"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)

    def test_package_query_failure_blocks_android_mutations(self):
        self.package_query_status = 1
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            with self.assertRaisesRegex(mutation.MutationError, "could not query installed target app"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)
        self.assertEqual(self.gradle_calls, [])
        self.assertEqual(self.clear_calls, 0)

    def test_absent_package_is_fresh_state_without_clear(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation._reset_target_data(self.root, "fake-adb")
        self.assertEqual(self.package_queries, 1)
        self.assertEqual(self.clear_calls, 0)
        self.assertEqual(self.adb_calls[0][-3:], ["list", "packages", mutation.PACKAGE])

    def test_similarly_named_package_is_not_cleared(self):
        self.package_output_override = f"package:{mutation.PACKAGE}.debug\n"
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation._reset_target_data(self.root, "fake-adb")
        self.assertEqual(self.package_queries, 1)
        self.assertEqual(self.clear_calls, 0)

    def test_installed_package_clear_failure_blocks_android_mutations(self):
        self.app_installed = True
        self.clear_status = 1
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            with self.assertRaisesRegex(mutation.MutationError, "could not reset target app data"):
                mutation._reset_target_data(self.root, "fake-adb")
        self.assertEqual(self.package_queries, 1)
        self.assertEqual(self.clear_calls, 1)
        self.assertEqual(self.gradle_calls, [])


if __name__ == "__main__":
    unittest.main()
