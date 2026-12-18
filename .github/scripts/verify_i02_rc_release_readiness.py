#!/usr/bin/env python3
"""Fail closed if the I02 release candidate omits planned Android acceptance tests."""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

from android_test_manifest import AndroidAcceptanceManifest, parse_manifest

ROOT = Path(__file__).resolve().parents[2]
PLAN = Path("worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md")
RUNNER = Path(".github/scripts/run_android_acceptance.sh")
SUMMARIZER = Path(".github/scripts/summarize_android_test_results.py")
MANIFEST = Path(".github/android-acceptance-manifest.json")
REQUIRED_IMPLEMENTED_STEPS = (
    "STEP-I02-1.1",
    "STEP-I02-2.0",
    "STEP-I02-2.1",
    "STEP-I02-3.1",
)
SELECTOR_PATTERN = re.compile(
    r"dev\.firstagent\.androidbypass\.acceptance\.[A-Za-z0-9_]+#[A-Za-z0-9_]+"
)


def _planned_android_selectors(plan_text: str) -> list[tuple[str, str]]:
    rows: list[tuple[str, str]] = []
    for match in re.finditer(
        r"^\|\s*(TEST-I02-[^|]+)\s*\|[^|]*\|\s*`([^`]+)`\s*\|",
        plan_text,
        re.MULTILINE,
    ):
        test_id, command = (part.strip() for part in match.groups())
        if ":app:connectedDebugAndroidTest" not in command:
            continue
        selector = re.search(r"android\.testInstrumentationRunnerArguments\.class='([^']+)'", command)
        if selector is None:
            rows.append((test_id, "<unparseable connectedAndroidTest selector>"))
        else:
            rows.append((test_id, selector.group(1)))
    return rows


def _manifest_from_text(manifest_text: str) -> AndroidAcceptanceManifest:
    return parse_manifest(
        json.loads(manifest_text),
        str(MANIFEST),
    )


def release_readiness_errors(
    plan_text: str,
    runner_text: str,
    summarizer_text: str,
    manifest_text: str,
) -> list[str]:
    errors: list[str] = []
    for step_id in REQUIRED_IMPLEMENTED_STEPS:
        if re.search(rf"(?m)^- \[x\] {re.escape(step_id)}:", plan_text) is None:
            errors.append(f"{step_id} is not marked complete in the I02 plan")

    if ".github/scripts/android_test_manifest.py" not in runner_text or "--format selectors" not in runner_text:
        errors.append("Android acceptance runner does not load exact selectors from the shared manifest")
    if (
        "from android_test_manifest import load_manifest, profile_for, profile_summary" not in summarizer_text
        or "profile_for(load_manifest(), profile)" not in summarizer_text
    ):
        errors.append("Android result summarizer does not resolve its strict result set from the shared manifest")

    try:
        manifest = _manifest_from_text(manifest_text)
    except (ValueError, json.JSONDecodeError) as exc:
        errors.append(f"Android acceptance manifest is invalid: {exc}")
        return errors

    full = manifest.profiles["full"]
    full_selectors = {entry.selector for entry in full.selectors}
    selectors_by_test_id = {
        test_id: entry.selector
        for entry in full.selectors
        for test_id in entry.test_ids
    }
    planned = _planned_android_selectors(plan_text)
    if not planned:
        errors.append("I02 plan contains no parseable connected Android TEST-ID selectors")

    planned_i02_ids: set[str] = set()
    seen_plan_ids: set[str] = set()
    for test_id, selector in planned:
        planned_i02_ids.add(test_id)
        if test_id in seen_plan_ids:
            errors.append(f"I02 plan repeats connected Android TEST-ID {test_id}")
        seen_plan_ids.add(test_id)
        if selector.startswith("<"):
            errors.append(f"{test_id} does not declare a parseable exact instrumentation selector")
            continue
        if SELECTOR_PATTERN.fullmatch(selector) is None:
            errors.append(f"{test_id} does not declare a parseable exact instrumentation selector: {selector}")
            continue
        manifest_selector = selectors_by_test_id.get(test_id)
        if manifest_selector is None:
            errors.append(f"{test_id} is absent from the full Android acceptance manifest")
        elif manifest_selector != selector:
            errors.append(
                f"{test_id} selector differs from the full Android acceptance manifest: "
                f"plan={selector}; manifest={manifest_selector}"
            )
        if selector not in full_selectors:
            errors.append(f"{test_id} selector is absent from the full Android acceptance profile: {selector}")

    manifest_i02_ids = {
        test_id for test_id in selectors_by_test_id if test_id.startswith("TEST-I02-")
    }
    for test_id in sorted(manifest_i02_ids - planned_i02_ids):
        errors.append(f"{test_id} is present in the full Android acceptance manifest but has no connected row in the I02 plan")
    return errors


def main() -> int:
    plan_path = ROOT / PLAN
    runner_path = ROOT / RUNNER
    summarizer_path = ROOT / SUMMARIZER
    manifest_path = ROOT / MANIFEST
    required_paths = (plan_path, runner_path, summarizer_path, manifest_path)
    if not all(path.is_file() for path in required_paths):
        print(
            "::error title=I02 RC release readiness::Required plan, Android acceptance runner, "
            "strict result summarizer, or selector manifest is missing",
            file=sys.stderr,
        )
        return 1

    errors = release_readiness_errors(
        plan_path.read_text(encoding="utf-8"),
        runner_path.read_text(encoding="utf-8"),
        summarizer_path.read_text(encoding="utf-8"),
        manifest_path.read_text(encoding="utf-8"),
    )
    if errors:
        for error in errors:
            print(f"::error title=I02 RC release readiness::{error}", file=sys.stderr)
        print(
            "I02 RC release is blocked until every planned device selector is mapped to the full "
            "manifest profile and required implementation gates are complete.",
            file=sys.stderr,
        )
        return 1

    print(
        "PASS: every planned I02 connected-Android TEST-ID maps to its exact selector in the full "
        "manifest profile; the runner and result summarizer consume that shared manifest"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
