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
            "full": {"gating": True, "description": "API 35 full Android acceptance", "selector_ids": ["A01", "A02"]},
            "focused-diagnostic": {
                "gating": False,
                "description": "focused diagnostic; not Android acceptance",
                "selector_ids": ["A02"],
            },
        },
    }


class AndroidTestManifestTest(unittest.TestCase):
    def test_repository_manifest_declares_exactly_the_gating_full_profile(self):
        """The repo carries one profile. A08/A15 used to be repeated in a separate
        diagnostic profile; they are pinned inside `full` here so retiring that profile
        can never silently drop them from acceptance."""
        manifest = load_manifest(MANIFEST_PATH)
        self.assertEqual(sorted(manifest.profiles), ["full"])
        full = profile_for(manifest, "full")

        # CT-I04-8.3 (CZ-09): A21 (TG restart smoke) joined the gating profile — 9 -> 10.
        self.assertEqual(len(full.selectors), 10)
        self.assertTrue(full.gating)
        self.assertEqual(len(manifest.selectors), 10)
        full_ids = {entry.selector_id for entry in full.selectors}
        self.assertTrue({"A08", "A15"}.issubset(full_ids),
                        "A08 and A15 stay in the gating full profile")
        self.assertEqual(
            {manifest.selectors[sid].selector for sid in ("A08", "A15")},
            {SELECTOR_TWO, "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats"},
        )
        self.assertEqual(
            manifest.selectors["A18"].test_ids,
            ("TEST-I02-2.1", "TEST-I06-2.1-A", "TEST-I07-2.5-A", "TEST-I07-3.4-A"),
        )

    def test_profile_summary_names_gating_and_non_gating_evidence_honestly(self):
        manifest = parse_manifest(minimal_manifest())
        self.assertIn("GATING", profile_summary(profile_for(manifest, "full")))
        diagnostic = profile_summary(profile_for(manifest, "focused-diagnostic"))
        self.assertIn("NON-GATING", diagnostic)
        self.assertIn("exactly 1 manifest selector", diagnostic)
        self.assertIn("not Android acceptance", diagnostic)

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
        """Generic mechanism: any profile other than `full` is non-gating and is drawn
        from the full profile. Exercised on the synthetic manifest, not on repo config,
        so a future diagnostic profile is covered without reviving repo legacy."""
        manifest = parse_manifest(minimal_manifest())
        diagnostic_names = [name for name in manifest.profiles if name != "full"]
        self.assertTrue(diagnostic_names, "the fixture must declare a diagnostic profile")
        for profile_name in diagnostic_names:
            with self.subTest(profile=profile_name):
                gating = minimal_manifest()
                gating["profiles"][profile_name]["gating"] = True
                with self.assertRaisesRegex(ValueError, f"{profile_name} must be non-gating"):
                    parse_manifest(gating)

        unknown = minimal_manifest()
        unknown["profiles"]["focused-diagnostic"]["selector_ids"] = ["A99"]
        with self.assertRaisesRegex(ValueError, "unknown selector ID"):
            parse_manifest(unknown)

        # A diagnostic profile therefore cannot reach outside the full inventory: an ID
        # that is not in the manifest is rejected as unknown, and `full` is required to
        # hold every manifest selector (asserted separately). The loader's subset check
        # is kept as defence in depth, and these two invariants are what make it hold.
        outside = minimal_manifest()
        outside["selectors"].append({
            "id": "A03",
            "selector": "dev.firstagent.androidbypass.acceptance.OutsideAcceptanceTest#outsideTheFullProfile",
            "test_ids": ["TEST-I02-9.9"],
        })
        with self.assertRaisesRegex(ValueError, "full profile must include every manifest selector"):
            parse_manifest(outside)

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
        with tempfile.TemporaryDirectory() as temporary:
            manifest_path = Path(temporary) / "manifest.json"
            manifest_path.write_text(json.dumps(minimal_manifest()), encoding="utf-8")
            env = os.environ.copy()
            env["ANDROID_ACCEPTANCE_MANIFEST"] = str(manifest_path)
            completed = subprocess.run(
                [sys.executable, str(SCRIPTS / "android_test_manifest.py"), "--profile", "focused-diagnostic", "--description"],
                cwd=ROOT,
                env=env,
                capture_output=True,
                text=True,
                check=False,
                timeout=10,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("NON-GATING", completed.stdout)
            self.assertIn("exactly 1 manifest selector(s)", completed.stdout)
            self.assertIn("not Android acceptance", completed.stdout)

            gating_flag = subprocess.run(
                [sys.executable, str(SCRIPTS / "android_test_manifest.py"), "--profile", "focused-diagnostic", "--gating"],
                cwd=ROOT, env=env, capture_output=True, text=True, check=False, timeout=10,
            )
            self.assertEqual(gating_flag.returncode, 0, gating_flag.stdout + gating_flag.stderr)
            self.assertEqual(gating_flag.stdout.strip(), "false")

            full_flag = subprocess.run(
                [sys.executable, str(SCRIPTS / "android_test_manifest.py"), "--profile", "full", "--gating"],
                cwd=ROOT, env=env, capture_output=True, text=True, check=False, timeout=10,
            )
            self.assertEqual(full_flag.stdout.strip(), "true")

    def test_manifest_document_has_no_implicit_extra_keys(self):
        raw = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
        malformed = copy.deepcopy(raw)
        malformed["unexpected"] = True
        with self.assertRaisesRegex(ValueError, "keys mismatch"):
            parse_manifest(malformed)


if __name__ == "__main__":
    unittest.main()
