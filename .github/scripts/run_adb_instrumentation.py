#!/usr/bin/env python3
"""Run one AndroidJUnitRunner selector without Gradle package cleanup between recovery phases."""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

INSTRUMENTATION = "io.github.firstagentdev.byezapret.test/androidx.test.runner.AndroidJUnitRunner"
TERMINAL_TEST_CODES = {"0", "-2", "-3", "-4"}


def parse_status_events(output: str) -> list[dict[str, str]]:
    """Extract completed test status blocks emitted by AndroidJUnitRunner."""
    pending: dict[str, str] = {}
    records: list[dict[str, str]] = []
    for line in output.splitlines():
        event = re.match(r"INSTRUMENTATION_STATUS: ([^=]+)=(.*)$", line)
        if event:
            pending[event.group(1)] = event.group(2)
            continue
        code = re.match(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)$", line)
        if not code:
            continue
        status = code.group(1)
        if status in TERMINAL_TEST_CODES and pending.get("test"):
            record = dict(pending)
            record["status_code"] = status
            records.append(record)
            pending = {}
        elif status != "1":
            pending = {}
    return records


def write_junit_report(path: Path, selector: str, output: str, process_ok: bool, elapsed: float) -> bool:
    expected_class, expected_method = selector.rsplit("#", 1)
    records = parse_status_events(output)
    matching = [
        record for record in records
        if record.get("class") == expected_class and record.get("test") == expected_method
    ]
    valid_runner_end = "INSTRUMENTATION_CODE: -1" in output
    one_result = len(matching) == 1
    result_code = matching[0].get("status_code") if one_result else None
    passed = process_ok and valid_runner_end and one_result and result_code == "0"
    test_failed = one_result and result_code == "-2"
    test_skipped = one_result and result_code in {"-3", "-4"}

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
        status = result_code or "missing"
        detail = (
            f"Direct instrumentation did not produce exactly one passing result for {selector}; "
            f"process_ok={process_ok}, runner_end={valid_runner_end}, status_code={status}.\n\n"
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


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True, help="Resolved adb executable")
    parser.add_argument("--serial", required=True, help="Selected emulator/device serial")
    parser.add_argument("--selector", required=True, help="Fully qualified class#method selector")
    parser.add_argument("--phase-dir", required=True, type=Path, help="Directory for raw output and JUnit XML")
    parser.add_argument("--timeout", type=int, default=1500, help="Instrumentation timeout in seconds")
    args = parser.parse_args(argv)
    if "#" not in args.selector:
        parser.error("--selector must be a fully qualified class#method")

    command = [
        args.adb, "-s", args.serial, "shell", "am", "instrument", "-w",
        "-e", "class", args.selector, INSTRUMENTATION,
    ]
    started = time.monotonic()
    process_ok = False
    try:
        completed = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=args.timeout, check=False)
        output = completed.stdout + completed.stderr
        process_ok = completed.returncode == 0
    except (OSError, subprocess.TimeoutExpired) as failure:
        output = f"Instrumentation command failed: {failure}"
    elapsed = time.monotonic() - started

    args.phase_dir.mkdir(parents=True, exist_ok=True)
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
