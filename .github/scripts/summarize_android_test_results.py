#!/usr/bin/env python3
"""Emit concise instrumentation test results and enforce exact selector collection."""
from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import deque
from pathlib import Path

FULL_EXPECTED = {
    ("dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest", "mainActivityLaunchesAndShowsProductName"),
    ("dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest", "startProxyAndCompleteRealSocksRequest"),
    ("dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest", "rejectMalformedCliLineAndKeepLastGood"),
    ("dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest", "startProxyWithImportedPresetAndCompleteRealSocksRequest"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "importBoundedCommunityLineAndShowTypedGroups"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "importPresetAndNativeDryValidateWithoutStartingListener"),
    ("dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest", "rejectIpSetAndUnknownFlagsWithoutChangingActivePreset"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "validateInFreshProcessWithoutBindingListener"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "engineReportsReadyAfterSocksGreetingAndStopReleasesPort"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "immediateRestartAfterStopWaitsForOneShotProcessExit"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "occupiedPortAndStartupCancellationDoNotReportRunning"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "invalidNativeArgumentsNeverReportAccepted"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "repeatedStopAfterTerminalGetsFreshAcknowledgement"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "readyCallbackCannotOverwriteNewerStopState"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "hevNativeBridgeLoadsPinnedRevisionAndExposesStats"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "repeatedStopAfterTerminalGetsFreshAcknowledgement"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "preflightTestPackageUidReachesFixtureWithoutVpn"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke"),
    ("dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest", "composeDomainsAndRejectUnsupportedEntries"),
    ("dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest", "manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "restorePriorStateOnEveryTerminalPath"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "prepareInterruptedCandidateForProcessDeath"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "restoreInterruptedCandidateAfterProcessDeath"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "blockNextCandidateUntilRecoveryCompletes"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "endActiveCandidateImmediatelyOnTerminalEngineCallback"),
    ("dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest", "corruptRecoveryJournalHoldsErrorWithoutMutatingState"),
}
DIAGNOSTIC_EXPECTED = {
    ("dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest", "mainActivityLaunchesAndShowsProductName"),
    ("dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest", "engineReportsReadyAfterSocksGreetingAndStopReleasesPort"),
    ("dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest", "hevNativeBridgeLoadsPinnedRevisionAndExposesStats"),
}


def expected_for_profile(profile: str) -> tuple[set[tuple[str, str]], str]:
    if profile == "full":
        return FULL_EXPECTED, "FULL acceptance gate: all 27 required selectors, including host-orchestrated process recovery."
    if profile == "q29-diagnostic":
        return DIAGNOSTIC_EXPECTED, (
            "NON-GATING Q29 focused diagnostic: exactly 3 selectors; not Android acceptance, "
            "not VPN/data-path/device acceptance, and not a basis for merge or I02 closure."
        )
    raise ValueError(f"Unsupported ANDROID_ACCEPTANCE_PROFILE={profile!r}; allowed: full, q29-diagnostic")


def escape_command_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def failure_diagnostic_lines(diagnostic_root: Path) -> list[str]:
    """Return bounded run-level Android evidence without claiming per-test time correlation."""
    window_state: dict[str, str] = {}
    crash_context: deque[str] = deque(maxlen=4)
    lifecycle: deque[str] = deque(maxlen=4)
    fixture: deque[str] = deque(maxlen=2)
    state_fields = (
        "mCurrentFocus",
        "mFocusedApp",
        "topResumedActivity",
        "mResumedActivity",
        "ResumedActivity",
        "mFocusedWindow",
        "FocusedWindow",
        "focusedApplication",
    )
    state_patterns = {
        field: re.compile(rf"\b{re.escape(field)}\s*(?:=|:)", re.IGNORECASE)
        for field in state_fields
    }
    crash_pattern = re.compile(
        r"(?:AndroidRuntime.*(?:FATAL EXCEPTION|Caused by:|Exception|Error)|"
        r"FATAL EXCEPTION|Fatal signal|RootViewWithoutFocusException|am_crash|am_anr|"
        r"NoClassDefFoundError|Exception in thread)",
        re.IGNORECASE,
    )
    crash_detail_pattern = re.compile(
        r"AndroidRuntime.*(?:FATAL EXCEPTION|Caused by:|Exception|Error)|^\s*at ",
        re.IGNORECASE,
    )
    lifecycle_cleanup_pattern = re.compile(
        r"due to finished inst|due to deletePackageX|isolated not needed",
        re.IGNORECASE,
    )
    app_identity_pattern = re.compile(
        r"io\.github\.firstagentdev\.byezapret|Byedpi(?:Engine|Validator)|"
        r"NexusLauncherActivity|com\.android\.settings",
        re.IGNORECASE,
    )
    lifecycle_pattern = re.compile(
        r"(?:ActivityManager|ActivityTaskManager).*(?:Start proc|has died|Scheduling restart|"
        r"Killing|crash|ANR|START u[0-9]|Displayed|Resumed)|"
        r"(?:WindowManager|InputDispatcher).*(?:focus|FocusedWindow|removeWindow)|"
        r"Byedpi(?:Engine|Validator)|VpnService",
        re.IGNORECASE,
    )
    recent: deque[str] = deque(maxlen=2)
    crash_following = 0
    logcat_path = diagnostic_root / "instrumentation-logcat.txt"
    try:
        with logcat_path.open(encoding="utf-8", errors="replace") as source:
            for raw_line in source:
                line = raw_line.rstrip()
                if crash_pattern.search(line):
                    for preceding in recent:
                        if app_identity_pattern.search(preceding) or crash_pattern.search(preceding):
                            crash_context.append(preceding[:180])
                    crash_context.append(line[:180])
                    crash_following = 3
                elif crash_following:
                    if crash_detail_pattern.search(line):
                        crash_context.append(line[:180])
                    crash_following -= 1
                if (
                    lifecycle_pattern.search(line)
                    and app_identity_pattern.search(line)
                    and not lifecycle_cleanup_pattern.search(line)
                ):
                    lifecycle.append(line[:180])
                recent.append(line)
    except OSError:
        pass

    window_path = diagnostic_root / "window-focus-diagnostics.txt"
    try:
        with window_path.open(encoding="utf-8", errors="replace") as source:
            for raw_line in source:
                line = raw_line.rstrip()
                for field, pattern in state_patterns.items():
                    if pattern.search(line):
                        window_state[field] = line[:180]
                        break
    except OSError:
        pass

    fixture_path = diagnostic_root / "vpn-http-fixture.log"
    fixture_pattern = re.compile(r'"(GET|CONNECT|POST) ([^ ?"]+)(?:\?[^ "]*)? HTTP/[^"]+"\s+(\d{3})')
    try:
        with fixture_path.open(encoding="utf-8", errors="replace") as source:
            for raw_line in source:
                match = fixture_pattern.search(raw_line)
                if match:
                    route = match.group(2)
                    if route not in {"/vpn-check", "/not-vpn-check"}:
                        route = "<other>"
                    fixture.append(f"fixture {match.group(1)} {route} -> {match.group(3)}")
    except OSError:
        pass

    result: list[str] = []
    result.extend(
        f"window-state[{field}]: {window_state[field]}"
        for field in state_fields[:5]
        if field in window_state
    )
    result.extend(f"logcat-crash: {line}" for line in crash_context)
    result.extend(f"logcat-lifecycle: {line}" for line in lifecycle)
    result.extend(fixture)
    return result


def main() -> int:
    profile = os.environ.get("ANDROID_ACCEPTANCE_PROFILE", "full")
    try:
        expected, scope_description = expected_for_profile(profile)
    except ValueError as exc:
        print(f"::error title=Android test profile::{escape_command_data(str(exc))}")
        return 2
    report_root = Path(
        sys.argv[1]
        if len(sys.argv) > 1
        else os.environ.get("ANDROID_TEST_RESULTS_ROOT", "app/build/outputs/androidTest-results/connected")
    )
    xml_files = sorted(report_root.rglob("TEST-*.xml")) if report_root.exists() else []
    summary: list[str] = ["### Android instrumentation results", f"**Test scope:** {scope_description}"]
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

    expected_formatted = {f"{class_name}#{method}" for class_name, method in expected}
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
    non_pass_cases = [
        (class_name, method, outcome)
        for (class_name, method), outcome, _, _ in cases
        if outcome != "PASS"
    ]
    collection_mismatch = len(cases) != len(expected) or actual_formatted != expected_formatted
    needs_failure_diagnostics = bool(errors) or bool(non_pass_cases) or collection_mismatch or not xml_files
    if needs_failure_diagnostics:
        diagnostics = failure_diagnostic_lines(Path(sys.argv[2] if len(sys.argv) > 2 else "artifacts"))
        if focus_cases:
            issue_line = (
                f"RootViewWithoutFocusException affected {len(focus_cases)} selector(s): "
                + ", ".join(f"{class_name}#{method}" for class_name, method in focus_cases)
            )
        elif non_pass_cases:
            issue_line = "Non-PASS selectors: " + ", ".join(
                f"{class_name}#{method}={outcome}" for class_name, method, outcome in non_pass_cases
            )
        else:
            issue_line = f"No complete passing selector result; collected {len(cases)} case(s), XML files={len(xml_files)}."
        failure_summary = [
            issue_line,
            "Run-level logcat/window/fixture excerpts are bounded and are not time-correlated to individual selectors.",
            *(diagnostics or ["No matching Android runtime, lifecycle, focus, window-state, or fixture lines were captured."]),
        ]
        failure_text = chr(10).join(failure_summary)
        summary.extend(["", "### Run-level Android failure diagnostics", *failure_summary])
        print(f"::notice title=Android failure diagnostics::{escape_command_data(failure_text)[:4_500]}")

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
    if len(cases) != len(expected) or actual_formatted != expected_formatted:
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
    issue_label = "Focused diagnostic contract" if profile == "q29-diagnostic" else "CI gate"
    summary.extend(f"\n**{issue_label}:** {error}" for error in errors)

    text = "\n".join(summary) + "\n"
    print(text, end="")
    step_summary = Path(os.environ["GITHUB_STEP_SUMMARY"]) if "GITHUB_STEP_SUMMARY" in os.environ else None
    if step_summary is not None:
        with step_summary.open("a", encoding="utf-8") as output:
            output.write(text)
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
