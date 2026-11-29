"""Host harness tests for the Android candidate-recovery sensitivity runner."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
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
        )
        self.original = source.read_bytes()
        self.gradle_calls: list[list[str]] = []
        self.adb_calls: list[list[str]] = []

    def tearDown(self):
        self.temp.cleanup()

    def fake_run(self, command, cwd, **kwargs):
        command = list(command)
        self.assertEqual(Path(cwd), self.root)
        if command[0] == "fake-adb":
            self.adb_calls.append(command)
            return type("Completed", (), {"returncode": 0, "stdout": "Success"})()

        self.gradle_calls.append(command)
        self.assertIn(":app:connectedDebugAndroidTest", command)
        self.assertIn(
            f"-Pandroid.testInstrumentationRunnerArguments.class={mutation.SELECTOR}",
            command,
        )
        source = (self.root / mutation.ACTIVITY).read_bytes()
        if mutation.JOURNAL_BYPASS in source:
            passed, message = False, "The durable recovery journal must be committed before host-side process interruption"
        elif mutation.UI_BYPASS in source:
            passed, message = False, "Process-death preparation must reach a running candidate"
        else:
            passed, message = True, ""

        result_dir = self.root / mutation.RESULTS / "test-device" / "debug"
        result_dir.mkdir(parents=True, exist_ok=True)
        failure = "" if passed else f'<failure message="{message}">{message}</failure>'
        (result_dir / "TEST-exact.xml").write_text(
            "<testsuites><testsuite tests=\"1\" failures=\"{}\" errors=\"0\" skipped=\"0\">"
            "<testcase classname=\"{}\" name=\"{}\">{}</testcase>"
            "</testsuite></testsuites>".format(
                0 if passed else 1,
                mutation.SELECTOR_CLASS,
                mutation.SELECTOR_METHOD,
                failure,
            ),
            encoding="utf-8",
        )
        return type("Completed", (), {"returncode": 0 if passed else 1, "stdout": "synthetic Gradle output"})()

    def test_baseline_targeted_mutations_and_restoration_are_fail_closed(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_run):
            mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")

        self.assertEqual(len(self.gradle_calls), 4)
        self.assertEqual(len(self.adb_calls), 5)
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)
        for phase in (
            "baseline",
            "candidate-journal-producer-removed",
            "candidate-ui-caller-bypassed",
            "restored",
        ):
            artifacts = list((self.root / mutation.ARTIFACTS / phase).glob("junit-*.xml"))
            self.assertEqual(len(artifacts), 1, phase)
            self.assertTrue((self.root / mutation.ARTIFACTS / phase / "gradle.log").is_file())
        self.assertEqual(list((self.root / mutation.RESULTS).rglob("TEST-*.xml")), [])

    def test_wrong_assertion_reason_does_not_count_as_a_mutation_kill(self):
        def wrong_reason(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                return type("Completed", (), {"returncode": 0, "stdout": "Success"})()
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
            with self.assertRaisesRegex(mutation.MutationError, "expected collected assertion failure"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)

    def test_missing_exact_selector_is_not_accepted_and_restores_source(self):
        def no_xml(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                return type("Completed", (), {"returncode": 0, "stdout": "Success"})()
            self.gradle_calls.append(command)
            return type("Completed", (), {"returncode": 1, "stdout": "instrumentation did not collect"})()

        with patch.object(mutation.subprocess, "run", side_effect=no_xml):
            with self.assertRaisesRegex(mutation.MutationError, "expected exactly"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)

    def test_adb_data_reset_failure_blocks_android_mutations(self):
        def adb_failure(command, cwd, **kwargs):
            command = list(command)
            if command[0] == "fake-adb":
                return type("Completed", (), {"returncode": 1, "stdout": "device offline"})()
            self.fail("Gradle must not run when package-data reset fails")

        with patch.object(mutation.subprocess, "run", side_effect=adb_failure):
            with self.assertRaisesRegex(mutation.MutationError, "could not reset target app data"):
                mutation.run_mutations(self.root, ["fake-gradle"], "fake-adb")
        self.assertEqual((self.root / mutation.ACTIVITY).read_bytes(), self.original)
        self.assertEqual(self.gradle_calls, [])


if __name__ == "__main__":
    unittest.main()
