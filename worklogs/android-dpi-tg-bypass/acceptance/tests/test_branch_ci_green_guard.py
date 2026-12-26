"""Distribution must consume the compile gate that already exists, not rediscover it.

Batch 1 introduced a third subtype in the sealed `TgConfigValidation` and left
`MainActivity.saveTgSettings()` with a two-branch `when`. Kotlin 2.x reports that as a compile
error. The local JVM gate cannot see it - `MainActivity` uses Android APIs and is in no gate test
closure - but `android-ci.yml` does compile the app on every push to a work branch, and it failed
on six consecutive commits. Nobody read the verdict; the release tag was the first reader, and
there the failure stops distribution (CI run 51977893822).

So the mechanism that was missing is not a compile gate. It is a *consumer*: a release must fail
closed unless the check named "JVM tests, lint, debug APK" concluded success for exactly the commit
being tagged. These tests drive `assert_branch_ci_green.sh` against fake check-run payloads (no
token, no network) and pin the workflow's use of it.
"""
from __future__ import annotations

import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[4]
SCRIPT = ROOT / ".github" / "scripts" / "assert_branch_ci_green.sh"
RELEASE = ROOT / ".github" / "workflows" / "android-release.yml"

INVOCATION = "bash .github/scripts/assert_branch_ci_green.sh"
CI_CHECK_NAME = "JVM tests, lint, debug APK"


def check_runs(*conclusions: str) -> dict:
    """Build a check-runs payload; the pseudo-conclusion "pending" becomes an in-flight run."""
    return {
        "total_count": len(conclusions),
        "check_runs": [
            {
                "name": CI_CHECK_NAME,
                "status": "in_progress" if conclusion == "pending" else "completed",
                "conclusion": None if conclusion == "pending" else conclusion,
            }
            for conclusion in conclusions
        ],
    }


class BranchCiGreenGuardTest(unittest.TestCase):
    def run_guard(
        self,
        payload: object,
        *,
        allow_red_ci: str = "",
        check_name: str = "",
        source_sha: str = "f50db22ada929bc9700719bbb42adcf81b8cbc42",
    ) -> tuple[subprocess.CompletedProcess[str], str]:
        with tempfile.TemporaryDirectory() as temporary:
            payload_file = Path(temporary) / "check-runs.json"
            if isinstance(payload, str):
                payload_file.write_text(payload, encoding="utf-8")
            else:
                payload_file.write_text(json.dumps(payload), encoding="utf-8")
            env = {
                "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
                "CHECKS_JSON": str(payload_file),
                "SOURCE_SHA": source_sha,
                "ALLOW_RED_CI": allow_red_ci,
            }
            if check_name:
                env["CI_CHECK_NAME"] = check_name
            result = subprocess.run(
                ["bash", str(SCRIPT)],
                cwd=str(ROOT),
                env=env,
                capture_output=True,
                text=True,
                timeout=60,
            )
            return result, result.stdout + result.stderr

    def test_a_successful_check_lets_the_release_proceed(self) -> None:
        result, output = self.run_guard(check_runs("success"))
        self.assertEqual(result.returncode, 0, output)
        self.assertIn("succeeded", output)

    def test_the_compile_failure_that_shipped_six_commits_stops_the_release(self) -> None:
        result, output = self.run_guard(check_runs("failure"))
        self.assertEqual(result.returncode, 1, output)
        self.assertIn("::error::", output)
        self.assertIn("did not succeed", output)
        # The message must be actionable: re-running the CI job is the remedy, silence is not.
        self.assertIn("re-run", output)

    def test_a_still_running_run_blocks_with_the_wait_instruction(self) -> None:
        result, output = self.run_guard(check_runs("pending"))
        self.assertEqual(result.returncode, 1, output)
        self.assertIn("still running", output)
        self.assertIn("nothing has been published", output)

    def test_no_run_at_all_is_a_refusal_not_a_pass(self) -> None:
        result, output = self.run_guard({"total_count": 0, "check_runs": []})
        self.assertEqual(result.returncode, 1, output)
        self.assertIn("No Android CI run", output)

    def test_a_malformed_payload_is_a_refusal(self) -> None:
        result, output = self.run_guard("{not json")
        self.assertEqual(result.returncode, 1, output)
        self.assertIn("not the expected object", output)

    def test_an_unreadable_payload_is_a_refusal(self) -> None:
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
            "CHECKS_JSON": "/nonexistent/check-runs.json",
            "SOURCE_SHA": "f50db22ada929bc9700719bbb42adcf81b8cbc42",
        }
        result = subprocess.run(
            ["bash", str(SCRIPT)], cwd=str(ROOT), env=env, capture_output=True, text=True, timeout=60
        )
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn("not readable", result.stdout + result.stderr)

    def test_another_checks_verdict_never_satisfies_this_guard(self) -> None:
        payload = {
            "total_count": 1,
            "check_runs": [{"name": "Android lint", "status": "completed", "conclusion": "failure"}],
        }
        result, output = self.run_guard(payload)
        self.assertEqual(result.returncode, 1, output)
        self.assertIn("No Android CI run", output)

    def test_the_explicit_override_is_loud(self) -> None:
        result, output = self.run_guard(check_runs("failure"), allow_red_ci="1")
        self.assertEqual(result.returncode, 0, output)
        self.assertIn("::warning::", output)
        self.assertIn("own the consequence", output)

    def test_the_release_workflow_consults_the_guard_before_packaging(self) -> None:
        workflow = RELEASE.read_text(encoding="utf-8")
        self.assertIn(INVOCATION, workflow)
        guard_step = workflow.index(INVOCATION)
        for later in (
            "Create draft release and upload APK/checksum",
            "Verify staged assets, publish release, and check downloaded checksum",
        ):
            self.assertLess(guard_step, workflow.index(later), f"{later} must come after the CI guard")
        self.assertIn("checks: read", workflow, "the guard needs permission to read check-runs")
        self.assertIn("allow_red_ci", workflow, "the override must be an explicit dispatch input")
        self.assertNotIn("always()", workflow)
        self.assertNotIn("continue-on-error:", workflow)

    def test_the_guarded_check_name_matches_the_workflow_job_that_compiles(self) -> None:
        ci = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        self.assertIn(f"name: {CI_CHECK_NAME}", ci)
        script = SCRIPT.read_text(encoding="utf-8")
        self.assertIn(f'CI_CHECK_NAME="${{CI_CHECK_NAME:-{CI_CHECK_NAME}}}"', script)


if __name__ == "__main__":
    unittest.main()
