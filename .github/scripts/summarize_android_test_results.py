#!/usr/bin/env python3
"""Emit concise instrumentation test results and enforce exact selector collection."""
from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import deque
from pathlib import Path

EXPECTED = {
    ("dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest", "mainActivityLaunchesAndShowsProductName"),
    ("dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest", "startProxyAndCompleteRealSocksRequest"),
    ("dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest", "rejectMalformedCliLineAndKeepLastGood"),
    ("dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest", "startProxyWithImportedPresetAndCompleteRealSocksRequest"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "importBoundedCommunityLineAndShowTypedGroups"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "importPresetAndNativeDryValidateWithoutStartingListener"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "rejectIpSetAndUnknownFlagsWithoutChangingActivePreset"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "validateInFreshProcessWithoutBindingListener"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "engineReportsReadyAfterSocksGreetingAndStopReleasesPort"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "occupiedPortAndStartupCancellationDoNotReportRunning"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "invalidNativeArgumentsNeverReportAccepted"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "preflightTestPackageUidReachesFixtureWithoutVpn"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "startHevVpnExcludeTelegramAndRelayAndRevoke"),
}


def escape_command_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def focus_diagnostic_lines(diagnostic_root: Path) -> list[str]:
    """Read only bounded activity/window/focus evidence from the on-run diagnostic files."""
    selected: deque[str] = deque(maxlen=24)
    patterns = re.compile(
        r"RootViewWithoutFocusException|ActivityTaskManager|WindowManager|InputDispatcher|"
        r"mCurrentFocus|mFocusedApp|FocusedWindow|focusedApplication|topResumedActivity|"
        r"ResumedActivity|focus.*window|window.*focus|\bSTART u[0-9]|\bDisplayed",
        re.IGNORECASE,
    )
    for name in ("instrumentation-logcat.txt", "window-focus-diagnostics.txt"):
        path = diagnostic_root / name
        try:
            with path.open(encoding="utf-8", errors="replace") as source:
                for raw_line in source:
                    line = raw_line.rstrip("\r\n")
                    if patterns.search(line):
                        selected.append(f"[{name}] {line[:300]}")
        except OSError:
            continue
    return list(selected)


