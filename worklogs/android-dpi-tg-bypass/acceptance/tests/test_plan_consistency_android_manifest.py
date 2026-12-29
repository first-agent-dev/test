"""Cross-check the Android execution manifest against plan IDs and test sources."""
from __future__ import annotations

import json
from pathlib import Path
import sys
import unittest

ROOT = Path(__file__).resolve().parents[4]
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

from android_test_manifest import load_manifest  # noqa: E402


class AndroidManifestPlanConsistencyTest(unittest.TestCase):
    def test_full_manifest_matches_planned_i02_and_i06_slice_one_android_selectors(self):
        manifest = load_manifest(ROOT / ".github" / "android-acceptance-manifest.json")
        full = manifest.profiles["full"]
        full_by_id = {
            test_id: entry.selector
            for entry in full.selectors
            for test_id in entry.test_ids
        }

        plan_rows: dict[str, str] = {}
        i02 = (ROOT / "worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md").read_text(encoding="utf-8")
        for row in i02.splitlines():
            if not row.startswith("|"):
                continue
            cells = [cell.strip() for cell in row.strip("|").split("|")]
            if len(cells) < 4 or not cells[0].startswith("TEST-I02-"):
                continue
            test_id, command = cells[0], cells[2].strip("`")
            if ":app:connectedDebugAndroidTest" not in command:
                continue
            marker = "android.testInstrumentationRunnerArguments.class='"
            if marker in command:
                selector = command.split(marker, 1)[1].split("'", 1)[0]
                plan_rows[test_id] = selector

        # STEP-I06-5.3: TEST-I06-1.x-A Android twin rows retired; every CT-I06-1.x
        # clause is pinned by its JVM-primary row (TEST-I06-1.x, layer JVM TDD).

        expected_plan_scope = {key: value for key, value in plan_rows.items() if key in full_by_id}
        manifest_scope = {key: value for key, value in full_by_id.items() if key.startswith(("TEST-I02-", "TEST-I06-1."))}
        self.assertEqual(len(expected_plan_scope), 7, "the active I02 Android plan has 7 TEST-ID obligations after SLICE-I06-5.4")
        self.assertEqual(len(set(expected_plan_scope.values())), 7, "the plan obligations cover exactly 7 unique Android selectors")
        self.assertEqual(len(manifest_scope), 7)
        # STEP-I06-5.4: TEST-I02-CI.2/1.5 moved to their PresetStoreTest twin command.
        self.assertEqual(expected_plan_scope, manifest_scope)
        self.assertEqual(
            {selector for selector in plan_rows.values()},
            {selector for selector in manifest_scope.values()},
            "all planned I02 connected selectors and I06 Slice-1 Android selectors must be in full acceptance",
        )

    def test_all_manifest_selectors_exist_in_exact_android_test_source_method(self):
        manifest = load_manifest(ROOT / ".github" / "android-acceptance-manifest.json")
        android_test_root = ROOT / "app/src/androidTest/java/dev/firstagent/androidbypass/acceptance"
        for entry in manifest.selectors.values():
            class_name, method_name = entry.selector.rsplit("#", 1)
            source_path = android_test_root / f"{class_name.rsplit('.', 1)[1]}.kt"
            with self.subTest(selector=entry.selector):
                source = source_path.read_text(encoding="utf-8")
                self.assertRegex(source, rf"\bfun\s+{method_name}\s*\(")

    def test_i06_slice_two_next_boundary_reuses_the_existing_vpn_manifest_selector(self):
        plan_path = ROOT / "worklogs/android-dpi-tg-bypass/increments/increment-06-telemetry-lab-and-staged-apply.md"
        plan = plan_path.read_text(encoding="utf-8")
        row = next(
            line
            for line in plan.splitlines()
            if line.startswith("| CT-I06-2.1 |") and "TEST-I06-2.1-A" in line
        )
        cells = [cell.strip() for cell in row.strip("|").split("|")]
        selector_cell = cells[4]
        self.assertIn("`", selector_cell)
        planned_selector = "dev.firstagent.androidbypass.acceptance." + selector_cell.split("`", 2)[1]

        manifest = load_manifest(ROOT / ".github" / "android-acceptance-manifest.json")
        mapped = [entry for entry in manifest.selectors.values() if "TEST-I06-2.1-A" in entry.test_ids]
        self.assertEqual(len(mapped), 1, "TEST-I06-2.1-A must map to exactly one existing manifest entry")
        self.assertEqual(mapped[0].selector, planned_selector)
        self.assertIn(
            "TEST-I02-2.1",
            mapped[0].test_ids,
            "the shared VPN system-boundary selector stays one selector",
        )
        self.assertEqual(
            planned_selector,
            "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",
        )

    def test_full_profile_membership_is_exact_and_holds_the_former_diagnostic_pair(self):
        manifest = load_manifest(ROOT / ".github" / "android-acceptance-manifest.json")
        self.assertEqual(sorted(manifest.profiles), ["full"])
        full = {entry.selector for entry in manifest.profiles["full"].selectors}
        self.assertEqual(len(full), 14)
        self.assertIn(
            "dev.firstagent.androidbypass.acceptance.TgRelayServiceInstrumentationTest#stopImmediatelyAfterStartReleasesThePortAndSuppressesLateReady",
            full,
        )
        self.assertTrue(
            {
                "dev.firstagent.androidbypass.acceptance.TgCollisionRotationInstrumentationTest#badInitStormRotatesPortPersistsAndConnectActionOpensMainActivity",
                "dev.firstagent.androidbypass.acceptance.TgSessionHoldAcceptanceTest#heldSocketSurvivesUntilSchedulerClosesIt",
            }.issubset(full),
            "SLICE-I07-23 rotation and held-socket witnesses must stay in the gating profile",
        )
        # CT-I04-8.3 (CZ-09): the TG restart smoke (A21) is in the gating profile; before
        # SLICE-I04-8 it sat outside the manifest and never ran in acceptance.
        self.assertIn(
            "dev.firstagent.androidbypass.acceptance.TgRelayServiceInstrumentationTest#startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash",
            full,
        )
        # A08 and A15 were previously repeated as a separate diagnostic profile. They
        # are part of the gating full profile, so retiring that profile lost no coverage.
        self.assertTrue(
            {
                "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            }.issubset(full),
            "the former two-selector diagnostic pair must stay inside the full profile",
        )


if __name__ == "__main__":
    unittest.main()
