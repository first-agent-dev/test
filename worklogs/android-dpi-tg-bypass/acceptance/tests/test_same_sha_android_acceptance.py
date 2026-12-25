"""Contract tests for the same-SHA full API 35 release prerequisite."""
from __future__ import annotations

from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

from verify_same_sha_android_acceptance import validate_android_acceptance_evidence  # noqa: E402

SOURCE_SHA = "0123456789abcdef0123456789abcdef01234567"
FULL_RUN = {
    "id": 901,
    "name": "Android CI",
    "path": ".github/workflows/android-ci.yml",
    "event": "workflow_dispatch",
    "head_sha": SOURCE_SHA,
    "status": "completed",
    "conclusion": "success",
    "run_attempt": 1,
    "created_at": "2026-12-17T12:00:00Z",
}
FULL_JOBS = [
    {"name": "JVM tests, lint, debug APK", "status": "completed", "conclusion": "success"},
    {"name": "API 35 emulator acceptance (manual)", "status": "completed", "conclusion": "success"},
]


class SameShaAndroidAcceptanceTest(unittest.TestCase):
    def test_accepts_same_sha_full_workflow_only_when_both_required_jobs_pass(self):
        run, errors = validate_android_acceptance_evidence(
            SOURCE_SHA,
            [FULL_RUN],
            {901: FULL_JOBS},
        )
        self.assertEqual(errors, [])
        self.assertEqual(run, FULL_RUN)

    def test_a_non_gating_diagnostic_success_is_not_full_android_acceptance(self):
        """A successful non-gating diagnostic run must never be mistaken for release
        acceptance evidence, whatever that diagnostic lane happens to be called."""
        diagnostic_run = {**FULL_RUN, "id": 902, "display_title": "focused diagnostic (non-gating)"}
        diagnostic_jobs = [
            {"name": "focused diagnostic (non-gating)", "status": "completed", "conclusion": "success"}
        ]

        run, errors = validate_android_acceptance_evidence(SOURCE_SHA, [diagnostic_run], {902: diagnostic_jobs})

        self.assertIsNone(run)
        self.assertTrue(any("required job" in error.lower() for error in errors), errors)
        self.assertTrue(any("JVM tests, lint, debug APK" in error for error in errors), errors)

    def test_matching_sha_without_api35_emulator_success_is_rejected(self):
        partial_jobs = [
            FULL_JOBS[0],
            {"name": "API 35 emulator acceptance (manual)", "status": "completed", "conclusion": "skipped"},
        ]

        run, errors = validate_android_acceptance_evidence(SOURCE_SHA, [FULL_RUN], {901: partial_jobs})

        self.assertIsNone(run)
        self.assertTrue(any("API 35 emulator acceptance (manual)" in error for error in errors), errors)

    def test_matching_sha_with_failed_jvm_job_is_rejected(self):
        failed_jobs = [
            {"name": "JVM tests, lint, debug APK", "status": "completed", "conclusion": "failure"},
            FULL_JOBS[1],
        ]

        run, errors = validate_android_acceptance_evidence(SOURCE_SHA, [FULL_RUN], {901: failed_jobs})

        self.assertIsNone(run)
        self.assertTrue(any("JVM tests, lint, debug APK" in error for error in errors), errors)

    def test_wrong_sha_and_push_or_pr_runs_are_not_eligible(self):
        wrong_sha_run = {**FULL_RUN, "id": 903, "head_sha": "f" * 40}
        push_run = {**FULL_RUN, "id": 904, "event": "push"}
        pull_request_run = {**FULL_RUN, "id": 905, "event": "pull_request"}
        jobs = {903: FULL_JOBS, 904: FULL_JOBS, 905: FULL_JOBS}

        run, errors = validate_android_acceptance_evidence(
            SOURCE_SHA,
            [wrong_sha_run, push_run, pull_request_run],
            jobs,
        )

        self.assertIsNone(run)
        self.assertTrue(any("No successful full API 35 workflow_dispatch run" in error for error in errors), errors)

    def test_successful_workflow_with_missing_required_job_is_rejected(self):
        incomplete = [FULL_JOBS[0]]

        run, errors = validate_android_acceptance_evidence(SOURCE_SHA, [FULL_RUN], {901: incomplete})

        self.assertIsNone(run)
        self.assertTrue(any("API 35 emulator acceptance (manual)" in error for error in errors), errors)

    def test_failed_or_in_progress_workflow_run_is_not_evidence(self):
        failed_run = {**FULL_RUN, "id": 906, "conclusion": "failure"}
        running_run = {**FULL_RUN, "id": 907, "status": "in_progress", "conclusion": None}

        run, errors = validate_android_acceptance_evidence(
            SOURCE_SHA,
            [failed_run, running_run],
            {906: FULL_JOBS, 907: FULL_JOBS},
        )

        self.assertIsNone(run)
        self.assertTrue(any("No successful full API 35 workflow_dispatch run" in error for error in errors), errors)

    def test_one_eligible_run_can_be_selected_from_mixed_history(self):
        diagnostic_run = {**FULL_RUN, "id": 908, "display_title": "focused diagnostic (non-gating)"}
        eligible = {**FULL_RUN, "id": 909, "run_attempt": 2}

        run, errors = validate_android_acceptance_evidence(
            SOURCE_SHA,
            [diagnostic_run, eligible],
            {908: [{"name": "focused diagnostic (non-gating)", "status": "completed", "conclusion": "success"}], 909: FULL_JOBS},
        )

        self.assertEqual(errors, [])
        self.assertEqual(run, eligible)

    def test_duplicate_required_job_names_are_ambiguous_and_rejected(self):
        duplicate_jobs = [*FULL_JOBS, {**FULL_JOBS[0]}]

        run, errors = validate_android_acceptance_evidence(SOURCE_SHA, [FULL_RUN], {901: duplicate_jobs})

        self.assertIsNone(run)
        self.assertTrue(any("exactly one" in error.lower() for error in errors), errors)


if __name__ == "__main__":
    unittest.main()