def main() -> int:
    report_root = Path(sys.argv[1] if len(sys.argv) > 1 else "app/build/outputs/androidTest-results/connected")
    xml_files = sorted(report_root.rglob("TEST-*.xml")) if report_root.exists() else []
    summary: list[str] = ["### Android instrumentation results"]
    errors: list[str] = []
    cases: list[tuple[tuple[str, str], str, str, float]] = []

    for xml_file in xml_files:
        try:
            root = ET.parse(xml_file).getroot()
        except (ET.ParseError, OSError) as exc:
            errors.append(f"Could not parse `{xml_file}`: {exc}")
            continue
        for case in root.findall(".//testcase"):
            key = (case.attrib.get("classname", ""), case.attrib.get("name", ""))
            failure = case.find("failure")
            error = case.find("error")
            skipped = case.find("skipped")
            if failure is not None:
                message = failure.attrib.get("message", "").strip()
                trace = (failure.text or "").strip()
                detail = "\n".join(part for part in (message, trace) if part)
                # Espresso can serialize a window-focus/setup failure as a JUnit <failure>;
                # it is an execution error, not a product assertion result.
                outcome = "ERROR" if "RootViewWithoutFocusException" in detail else "FAIL"
            elif error is not None:
                message = error.attrib.get("message", "").strip()
                trace = (error.text or "").strip()
                detail = "\n".join(part for part in (message, trace) if part)
                outcome = "ERROR"
            elif skipped is not None:
                outcome, detail = "SKIPPED", skipped.attrib.get("message", "")
            else:
                outcome, detail = "PASS", ""
            try:
                duration_seconds = max(0.0, float(case.attrib.get("time", "0")))
            except ValueError:
                duration_seconds = 0.0
            cases.append((key, outcome, detail, duration_seconds))

    expected_formatted = {f"{class_name}#{method}" for class_name, method in EXPECTED}
    actual_formatted = {f"{class_name}#{method}" for (class_name, method), _, _, _ in cases}
    pass_count = sum(outcome == "PASS" for _, outcome, _, _ in cases)
    fail_count = sum(outcome == "FAIL" for _, outcome, _, _ in cases)
    error_count = sum(outcome == "ERROR" for _, outcome, _, _ in cases)
    skipped_count = sum(outcome == "SKIPPED" for _, outcome, _, _ in cases)
    test_time_seconds = sum(duration for _, _, _, duration in cases)
    summary.append(
        f"Collected {len(cases)} tests: {pass_count} passed, {fail_count} failed, "
        f"{error_count} errors, {skipped_count} skipped."
    )
    summary.append(
        f"Reported instrumentation test time: {test_time_seconds:.1f}s total "
        "(sum of JUnit testcase durations; excludes emulator boot and Gradle setup)."
    )

    focus_cases = [
        (class_name, method)
        for (class_name, method), outcome, detail, _ in cases
        if outcome == "ERROR" and "RootViewWithoutFocusException" in detail
    ]
    if focus_cases:
        diagnostics = focus_diagnostic_lines(Path(sys.argv[2] if len(sys.argv) > 2 else "artifacts"))
        focus_summary = [
            f"RootViewWithoutFocusException affected {len(focus_cases)} selector(s): "
            + ", ".join(f"{class_name}#{method}" for class_name, method in focus_cases),
            "Captured activity/window/focus excerpts follow; the final dumpsys snapshot is post-suite and is not time-correlated to each selector.",
            *(diagnostics or ["No matching ActivityTaskManager/WindowManager/focus log lines were captured."]),
        ]
        focus_text = chr(10).join(focus_summary)
        summary.extend(["", "### UI focus diagnostics", *focus_summary])
        print(f"::notice title=Android UI focus diagnostics::{escape_command_data(focus_text)[:4_500]}")

    for (class_name, method), outcome, detail, duration_seconds in cases:
        summary.append(f"- **{outcome}** `{class_name}#{method}` ({duration_seconds:.2f}s)")
        detail_lines = [line.strip() for line in detail.splitlines() if line.strip()]
        for line in detail_lines[:4]:
            summary.append(f"  - {line[:4_000]}")
        # Keep bounded per-test outcomes and short stack context available through the
        # Actions Checks API even when artifact/log downloads are unavailable.
        annotation_detail = " | ".join(detail_lines[:4])[:3_500]
        annotation = escape_command_data(
            f"{outcome} {class_name}#{method} ({duration_seconds:.2f}s): {annotation_detail}"
        )
        level = "error" if outcome in {"FAIL", "ERROR"} else "warning" if outcome == "SKIPPED" else "notice"
        print(f"::{level} title=Android instrumentation result::{annotation}")

    if not xml_files:
        errors.append(f"No instrumentation XML reports found under `{report_root}`.")
    if fail_count:
        errors.append(f"{fail_count} instrumentation test(s) failed.")
    if len(cases) != len(EXPECTED) or actual_formatted != expected_formatted:
        missing = sorted(expected_formatted - actual_formatted)
        unexpected = sorted(actual_formatted - expected_formatted)
        errors.append(f"Selector collection mismatch; missing={missing}, unexpected={unexpected}.")
    if skipped_count:
        errors.append(f"{skipped_count} instrumentation test(s) were skipped.")
    if error_count:
        errors.append(f"{error_count} instrumentation test(s) errored.")
    if len(actual_formatted) != len(cases):
        errors.append("Duplicate instrumentation test cases were reported.")
    case_outcomes = "; ".join(
        f"{class_name}#{method}={outcome}"
        for (class_name, method), outcome, _, _ in cases
    )
    missing_formatted = sorted(expected_formatted - actual_formatted)
    unexpected_formatted = sorted(actual_formatted - expected_formatted)
    annotation = escape_command_data(
        f"collected={len(cases)} pass={pass_count} fail={fail_count} error={error_count} "
        f"skipped={skipped_count}; missing={missing_formatted}; unexpected={unexpected_formatted}; "
        f"selectors: {case_outcomes}"
    )
    annotation_level = "error" if errors else "notice"
    print(f"::{annotation_level} title=Android instrumentation summary::{annotation}")
    summary.extend(f"\n**CI gate:** {error}" for error in errors)

    text = "\n".join(summary) + "\n"
    print(text, end="")
    step_summary = Path(os.environ["GITHUB_STEP_SUMMARY"]) if "GITHUB_STEP_SUMMARY" in os.environ else None
    if step_summary is not None:
        with step_summary.open("a", encoding="utf-8") as output:
            output.write(text)
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
