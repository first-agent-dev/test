"""Adversarial host tests for the device evidence handshake and CI triage tooling.

Covers scripts/validate_device_evidence.py (schema v1 verdict contract),
scripts/await_device_evidence.sh and .github/scripts/run_acceptance.ps1
(protocol contract pins), and scripts/triage_ci_run.py (classification rules).
"""

from __future__ import annotations

import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / "scripts"
VALIDATOR = SCRIPTS / "validate_device_evidence.py"
TRIAGE = SCRIPTS / "triage_ci_run.py"
SIGNATURES = SCRIPTS / "triage_signatures.json"
AWAIT = SCRIPTS / "await_device_evidence.sh"
PRODUCER = ROOT / ".github" / "scripts" / "run_acceptance.ps1"

FULL_SHA = "a" * 40
OTHER_SHA = "b" * 40
RUN_ID = "device-20261219T220500Z"


def valid_doc(**overrides: Any) -> dict[str, Any]:
    doc: dict[str, Any] = {
        "schema": 1,
        "run_id": RUN_ID,
        "commit": FULL_SHA,
        "apk_sha256": "c" * 64,
        "device": {"model": "A063", "android": "15"},
        "mode": "instrumented",
        "started": "2026-12-19T22:05:00Z",
        "finished": "2026-12-19T22:20:00Z",
        "script_version": "run_acceptance.ps1/1",
        "forced": False,
        "items": [{"id": "DpiVpnAcceptanceTest#shadeNextCyclesPool",
                   "result": "PASS", "evidence": "ok"}],
        "overall": "PASS",
    }
    doc.update(overrides)
    return doc


def run_validator(doc: dict[str, Any], expect_sha: str = FULL_SHA,
                  run_id: str = RUN_ID) -> "subprocess.CompletedProcess[str]":
    with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False,
                                     encoding="utf-8") as handle:
        json.dump(doc, handle)
        path = handle.name
    return subprocess.run(
        [sys.executable, str(VALIDATOR), path,
         "--expect-sha", expect_sha, "--run-id", run_id],
        capture_output=True, text=True, check=False)


def run_triage(annotations_text: str,
               extra: list[str] | None = None) -> "subprocess.CompletedProcess[str]":
    with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False,
                                     encoding="utf-8") as handle:
        handle.write(annotations_text)
        path = handle.name
    args = [sys.executable, str(TRIAGE), "--annotations-file", path]
    if extra:
        args += extra
    return subprocess.run(args, capture_output=True, text=True, check=False)


class DeviceEvidenceValidatorTest(unittest.TestCase):
    def test_valid_pass_document_exits_zero(self) -> None:
        result = run_validator(valid_doc())
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("VERDICT: PASS", result.stdout)

    def test_valid_fail_document_exits_one(self) -> None:
        doc = valid_doc(
            items=[{"id": "x", "result": "FAIL", "evidence": "boom"}],
            overall="FAIL")
        result = run_validator(doc)
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("VERDICT: FAIL", result.stdout)

    def test_all_skip_document_is_inconclusive_exit_five(self) -> None:
        doc = valid_doc(
            items=[{"id": "x", "result": "SKIP", "evidence": "n/a"}],
            overall="INCONCLUSIVE")
        result = run_validator(doc)
        self.assertEqual(result.returncode, 5, result.stdout + result.stderr)

    def test_wrong_commit_is_stale_exit_two(self) -> None:
        result = run_validator(valid_doc(), expect_sha=OTHER_SHA)
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
        self.assertIn("VERDICT: STALE", result.stdout)

    def test_wrong_run_id_is_stale_exit_two(self) -> None:
        result = run_validator(valid_doc(), run_id="device-20260101T000000Z")
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)

    def test_overall_contradicting_items_is_schema_error_exit_four(self) -> None:
        doc = valid_doc(
            items=[{"id": "x", "result": "FAIL", "evidence": "boom"}],
            overall="PASS")
        result = run_validator(doc)
        self.assertEqual(result.returncode, 4, result.stdout + result.stderr)

    def test_missing_provenance_fields_are_schema_error(self) -> None:
        doc = valid_doc()
        del doc["apk_sha256"]
        result = run_validator(doc)
        self.assertEqual(result.returncode, 4, result.stdout + result.stderr)

    def test_short_commit_is_schema_error(self) -> None:
        result = run_validator(valid_doc(commit="abc123"))
        self.assertEqual(result.returncode, 4, result.stdout + result.stderr)


