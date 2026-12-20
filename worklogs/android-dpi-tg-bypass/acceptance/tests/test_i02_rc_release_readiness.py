from __future__ import annotations

import json
from pathlib import Path
import unittest

from verify_i02_rc_release_readiness import release_readiness_errors

ROOT = Path(__file__).resolve().parents[4]
PLAN_PATH = ROOT / "worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md"
RUNNER_PATH = ROOT / ".github/scripts/run_android_acceptance.sh"
SUMMARIZER_PATH = ROOT / ".github/scripts/summarize_android_test_results.py"
MANIFEST_PATH = ROOT / ".github/android-acceptance-manifest.json"


class I02RcReleaseReadinessTest(unittest.TestCase):
    def setUp(self) -> None:
        self.plan = PLAN_PATH.read_text(encoding="utf-8")
        self.runner = RUNNER_PATH.read_text(encoding="utf-8")
        self.summarizer = SUMMARIZER_PATH.read_text(encoding="utf-8")
        self.manifest = MANIFEST_PATH.read_text(encoding="utf-8")

    def test_current_i02_plan_fails_closed_while_implementation_step_is_open(self) -> None:
        errors = release_readiness_errors(self.plan, self.runner, self.summarizer, self.manifest)
        self.assertTrue(errors)
        self.assertTrue(any("STEP-I02-3.1 is not marked complete" in error for error in errors))
        self.assertFalse(any("selector is absent" in error or "selector differs" in error for error in errors))

    def test_complete_plan_passes_when_runner_and_summarizer_share_manifest(self) -> None:
        ready_plan = self.plan
        for step_id in ("STEP-I02-1.1", "STEP-I02-2.0", "STEP-I02-2.1", "STEP-I02-3.1"):
            ready_plan = ready_plan.replace(f"- [ ] {step_id}:", f"- [x] {step_id}:")
        self.assertEqual(
            release_readiness_errors(ready_plan, self.runner, self.summarizer, self.manifest),
            [],
        )

    def test_unparseable_connected_selector_is_rejected(self) -> None:
        broken_plan = self.plan.replace(
            "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
            "not-an-exact-selector",
        )
        errors = release_readiness_errors(broken_plan, self.runner, self.summarizer, self.manifest)
        self.assertTrue(any("TEST-I02-CI.6 does not declare a parseable exact" in error for error in errors))

    def test_test_id_missing_from_manifest_is_rejected(self) -> None:
        manifest = json.loads(self.manifest)
        imported_proxy = next(
            entry
            for entry in manifest["selectors"]
            if entry["id"] == "A18"
        )
        imported_proxy["test_ids"].remove("TEST-I02-2.1")
        errors = release_readiness_errors(
            self.plan,
            self.runner,
            self.summarizer,
            json.dumps(manifest),
        )
        self.assertTrue(
            any("TEST-I02-2.1 is absent from the full Android acceptance manifest" in error for error in errors)
        )

    def test_manifest_test_id_must_map_to_the_plan_selector(self) -> None:
        manifest = json.loads(self.manifest)
        selector_by_id = {entry["id"]: entry for entry in manifest["selectors"]}
        selector_by_id["A07"]["selector"], selector_by_id["A08"]["selector"] = (
            selector_by_id["A08"]["selector"],
            selector_by_id["A07"]["selector"],
        )
        errors = release_readiness_errors(
            self.plan,
            self.runner,
            self.summarizer,
            json.dumps(manifest),
        )
        self.assertTrue(
            any("TEST-I02-1.14 selector differs from the full Android acceptance manifest" in error for error in errors)
        )

    def test_runner_and_summarizer_must_consume_manifest_profiles(self) -> None:
        runner_without_manifest = self.runner.replace("--format selectors", "--format tsv")
        errors = release_readiness_errors(
            self.plan,
            runner_without_manifest,
            self.summarizer,
            self.manifest,
        )
        self.assertTrue(any("runner does not load exact selectors" in error for error in errors))

        summarizer_without_profile = self.summarizer.replace(
            "profile_for(load_manifest(), profile)",
            'profile_for(load_manifest(), "full")',
        )
        errors = release_readiness_errors(
            self.plan,
            self.runner,
            summarizer_without_profile,
            self.manifest,
        )
        self.assertTrue(any("summarizer does not resolve its strict result set" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
