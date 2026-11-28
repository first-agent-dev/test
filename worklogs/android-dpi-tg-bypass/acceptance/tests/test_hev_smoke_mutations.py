"""Host-side tests for the executable Android HEV mutation gate."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "run_hev_smoke_mutations.py"
spec = importlib.util.spec_from_file_location("run_hev_smoke_mutations", SCRIPT)
assert spec and spec.loader
mutation = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = mutation
spec.loader.exec_module(mutation)


class HevSmokeMutationRunnerTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        (self.root / mutation.CMAKE_FILE).parent.mkdir(parents=True)
        (self.root / mutation.CMAKE_FILE).write_text(
            "project(test)\nadd_subdirectory(hev)\nadd_subdirectory(byedpi)\n",
            encoding="utf-8",
        )
        (self.root / mutation.JNI_FILE).parent.mkdir(parents=True, exist_ok=True)
        (self.root / mutation.JNI_FILE).write_text(
            "void stats(void) {\n    " + mutation.JNI_STATS_CALL + "\n}\n",
            encoding="utf-8",
        )
        self.originals = {
            path: (self.root / path).read_bytes()
            for path in (mutation.CMAKE_FILE, mutation.JNI_FILE)
        }
        self.connected_invocations = []

    def tearDown(self):
        self.temp.cleanup()

    def fake_gradle(self, command, cwd, stdout, **kwargs):
        command = list(command)
        self.assertEqual(Path(cwd), self.root)
        if ":app:clean" in command:
            return type("Completed", (), {"returncode": 0})()
        self.assertIn(":app:connectedDebugAndroidTest", command)
        self.assertIn(
            f"-Pandroid.testInstrumentationRunnerArguments.class={mutation.SELECTOR}",
            command,
        )
        self.connected_invocations.append(command)

        cmake = (self.root / mutation.CMAKE_FILE).read_text(encoding="utf-8")
        jni = (self.root / mutation.JNI_FILE).read_text(encoding="utf-8")
        if mutation.CMAKE_PRODUCER_LINE not in cmake:
            name, passed, message = "producer-removed", False, "java.lang.UnsatisfiedLinkError: hev library absent"
        elif mutation.JNI_STATS_CALL not in jni:
            name, passed, message = "jni-caller-edge-bypassed", False, "native output sentinels: [-1, -1, -1, -1]"
        else:
            number = len(self.connected_invocations)
            name = "baseline" if number == 1 else "restored"
            passed, message = True, ""

        results = self.root / mutation.RESULTS_DIR / "test-device" / "debug"
        results.mkdir(parents=True, exist_ok=True)
        marker = "" if passed else f'<failure message="{message}">{message}</failure>'
        xml = (
            '<?xml version="1.0" encoding="UTF-8"?>'
            '<testsuites tests="1" failures="0" errors="0" skipped="0">'
            f'<testsuite tests="1" failures="{0 if passed else 1}" errors="0" skipped="0">'
            f'<testcase classname="{mutation.SELECTOR_CLASS}" name="{mutation.SELECTOR_METHOD}">'
            f"{marker}</testcase></testsuite></testsuites>"
        )
        xml_name = f"TEST-{mutation.SELECTOR_CLASS}.xml"
        (results / xml_name).write_text(xml, encoding="utf-8")
        return type("Completed", (), {"returncode": 0 if passed else 1})()

    def test_both_runtime_mutations_are_killed_and_sources_restored(self):
        with patch.object(mutation.subprocess, "run", side_effect=self.fake_gradle):
            mutation.run_mutation_suite(self.root, ["fake-gradle"])

        self.assertEqual(len(self.connected_invocations), 4)
        for path, expected in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), expected)
        self.assertEqual(list((self.root / mutation.RESULTS_DIR).rglob("TEST-*.xml")), [])
        for phase in ("baseline", "producer-removed", "jni-caller-edge-bypassed", "restored"):
            artifacts = list((self.root / mutation.ARTIFACT_DIR / phase).glob("TEST-*.xml"))
            self.assertEqual(len(artifacts), 1, phase)

    def test_collected_test_is_required_for_a_mutation_kill(self):
        calls = 0

        def fail_before_xml(command, cwd, stdout, **kwargs):
            nonlocal calls
            if ":app:clean" in command:
                return type("Completed", (), {"returncode": 0})()
            calls += 1
            return type("Completed", (), {"returncode": 1})()

        with patch.object(mutation.subprocess, "run", side_effect=fail_before_xml):
            with self.assertRaisesRegex(mutation.MutationVerificationError, "expected exactly one JUnit XML"):
                mutation.run_mutation_suite(self.root, ["fake-gradle"])

        self.assertEqual(calls, 1)
        for path, expected in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), expected)

    def test_interruption_after_mutation_still_restores_sources(self):
        connected = 0

        def interrupt_during_producer(command, cwd, stdout, **kwargs):
            nonlocal connected
            if ":app:clean" in command:
                return type("Completed", (), {"returncode": 0})()
            connected += 1
            if connected == 1:
                return self.fake_gradle(command, cwd, stdout, **kwargs)
            raise KeyboardInterrupt("synthetic cancellation")

        with patch.object(mutation.subprocess, "run", side_effect=interrupt_during_producer):
            with self.assertRaisesRegex(KeyboardInterrupt, "synthetic cancellation"):
                mutation.run_mutation_suite(self.root, ["fake-gradle"])

        for path, expected in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), expected)
        self.assertEqual(list((self.root / mutation.RESULTS_DIR).rglob("TEST-*.xml")), [])

    def test_wrong_failure_reason_is_not_accepted_as_edge_kill(self):
        calls = 0

        def wrong_failure(command, cwd, stdout, **kwargs):
            nonlocal calls
            if ":app:clean" in command:
                return type("Completed", (), {"returncode": 0})()
            calls += 1
            cmake = (self.root / mutation.CMAKE_FILE).read_text(encoding="utf-8")
            passed = mutation.CMAKE_PRODUCER_LINE in cmake
            results = self.root / mutation.RESULTS_DIR / "test" / "debug"
            results.mkdir(parents=True, exist_ok=True)
            marker = "" if passed else '<failure message="different assertion">unrelated failure</failure>'
            xml = (
                f'<testsuites><testsuite><testcase classname="{mutation.SELECTOR_CLASS}" '
                f'name="{mutation.SELECTOR_METHOD}">{marker}</testcase></testsuite></testsuites>'
            )
            (results / f"TEST-{mutation.SELECTOR_CLASS}.xml").write_text(xml, encoding="utf-8")
            return type("Completed", (), {"returncode": 0 if passed else 1})()

        with patch.object(mutation.subprocess, "run", side_effect=wrong_failure):
            with self.assertRaisesRegex(mutation.MutationVerificationError, "expected marker"):
                mutation.run_mutation_suite(self.root, ["fake-gradle"])

        for path, expected in self.originals.items():
            self.assertEqual((self.root / path).read_bytes(), expected)


if __name__ == "__main__":
    unittest.main()