class TriageClassificationTest(unittest.TestCase):
    def test_strong_environment_signatures_win_over_assertions(self) -> None:
        corpus = ("AssertionError: engine-only shared notification\n"
                  "adb: device 'emulator-5554' not found\n"
                  "preflight fixture waitMs=15000 timed out\n")
        result = run_triage(corpus)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("VERDICT: ENV-DEGRADED", result.stdout)

    def test_clean_assertion_is_product_signal(self) -> None:
        result = run_triage(
            "FAIL dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#x\n"
            "java.lang.AssertionError: A second real Next action must reach sticky Busy feedback\n")
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("VERDICT: PRODUCT", result.stdout)

    def test_weak_hint_plus_assertion_is_inconclusive(self) -> None:
        result = run_triage(
            "java.lang.AssertionError: shade next stale notice missing\n"
            "GestureController: Gestures took longer than expected (68ms >> 16ms), device might be in a busy state.\n")
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
        self.assertIn("VERDICT: INCONCLUSIVE", result.stdout)

    def test_repeated_single_weak_hint_stays_inconclusive(self) -> None:
        # One distinct weak id (emulator-busy), even repeated, is not enough to
        # declare ENV-DEGRADED without an assertion-free or multi-id basis.
        result = run_triage(
            "Gestures took longer than expected, device might be in a busy state.\n"
            "device might be in a busy state\n"
            "some other line without signals\n")
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
        self.assertIn("VERDICT: INCONCLUSIVE", result.stdout)

    def test_no_signals_is_inconclusive(self) -> None:
        result = run_triage("everything green here\n")
        self.assertEqual(result.returncode, 2, result.stdout + result.stderr)

    def test_json_mode_emits_machine_output(self) -> None:
        result = run_triage("adb: device offline\n", extra=["--json"])
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        payload = json.loads(result.stdout)
        self.assertEqual(payload["kind"], "ENV-DEGRADED")
        self.assertIn("adb-transport", payload["matched_signatures"])

    def test_missing_annotations_file_is_tool_error(self) -> None:
        result = subprocess.run(
            [sys.executable, str(TRIAGE), "--annotations-file", "/nonexistent.txt"],
            capture_output=True, text=True, check=False)
        self.assertEqual(result.returncode, 3)


class SignatureRegistryTest(unittest.TestCase):
    def test_registry_schema_ids_and_patterns(self) -> None:
        doc = json.loads(SIGNATURES.read_text(encoding="utf-8"))
        self.assertEqual(doc["schema"], 1)
        ids = [entry["id"] for entry in doc["signatures"]]
        self.assertGreaterEqual(len(ids), 5)
        self.assertEqual(len(ids), len(set(ids)), "signature ids must be unique")
        for entry in doc["signatures"]:
            self.assertTrue(entry["note"].strip())
            re.compile(entry["pattern"])  # must compile

    def test_strong_ids_exist_in_registry(self) -> None:
        text = TRIAGE.read_text(encoding="utf-8")
        registry_ids = {
            entry["id"]
            for entry in json.loads(SIGNATURES.read_text(encoding="utf-8"))["signatures"]}
        for strong_id in ("preflight-timeout", "adb-transport", "setup-environment"):
            self.assertIn(strong_id, registry_ids)
            self.assertIn(strong_id, text)


class ProtocolContractPinTest(unittest.TestCase):
    """The handshake only works across agents if the scripts keep their contract."""

    def test_watcher_announces_evidence_and_maps_exit_codes(self) -> None:
        text = AWAIT.read_text(encoding="utf-8")
        self.assertIn("EVIDENCE READY", text)
        self.assertIn("--expect-sha", text)
        self.assertIn("run-logs/", text)  # log territory (realign-guard compatible)
        self.assertIn("validate_device_evidence.py", text)
        self.assertIn("exit 3", text)  # documented TIMEOUT code
        self.assertIn("set -euo pipefail", text)

    def test_producer_enforces_provenance_and_log_territory(self) -> None:
        text = PRODUCER.read_text(encoding="utf-8")
        self.assertIn("ExpectSha", text)
        self.assertIn("ANDROID_SERIAL", text)  # serial-pin convention
        self.assertIn("test logs: $RunId [skip ci]", text)  # realign-guard subject
        self.assertIn("acceptance/run-logs", text)  # log territory only
        self.assertIn("acceptance-result.json", text)
        self.assertNotIn("reset --hard", text)

    def test_producer_never_runs_without_user_execution_markers(self) -> None:
        # The producer is a user-run script: it must not self-elevate or
        # schedule background tasks on the user's machine.
        text = PRODUCER.read_text(encoding="utf-8").lower()
        self.assertNotIn("scheduledtask", text)
        self.assertNotIn("register-scheduled", text)


if __name__ == "__main__":
    unittest.main()
