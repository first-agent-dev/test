"""Host-side tests for the Android Slice 3.1 producer/caller mutation runner."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_candidate_data_mutations.py"
spec = importlib.util.spec_from_file_location("run_candidate_data_mutations", SCRIPT)
assert spec and spec.loader
mutation = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = mutation
spec.loader.exec_module(mutation)


class CandidateDataMutationRunnerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        hostlist = self.root / mutation.HOSTLIST_SOURCE
        activity = self.root / mutation.ACTIVITY_SOURCE
        hostlist.parent.mkdir(parents=True, exist_ok=True)
        activity.parent.mkdir(parents=True, exist_ok=True)
        hostlist.write_bytes(b"hostlist source\n" + mutation.HOSTLIST_VALIDATION + b"\ndone\n")
        activity.write_bytes(b"activity source\n" + mutation.REPORT_CALL + b"\n")
        self.originals = {path: (self.root / path).read_bytes() for path in (mutation.HOSTLIST_SOURCE, mutation.ACTIVITY_SOURCE)}
        self.gradle_calls: list[list[str]] = []
        self.adb_calls: list[list[str]] = []
        self.package_queries = 0
        self.clear_calls = 0
        self.app_installed = False
        self.package_query_status = 0
        self.clear_status = 0

    def tearDown(self):
        self.temp.cleanup()

    def fake_run(self, command, cwd, **kwargs):
        command = list(command)
        self.assertEqual(Path(cwd), self.root)
        if command[0] == "fake-adb":
            self.adb_calls.append(command)
            if "list" in command and "packages" in command:
                self.package_queries += 1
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
        argument = next(item for item in command if item.startswith("-Pandroid.testInstrumentationRunnerArguments.class="))
        selectors = argument.split("=", 1)[1].split(",")
        host_source = (self.root / mutation.HOSTLIST_SOURCE).read_bytes()
        activity_source = (self.root / mutation.ACTIVITY_SOURCE).read_bytes()
        cases = []
        for selector in selectors:
            passed, detail = True, ""
            if mutation.HOSTLIST_MUTANT in host_source and selector == mutation.HOSTLIST_SELECTOR:
                passed, detail = False, mutation.MUTATIONS[0].expected_failure
            if mutation.REPORT_MUTANT in activity_source and selector == mutation.REPORT_SELECTOR:
                passed, detail = False, mutation.MUTATIONS[1].expected_failure
            failure = "" if passed else f'<failure message="{detail}">{detail}</failure>'
            class_name, method_name = selector.rsplit("#", 1)
            cases.append(
                f'<testcase classname="{class_name}" name="{method_name}">{failure}</testcase>'
            )
        result_dir = self.root / mutation.RESULTS / "test-device" / "debug"
        result_dir.mkdir(parents=True, exist_ok=True)
        xml = f'<testsuite tests="{len(cases)}">{"".join(cases)}</testsuite>'
        (result_dir / "TEST-candidate-data.xml").write_text(xml, encoding="utf-8")
        failed = any("<failure " in case for case in cases)
        self.app_installed = False  # model connected-test teardown/uninstall at a lane boundary
        return type("Completed", (), {"returncode": 1 if failed else 0, "stdout": "synthetic Gradle output"})()

    def test_both_targeted_mutations_are_killed_and_sources_restored(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")

        self.assertEqual(len(self.gradle_calls), 5)
        self.assertEqual(self.package_queries, 5)
        self.assertEqual(self.clear_calls, 0, "an absent package is clean at each connected-test lane boundary")
        self.assertEqual(len(self.adb_calls), 5)
        for path, original in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), original)
        self.assertEqual(list((self.root / mutation.RESULTS).rglob("TEST-*.xml")), [])
        expected_phases = (
            "baseline-hostlist",
            "baseline-manual-report",
            "cidr-hostlist-accepted",
            "manual-report-claims-automatic-connectivity",
            "restored",
        )
        for phase in expected_phases:
            phase_dir = self.root / mutation.ARTIFACTS / phase
            self.assertTrue((phase_dir / "gradle.log").is_file(), phase)
            self.assertEqual(len(list(phase_dir.glob("junit-*.xml"))), 1, phase)

    def test_body_only_android_assertion_header_counts_as_the_exact_targeted_kill(self):
        expected = mutation.MUTATIONS[0].expected_failure

        def android_reporter_format(command, cwd, **kwargs):
            completed = self.fake_run(command, cwd, **kwargs)
            command = list(command)
            source = (self.root / mutation.HOSTLIST_SOURCE).read_bytes()
            if command[0] != "fake-adb" and mutation.HOSTLIST_MUTANT in source:
                report = next((self.root / mutation.RESULTS).rglob("TEST-*.xml"))
                xml_root = ET.parse(report).getroot()
                failure = xml_root.find(".//failure")
                self.assertIsNotNone(failure)
                assert failure is not None
                failure.attrib.pop("message", None)
                failure.text = (
                    f"\njava.lang.AssertionError: {expected}\n"
                    "    at dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest"
                    "(DpiDataAcceptanceTest.kt:54)\n"
                )
                ET.ElementTree(xml_root).write(report, encoding="unicode")
            return completed

        with patch.object(mutation.subprocess, "run", side_effect=android_reporter_format):
            mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")

        self.assertEqual((self.root / mutation.HOSTLIST_SOURCE).read_bytes(), self.originals[mutation.HOSTLIST_SOURCE])
        self.assertEqual((self.root / mutation.ACTIVITY_SOURCE).read_bytes(), self.originals[mutation.ACTIVITY_SOURCE])

    def test_unrelated_failure_is_not_accepted_as_a_targeted_kill(self):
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
            selector = next(item.split("=", 1)[1] for item in command if item.startswith("-Pandroid.testInstrumentationRunnerArguments.class="))
            host_source = (self.root / mutation.HOSTLIST_SOURCE).read_bytes()
            failure = (
                '<failure message="unrelated assertion">not the hostlist rejection oracle</failure>'
                if mutation.HOSTLIST_MUTANT in host_source
                else ""
            )
            class_name, method_name = selector.rsplit("#", 1)
            result_dir = self.root / mutation.RESULTS / "test" / "debug"
            result_dir.mkdir(parents=True, exist_ok=True)
            (result_dir / "TEST-wrong.xml").write_text(
                f'<testsuite><testcase classname="{class_name}" name="{method_name}">{failure}</testcase></testsuite>',
                encoding="utf-8",
            )
            return type("Completed", (), {"returncode": 1 if failure else 0, "stdout": "synthetic"})()

        with patch.object(mutation.subprocess, "run", side_effect=wrong_reason):
            with self.assertRaisesRegex(mutation.MutationError, "expected exact collected assertion message"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        for path, original in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), original)

    def test_exact_selector_collection_is_required(self):
        def no_result(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                if "list" in command and "packages" in command:
                    output = f"package:{mutation.PACKAGE}\n" if self.app_installed else ""
                    return type("Completed", (), {"returncode": 0, "stdout": output})()
                if "clear" in command:
                    return type("Completed", (), {"returncode": 0, "stdout": "Success"})()
                self.fail(f"Unexpected fake adb command: {command}")
            self.gradle_calls.append(command)
            return type("Completed", (), {"returncode": 1, "stdout": "selector not collected"})()

        with patch.object(mutation.subprocess, "run", side_effect=no_result):
            with self.assertRaisesRegex(mutation.MutationError, "expected exact Android selectors"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        for path, original in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), original)

    def test_package_query_failure_blocks_all_gradle_phases(self):
        self.package_query_status = 1
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            with self.assertRaisesRegex(mutation.MutationError, "could not query installed app package"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual(self.gradle_calls, [])
        self.assertEqual(self.clear_calls, 0)
        for path, original in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), original)

    def test_uninstalled_package_is_clean_fresh_state_without_pm_clear(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation._reset_target_data(self.root, "fake-adb")
        self.assertEqual(self.package_queries, 1)
        self.assertEqual(self.clear_calls, 0)
        self.assertEqual(self.adb_calls[0][-3:], ["list", "packages", mutation.PACKAGE])

    def test_installed_package_clear_failure_blocks_phase(self):
        self.app_installed = True
        self.clear_status = 1
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            with self.assertRaisesRegex(mutation.MutationError, "could not reset app data"):
                mutation._reset_target_data(self.root, "fake-adb")
        self.assertEqual(self.package_queries, 1)
        self.assertEqual(self.clear_calls, 1)
        self.assertEqual(self.gradle_calls, [])


if __name__ == "__main__":
    unittest.main()
