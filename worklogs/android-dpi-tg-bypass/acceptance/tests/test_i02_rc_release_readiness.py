import unittest
from pathlib import Path

from verify_i02_rc_release_readiness import release_readiness_errors

ROOT = Path(__file__).resolve().parents[4]
PLAN_PATH = ROOT / "worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md"
RUNNER_PATH = ROOT / ".github/scripts/run_android_acceptance.sh"
SUMMARIZER_PATH = ROOT / ".github/scripts/summarize_android_test_results.py"


class I02RcReleaseReadinessTest(unittest.TestCase):
    def setUp(self):
        self.plan = PLAN_PATH.read_text(encoding="utf-8")
        self.runner = RUNNER_PATH.read_text(encoding="utf-8")
        self.summarizer = SUMMARIZER_PATH.read_text(encoding="utf-8")

    def test_current_i02_plan_fails_closed_while_implementation_step_is_open(self):
        errors = release_readiness_errors(self.plan, self.runner, self.summarizer)
        self.assertTrue(errors)
        self.assertTrue(any("STEP-I02-3.1 is not marked complete" in error for error in errors))
        self.assertFalse(any("selector is absent" in error for error in errors))

    def test_complete_plan_and_runner_pass(self):
        ready_plan = self.plan
        for step_id in ("STEP-I02-1.1", "STEP-I02-2.0", "STEP-I02-2.1", "STEP-I02-3.1"):
            ready_plan = ready_plan.replace(f"- [ ] {step_id}:", f"- [x] {step_id}:")
        selectors = [
            "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries",
            "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback",
            "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath",
            "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath",
            "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath",
            "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#blockNextCandidateUntilRecoveryCompletes",
        ]
        ready_runner = self.runner.replace(
            "\n)\nreadonly Q29_DIAGNOSTIC_SELECTORS",
            "\n" + "\n".join(f"  '{selector}'" for selector in selectors) + "\n)\nreadonly Q29_DIAGNOSTIC_SELECTORS",
            1,
        )
        ready_summarizer = self.summarizer.replace(
            "}\nDIAGNOSTIC_EXPECTED",
            "\n" + "\n".join(
                f'    ("{selector.split("#")[0]}", "{selector.split("#")[1]}"),' for selector in selectors
            ) + "\n}\nDIAGNOSTIC_EXPECTED",
            1,
        )
        self.assertEqual(release_readiness_errors(ready_plan, ready_runner, ready_summarizer), [])

    def test_unparseable_connected_selector_is_rejected(self):
        broken_plan = self.plan.replace(
            "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries",
            "not-an-exact-selector",
        )
        errors = release_readiness_errors(broken_plan, self.runner, self.summarizer)
        self.assertTrue(any("TEST-I02-3.1 does not declare a parseable exact" in error for error in errors))

    def test_selector_missing_from_strict_summary_is_rejected(self):
        blocked = self.summarizer.replace(
            '    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke"),\n',
            "",
        )
        errors = release_readiness_errors(self.plan, self.runner, blocked)
        self.assertTrue(any("strict FULL_EXPECTED results gate" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
