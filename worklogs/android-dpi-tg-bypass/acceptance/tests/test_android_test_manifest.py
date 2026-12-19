"""Contract tests for the single-source Android acceptance selector manifest."""
from __future__ import annotations

import copy
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / ".github" / "scripts"
MANIFEST_PATH = ROOT / ".github" / "android-acceptance-manifest.json"
sys.path.insert(0, str(SCRIPTS))

from android_test_manifest import load_manifest, parse_manifest, profile_for, profile_summary  # noqa: E402


SELECTOR_ONE = "dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest"
SELECTOR_TWO = "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort"


def minimal_manifest() -> dict[str, object]:
    return {
        "schema_version": 1,
        "selectors": [
            {
                "id": "A01",
                "selector": SELECTOR_ONE,
                "test_ids": ["TEST-I02-CI.2", "TEST-I02-1.5"],
            },
            {
                "id": "A02",
                "selector": SELECTOR_TWO,
                "test_ids": ["TEST-I02-1.15"],
            },
        ],
        "profiles": {
            "a24-diagnostic": {
                "gating": False,
                "description": "A24 retained-notification vote diagnostic; not Android acceptance",
                "selector_ids": ["A01"],
            },
            "full": {"gating": True, "description": "API 35 full Android acceptance", "selector_ids": ["A01", "A02"]},
            "q29-diagnostic": {
                "gating": False,
                "description": "Q29 focused diagnostic; not Android acceptance",
                "selector_ids": ["A02"],
            },
        },
    }


class AndroidTestManifestTest(unittest.TestCase):
    def test_repository_manifest_contains_full_q29_and_a24_profiles(self):
        manifest = load_manifest(MANIFEST_PATH)
        full = profile_for(manifest, "full")
        q29 = profile_for(manifest, "q29-diagnostic")
        a24 = profile_for(manifest, "a24-diagnostic")

        self.assertEqual(len(full.selectors), 27)
        self.assertTrue(full.gating)
        self.assertEqual(len(q29.selectors), 2)
        self.assertFalse(q29.gating)
        self.assertEqual(len(a24.selectors), 1)
        self.assertFalse(a24.gating)
        self.assertTrue({entry.selector_id for entry in q29.selectors}.issubset(
            {entry.selector_id for entry in full.selectors}
        ))
        self.assertTrue({entry.selector_id for entry in a24.selectors}.issubset(
            {entry.selector_id for entry in full.selectors}
        ))
        self.assertEqual(len(manifest.selectors), 27)
        self.assertEqual(
            {entry.selector for entry in q29.selectors},
            {SELECTOR_TWO, "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats"},
        )
        self.assertEqual(
            a24.selectors[0].selector,
            "dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes",
        )
        self.assertEqual(
            manifest.selectors["A02"].test_ids,
            ("TEST-I02-CI.2", "TEST-I02-1.5"),
        )

    def test_profile_summary_names_gating_and_non_gating_evidence_honestly(self):
        manifest = parse_manifest(minimal_manifest())
        self.assertIn("GATING", profile_summary(profile_for(manifest, "full")))
        diagnostic = profile_summary(profile_for(manifest, "q29-diagnostic"))
        self.assertIn("NON-GATING", diagnostic)
        self.assertIn("exactly 1 manifest selector", diagnostic)
        self.assertIn("not Android acceptance", diagnostic)
        a24 = profile_summary(profile_for(manifest, "a24-diagnostic"))
        self.assertIn("NON-GATING A24 retained-notification vote diagnostic", a24)
        self.assertIn("exactly 1 manifest selector", a24)
        self.assertIn("not Android acceptance", a24)

    def test_profile_uses_selector_id_and_allows_multiple_plan_ids_for_one_selector(self):
        manifest = parse_manifest(minimal_manifest())
        selector = manifest.selectors["A01"]
        self.assertEqual(selector.selector, SELECTOR_ONE)
        self.assertEqual(selector.test_ids, ("TEST-I02-CI.2", "TEST-I02-1.5"))
        self.assertEqual(profile_for(manifest, "full").selectors[0], selector)

    def test_duplicate_selector_ids_selectors_and_test_ids_are_rejected(self):
        cases = []
        duplicate_id = minimal_manifest()
        duplicate_id["selectors"][1]["id"] = "A01"
        cases.append(duplicate_id)
        duplicate_selector = minimal_manifest()
        duplicate_selector["selectors"][1]["selector"] = SELECTOR_ONE
        cases.append(duplicate_selector)
        duplicate_test_id = minimal_manifest()
        duplicate_test_id["selectors"][1]["test_ids"] = ["TEST-I02-CI.2"]
        cases.append(duplicate_test_id)
        for candidate in cases:
            with self.subTest(candidate=candidate):
                with self.assertRaisesRegex(ValueError, "duplicate"):
                    parse_manifest(candidate)

    def test_unknown_ids_and_profiles_that_omit_full_inventory_are_rejected(self):
        unknown_id = minimal_manifest()
        unknown_id["profiles"]["full"]["selector_ids"].append("A99")
        with self.assertRaisesRegex(ValueError, "unknown selector ID"):
            parse_manifest(unknown_id)

        omitted_from_full = minimal_manifest()
        omitted_from_full["profiles"]["full"]["selector_ids"].remove("A02")
        with self.assertRaisesRegex(ValueError, "full profile must include every manifest selector"):
            parse_manifest(omitted_from_full)

    def test_diagnostic_profiles_must_be_non_gating_and_reference_known_selectors(self):
        for profile_name in ("q29-diagnostic", "a24-diagnostic"):
            with self.subTest(profile=profile_name):
                gating = minimal_manifest()
                gating["profiles"][profile_name]["gating"] = True
                with self.assertRaisesRegex(ValueError, f"{profile_name} must be non-gating"):
                    parse_manifest(gating)

        non_subset = minimal_manifest()
        non_subset["profiles"]["q29-diagnostic"]["selector_ids"] = ["A99"]
        with self.assertRaisesRegex(ValueError, "unknown selector ID"):
            parse_manifest(non_subset)

    def test_malformed_test_id_or_selector_fails_closed(self):
        invalid_test_id = minimal_manifest()
        invalid_test_id["selectors"][0]["test_ids"] = ["not-a-test-id"]
        with self.assertRaisesRegex(ValueError, "malformed TEST-ID"):
            parse_manifest(invalid_test_id)

        invalid_selector = minimal_manifest()
        invalid_selector["selectors"][0]["selector"] = "dev.example.Other#test"
        with self.assertRaisesRegex(ValueError, "malformed acceptance selector"):
            parse_manifest(invalid_selector)

    def test_cli_diagnostic_label_is_non_gating_and_explicit(self):
        completed = subprocess.run(
            [sys.executable, str(SCRIPTS / "android_test_manifest.py"), "--profile", "q29-diagnostic", "--description"],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
            timeout=10,
        )
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("NON-GATING", completed.stdout)
        self.assertIn("exactly 2 manifest selector(s)", completed.stdout)
        self.assertIn("not Android acceptance", completed.stdout)

    def test_manifest_document_has_no_implicit_extra_keys(self):
        raw = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        malformed = copy.deepcopy(raw)
        malformed["unexpected"] = True
        with self.assertRaisesRegex(ValueError, "keys mismatch"):
            parse_manifest(malformed)


if __name__ == "__main__":
    unittest.main()
