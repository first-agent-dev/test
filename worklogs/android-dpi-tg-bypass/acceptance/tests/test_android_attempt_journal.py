"""Attempt journal contract: attempted work and collected reports stay distinct."""
from __future__ import annotations

from pathlib import Path
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))
import android_attempt_journal as journal  # noqa: E402


class AndroidAttemptJournalTest(unittest.TestCase):
    def test_write_ahead_start_survives_without_finish_as_incomplete_not_not_launched(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "attempts.jsonl"
            journal.append_event(
                path,
                "run_started",
                profile="full",
                phase="full",
                expected_selectors=["pkg.Test#first"],
            )
            journal.append_event(
                path,
                "selector_started",
                profile="full",
                phase="full",
                selector="pkg.Test#first",
                selector_index=1,
            )

            events = journal.load_events(path)
            statuses = journal.classify_selectors({"pkg.Test#first"}, set(), events)

            self.assertEqual(statuses["pkg.Test#first"], "ATTEMPT_INCOMPLETE")
            self.assertEqual([event["event"] for event in events], ["run_started", "selector_started"])

    def test_completed_run_marks_skipped_launch_as_harness_incomplete(self):
        events = [
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_started",
                "profile": "full",
                "phase": "full",
                "expected_selectors": ["pkg.Test#first", "pkg.Test#second"],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_finished",
                "profile": "full",
                "phase": "full",
                "exit_code": 1,
            },
        ]

        statuses = journal.classify_selectors(
            {"pkg.Test#first", "pkg.Test#second"}, set(), events
        )

        self.assertEqual(set(statuses.values()), {"NOT_LAUNCHED"})

    def test_setup_failure_is_not_misreported_as_gradle_attempt(self):
        events = [
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_started",
                "profile": "full",
                "phase": "full",
                "expected_selectors": ["pkg.Test#first"],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "selector_setup_failed",
                "profile": "full",
                "phase": "full",
                "selector": "pkg.Test#first",
                "selector_index": 1,
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_finished",
                "profile": "full",
                "phase": "full",
                "exit_code": 1,
            },
        ]

        statuses = journal.classify_selectors({"pkg.Test#first"}, set(), events)

        self.assertEqual(statuses["pkg.Test#first"], "NOT_LAUNCHED_SETUP_FAILED")

    def test_finished_attempt_without_xml_is_incomplete_even_when_gradle_failed(self):
        events = [
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_started",
                "profile": "full",
                "phase": "full",
                "expected_selectors": ["pkg.Test#first"],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "selector_started",
                "profile": "full",
                "phase": "full",
                "selector": "pkg.Test#first",
                "selector_index": 1,
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "selector_finished",
                "profile": "full",
                "phase": "full",
                "selector": "pkg.Test#first",
                "selector_index": 1,
                "exit_code": 23,
                "xml_files": [],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_finished",
                "profile": "full",
                "phase": "full",
                "exit_code": 23,
            },
        ]

        statuses = journal.classify_selectors({"pkg.Test#first"}, set(), events)

        self.assertEqual(statuses["pkg.Test#first"], "ATTEMPTED_NO_REPORT")

    def test_valid_report_and_journal_inventory_mismatch_are_explicit(self):
        events = [
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_started",
                "profile": "full",
                "phase": "full",
                "expected_selectors": ["pkg.Test#first"],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "selector_started",
                "profile": "full",
                "phase": "full",
                "selector": "pkg.Test#first",
                "selector_index": 1,
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "selector_finished",
                "profile": "full",
                "phase": "full",
                "selector": "pkg.Test#first",
                "selector_index": 1,
                "exit_code": 0,
                "xml_files": ["TEST-sel1.xml"],
            },
            {
                "schema_version": journal.SCHEMA_VERSION,
                "event": "run_finished",
                "profile": "full",
                "phase": "full",
                "exit_code": 0,
            },
        ]

        statuses = journal.classify_selectors(
            {"pkg.Test#first"}, {"pkg.Test#first"}, events
        )

        self.assertEqual(statuses["pkg.Test#first"], "REPORTED")
        with self.assertRaisesRegex(journal.AttemptJournalError, "inventory does not match"):
            journal.classify_selectors({"pkg.Test#other"}, set(), events)

    def test_malformed_partial_line_is_not_silently_treated_as_no_attempt(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "attempts.jsonl"
            path.write_text(
                '{"schema_version":1,"event":"run_started","profile":"full",'
                '"phase":"full","expected_selectors":[]}\n{partial',
                encoding="utf-8",
            )
            with self.assertRaisesRegex(journal.AttemptJournalError, "invalid JSON"):
                journal.load_events(path)


if __name__ == "__main__":
    unittest.main()
