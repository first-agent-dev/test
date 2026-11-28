#!/usr/bin/env python3
"""Fail closed if the I02 release candidate omits planned Android acceptance tests."""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PLAN = Path("worklogs/android-dpi-tg-bypass/increments/increment-02-dpi-contour-foundation.md")
RUNNER = Path(".github/scripts/run_android_acceptance.sh")
SUMMARIZER = Path(".github/scripts/summarize_android_test_results.py")
REQUIRED_IMPLEMENTED_STEPS = (
    "STEP-I02-1.1",
    "STEP-I02-2.0",
    "STEP-I02-2.1",
    "STEP-I02-3.1",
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


def _full_runner_selectors(runner_text: str) -> set[str] | None:
    match = re.search(r"readonly FULL_TEST_SELECTORS=\(\n(.*?)\n\)", runner_text, re.DOTALL)
    if match is None:
        return None
    return set(re.findall(r"^\s*'([^']+#[A-Za-z0-9_]+)'\s*$", match.group(1), re.MULTILINE))


def _strict_summarizer_selectors(summarizer_text: str) -> set[str] | None:
    match = re.search(r"FULL_EXPECTED = \{\n(.*?)\n\}\nDIAGNOSTIC_EXPECTED", summarizer_text, re.DOTALL)
    if match is None:
        return None
    return {
        f"{class_name}#{method_name}"
        for class_name, method_name in re.findall(r'\("([^"#]+)", "([^"#]+)"\)', match.group(1))
    }


def release_readiness_errors(plan_text: str, runner_text: str, summarizer_text: str) -> list[str]:
    errors: list[str] = []
    for step_id in REQUIRED_IMPLEMENTED_STEPS:
        if re.search(rf"(?m)^- \[x\] {re.escape(step_id)}:", plan_text) is None:
            errors.append(f"{step_id} is not marked complete in the I02 plan")

    full_selectors = _full_runner_selectors(runner_text)
    if full_selectors is None:
        errors.append("exact FULL_TEST_SELECTORS block is missing from Android acceptance runner")
        full_selectors = set()
    strict_selectors = _strict_summarizer_selectors(summarizer_text)
    if strict_selectors is None:
        errors.append("exact FULL_EXPECTED block is missing from Android result summarizer")
        strict_selectors = set()

    planned = _planned_android_selectors(plan_text)
    if not planned:
        errors.append("I02 plan contains no parseable connected Android TEST-ID selectors")
    for test_id, selector in planned:
        if selector.startswith("<"):
            errors.append(f"{test_id} does not declare a parseable exact instrumentation selector")
        elif re.fullmatch(r"dev\.firstagent\.androidbypass\.acceptance\.[A-Za-z0-9_]+#[A-Za-z0-9_]+", selector) is None:
            errors.append(f"{test_id} does not declare a parseable exact instrumentation selector: {selector}")
        elif selector not in full_selectors:
            errors.append(f"{test_id} selector is absent from FULL_TEST_SELECTORS: {selector}")
        if not selector.startswith("<") and selector not in strict_selectors:
            errors.append(f"{test_id} selector is absent from the strict FULL_EXPECTED results gate: {selector}")
    return errors


def main() -> int:
    plan_path = ROOT / PLAN
    runner_path = ROOT / RUNNER
    summarizer_path = ROOT / SUMMARIZER
    if not plan_path.is_file() or not runner_path.is_file() or not summarizer_path.is_file():
        print("::error title=I02 RC release readiness::Required plan, Android acceptance runner, or strict result summarizer is missing", file=sys.stderr)
        return 1

    errors = release_readiness_errors(
        plan_path.read_text(encoding="utf-8"),
        runner_path.read_text(encoding="utf-8"),
        summarizer_path.read_text(encoding="utf-8"),
    )
    if errors:
        for error in errors:
            print(f"::error title=I02 RC release readiness::{error}", file=sys.stderr)
        print("I02 RC release is blocked until every planned device selector is wired and its implementation gate is complete.", file=sys.stderr)
        return 1

    print("PASS: every planned I02 connected-Android selector is in the full acceptance gate and required implementation steps are complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
