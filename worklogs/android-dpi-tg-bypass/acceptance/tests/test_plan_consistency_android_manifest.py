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

        i06_path = ROOT / "worklogs/android-dpi-tg-bypass/increments/increment-06-telemetry-lab-and-staged-apply.md"
        i06 = i06_path.read_text(encoding="utf-8")
        for row in i06.splitlines():
            if not row.startswith("|"):
                continue
            cells = [cell.strip() for cell in row.strip("|").split("|")]
            if len(cells) < 5 or not cells[2].startswith("TEST-I06-1.") or not cells[2].endswith("-A"):
                continue
            selector = cells[4].strip("`")
            test_id = cells[2]
            plan_rows[test_id] = "dev.firstagent.androidbypass.acceptance." + selector

        expected_plan_scope = {key: value for key, value in plan_rows.items() if key in full_by_id}
        manifest_scope = {key: value for key, value in full_by_id.items() if key.startswith(("TEST-I02-", "TEST-I06-1."))}
        self.assertEqual(len(expected_plan_scope), 28, "the active I02/I06 Slice-1 plan has 28 TEST-ID obligations")
        self.assertEqual(len(set(expected_plan_scope.values())), 27, "the plan obligations cover exactly 27 unique Android selectors")
        self.assertEqual(len(manifest_scope), 28)
        self.assertEqual(
            expected_plan_scope["TEST-I02-CI.2"],
            expected_plan_scope["TEST-I02-1.5"],
            "CI.2 and 1.5 intentionally share the imported-preset Proxy selector",
        )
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

    def test_profile_membership_is_exact_for_full_q29_and_a24_diagnostics(self):
        manifest = load_manifest(ROOT / ".github" / "android-acceptance-manifest.json")
        full = {entry.selector for entry in manifest.profiles["full"].selectors}
        q29 = {entry.selector for entry in manifest.profiles["q29-diagnostic"].selectors}
        a24 = {entry.selector for entry in manifest.profiles["a24-diagnostic"].selectors}
        self.assertEqual(len(full), 27)
        self.assertEqual(
            q29,
            {
                "dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
            },
        )
        self.assertEqual(
            a24,
            {
                "dev.firstagent.androidbypass.acceptance.DpiTelemetryAcceptanceTest#recreatedShadeAndActivityRejectStaleRunAndGapVotes",
            },
        )
        self.assertTrue(q29.issubset(full))
        self.assertTrue(a24.issubset(full))


if __name__ == "__main__":
    unittest.main()
