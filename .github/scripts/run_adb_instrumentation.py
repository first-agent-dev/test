#!/usr/bin/env python3
"""Run one exact AndroidJUnitRunner selector without Gradle package cleanup."""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

INSTRUMENTATION = "io.github.firstagentdev.byezapret.test/androidx.test.runner.AndroidJUnitRunner"
START_TEST_CODE = "1"
TERMINAL_TEST_CODES = {"0", "-2", "-3", "-4"}


def parse_status_events(output: str) -> list[dict[str, str]]:
    """Extract terminal per-test status bundles from AndroidJUnitRunner output."""
    pending: dict[str, str] = {}
    records: list[dict[str, str]] = []
    for line in output.splitlines():
        event = re.fullmatch(r"INSTRUMENTATION_STATUS: ([^=]+)=(.*)", line.strip())
        if event:
            pending[event.group(1)] = event.group(2)
            continue
        code = re.fullmatch(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line.strip())
        if not code:
            continue
        status = code.group(1)
        if status == START_TEST_CODE:
            # Each start event begins a new bundle. Do not let stale/malformed
            # fields from an earlier event make a later result look complete.
            pending = dict(pending)
            continue
        if status in TERMINAL_TEST_CODES:
            if pending.get("class") and pending.get("test"):
                record = dict(pending)
                record["status_code"] = status
                records.append(record)
            pending = {}
        else:
            # Preserve unexpected terminal events as non-passing evidence so
            # they cannot be silently ignored beside a nominal pass.
            if pending.get("test"):
                record = dict(pending)
                record["status_code"] = status
                records.append(record)
            pending = {}
    return records


def _runner_end_codes(output: str) -> list[str]:
    """Return terminal codes; a successful invocation ends with "INSTRUMENTATION_CODE: -1"."""
    return re.findall(r"^\s*INSTRUMENTATION_CODE:\s*(-?\d+)\s*$", output, re.MULTILINE)


def _has_runner_failure_marker(output: str) -> bool:
    return any(
        re.match(r"^\s*INSTRUMENTATION_(?:FAILED|ABORTED):", line)
        for line in output.splitlines()
    )


def write_junit_report(path: Path, selector: str, output: str, process_ok: bool, elapsed: float) -> bool:
    if selector.count("#") != 1:
        raise ValueError("selector must contain exactly one '#' between class and method")
    expected_class, expected_method = selector.split("#", 1)
    records = parse_status_events(output)
    runner_end_codes = _runner_end_codes(output)
    runner_end_ok = runner_end_codes == ["-1"] and not _has_runner_failure_marker(output)
    exact_single_result = (
        len(records) == 1
        and records[0].get("class") == expected_class
        and records[0].get("test") == expected_method
    )
    result_code = records[0].get("status_code") if exact_single_result else None
    passed = process_ok and runner_end_ok and exact_single_result and result_code == "0"
    test_failed = exact_single_result and result_code == "-2"
    test_skipped = exact_single_result and result_code in {"-3", "-4"}

    suite = ET.Element(
        "testsuite",
        {
            "name": "host-orchestrated-process-death",
            "tests": "1",
            "failures": "1" if test_failed else "0",
            "errors": "1" if not passed and not test_failed and not test_skipped else "0",
            "skipped": "1" if test_skipped else "0",
            "time": f"{max(0.0, elapsed):.3f}",
        },
    )
    case = ET.SubElement(
        suite,
        "testcase",
        {"classname": expected_class, "name": expected_method, "time": f"{max(0.0, elapsed):.3f}"},
    )
    if not passed:
        status = result_code or "missing-or-ambiguous"
        detail = (
            f"Direct instrumentation did not produce exactly one passing result for {selector}; "
            f"process_ok={process_ok}, runner_end_codes={runner_end_codes!r}, "
            f"runner_failure_marker={_has_runner_failure_marker(output)}, "
            f"collected_results={len(records)}, status_code={status}.\n\n"
            f"{output[-12000:]}"
        )
        if test_failed:
            ET.SubElement(case, "failure", {"message": "AndroidJUnitRunner test assertion failed"}).text = detail
        elif test_skipped:
            ET.SubElement(case, "skipped", {"message": "AndroidJUnitRunner test was skipped"}).text = detail
        else:
            ET.SubElement(case, "error", {"message": "AndroidJUnitRunner status or selector collection error"}).text = detail
    path.parent.mkdir(parents=True, exist_ok=True)
    ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)
    return passed


def _text(value: str | bytes | None) -> str:
    if value is None:
        return ""
    if isinstance(value, bytes):
        return value.decode("utf-8", errors="replace")
    return value


def _combine_streams(stdout: str | bytes | None, stderr: str | bytes | None) -> str:
    out = _text(stdout)
    err = _text(stderr)
    if out and err:
        return f"{out}{'' if out.endswith(chr(10)) else chr(10)}{err}"
    return out or err


def run_instrumentation(command: list[str], timeout: int) -> tuple[str, bool, float]:
    """Run adb, retaining partial stdout/stderr if the command times out."""
    started = time.monotonic()
    try:
        completed = subprocess.run(
            command,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            check=False,
        )
        output = _combine_streams(completed.stdout, completed.stderr)
        process_ok = completed.returncode == 0
    except subprocess.TimeoutExpired as failure:
        output = _combine_streams(failure.stdout, failure.stderr)
        timeout_note = f"Instrumentation command timed out after {timeout} seconds."
        output = f"{output}{'' if not output or output.endswith(chr(10)) else chr(10)}{timeout_note}"
        process_ok = False
    except OSError as failure:
        output = f"Instrumentation command failed: {failure}"
        process_ok = False
    return output, process_ok, time.monotonic() - started


def build_instrumentation_command(adb: str, serial: str, selector: str) -> list[str]:
    """Request raw status events so the host can validate the exact test result."""
    return [
        adb, "-s", serial, "shell", "am", "instrument", "-w", "-r",
        "-e", "class", selector, INSTRUMENTATION,
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True, help="Resolved adb executable")
    parser.add_argument("--serial", required=True, help="Selected emulator/device serial")
    parser.add_argument("--selector", required=True, help="Fully qualified class#method selector")
    parser.add_argument("--phase-dir", required=True, type=Path, help="Directory for raw output and JUnit XML")
    parser.add_argument("--timeout", type=int, default=1500, help="Instrumentation timeout in seconds")
    args = parser.parse_args(argv)
    if args.selector.count("#") != 1 or not all(args.selector.split("#", 1)):
        parser.error("--selector must be a fully qualified class#method")

    command = build_instrumentation_command(args.adb, args.serial, args.selector)
    output, process_ok, elapsed = run_instrumentation(command, args.timeout)

    args.phase_dir.mkdir(parents=True, exist_ok=True)
    # Always persist the complete captured output (including partial timeout
    # output); JUnit keeps only a bounded diagnostic tail to avoid huge XML.
    raw_path = args.phase_dir / "instrumentation-output.txt"
    raw_path.write_text(output, encoding="utf-8")
    report = args.phase_dir / "TEST-process-death.xml"
    passed = write_junit_report(report, args.selector, output, process_ok, elapsed)
    if passed:
        print(f"PASS: direct instrumentation selector {args.selector}")
        return 0
    print(f"::error title=AndroidJUnitRunner selector failed::{args.selector}; see {report}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
