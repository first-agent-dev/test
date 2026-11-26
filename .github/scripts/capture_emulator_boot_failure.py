#!/usr/bin/env python3
"""Collect bounded QEMU/AVD/adb state after the emulator action fails."""
from __future__ import annotations

from collections import deque
import os
import re
import subprocess
from pathlib import Path
from typing import Callable, Iterable

Runner = Callable[[list[str]], tuple[int, str]]


def run_command(command: list[str]) -> tuple[int, str]:
    try:
        result = subprocess.run(command, check=False, capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return 127, str(exc)
    return result.returncode, (result.stdout + result.stderr).strip()


def command_section(command: list[str], runner: Runner) -> str:
    status, output = runner(command)
    return f"$ {' '.join(command)} (exit {status})\n{output or '<no output>'}"


def tail(path: Path, count: int = 100) -> str:
    try:
        lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    except OSError as exc:
        return f"<unavailable: {exc}>"
    return "\n".join(lines[-count:]) or "<empty>"


def relevant_logcat(output: str, limit: int = 120) -> str:
    lines = output.splitlines()
    marker = re.compile(
        r"AndroidRuntime|FATAL EXCEPTION|Fatal signal|tombstone|byezapret|Byedpi|validator|"
        r"Process .*died|Killing .*isolated|am_crash|am_anr|libc:\s+Fatal",
        re.IGNORECASE,
    )
    selected: set[int] = set()
    for index, line in enumerate(lines):
        if marker.search(line):
            selected.update(range(max(0, index - 2), min(len(lines), index + 6)))
    if selected:
        return "\n".join(lines[index] for index in sorted(selected)[-limit:])
    return "\n".join(lines[-min(limit, 30):]) or "<empty>"


def validator_logcat(output: str | Iterable[str], max_lines: int = 40, max_chars: int = 3_500) -> str:
    """Keep bounded validator stage/process evidence visible ahead of noisy system logcat."""
    marker = re.compile(
        r"ByedpiValidator|(?:ActivityManager|ActivityTaskManager|am_proc_(?:start|died)).*"
        r"(?:validator|io\.github\.firstagentdev\.byezapret)",
        re.IGNORECASE,
    )
    lines = output.splitlines() if isinstance(output, str) else output
    matches: deque[str] = deque(maxlen=max_lines)
    for line in lines:
        if marker.search(line):
            matches.append(line.rstrip("\r\n"))
    if not matches:
        return "<no validator-tag/process lifecycle lines in captured logcat>"

    bounded_lines = [line if len(line) <= 500 else line[:497] + "..." for line in matches]
    rendered = "\n".join(bounded_lines)
    if len(rendered) > max_chars:
        rendered = "<older validator lines truncated>\n" + rendered[-(max_chars - 36):]
    return rendered


def validator_logcat_file(path: Path) -> str:
    """Scan the whole logcat file in a bounded-memory stream; report read errors as data."""
    try:
        with path.open(encoding="utf-8", errors="replace") as stream:
            return validator_logcat(stream)
    except OSError as exc:
        return f"<unavailable: {exc}>"


def collect_report(workspace: Path, avd_home: Path, runner: Runner = run_command) -> str:
    logcat_file = workspace / "artifacts" / "instrumentation-logcat.txt"
    if logcat_file.is_file():
        logcat_output = tail(logcat_file, 1000)
        validator_output = validator_logcat_file(logcat_file)
        logcat_section = (
            f"Instrumentation-time logcat tail ({logcat_file}; relevant lines):\n"
            f"{relevant_logcat(logcat_output)}"
        )
    else:
        logcat_command = ["adb", "-s", "emulator-5554", "logcat", "-d", "-t", "1000", "-v", "brief"]
        logcat_status, logcat_output = runner(logcat_command)
        validator_output = validator_logcat(logcat_output)
        logcat_section = (
            f"$ {' '.join(logcat_command)} (exit {logcat_status}; relevant tail)\n"
            f"{relevant_logcat(logcat_output)}"
        )

    sections = [
        "Emulator boot/test failure diagnostics",
        "Validator-specific stage/process evidence:\n" + validator_output,
        command_section(["df", "-h", str(avd_home)], runner),
        command_section(["du", "-sh", str(avd_home)], runner),
        command_section(["adb", "devices", "-l"], runner),
        command_section(["pgrep", "-af", "emulator|qemu-system"], runner),
        logcat_section,
    ]

    process_log = workspace / "artifacts" / "emulator-process.log"
    sections.append(f"QEMU stdout/stderr tail ({process_log}):\n{tail(process_log)}")

    avd_logs = sorted(avd_home.glob("*.avd/*.log"))
    if avd_logs:
        for log_path in avd_logs[:5]:
            sections.append(f"AVD log tail ({log_path}):\n{tail(log_path, 60)}")
    else:
        sections.append("No AVD *.log files found.")

    files: list[str] = []
    for path in sorted(avd_home.glob("*.avd/**/*")):
        if path.is_file() and (path.suffix in {".img", ".log", ".lock"} or path.name.endswith(".lock")):
            try:
                size = path.stat().st_size
            except OSError:
                size = -1
            files.append(f"{size} bytes {path}")
        if len(files) >= 40:
            break
    sections.append("AVD image/log file sizes:\n" + ("\n".join(files) if files else "<none>"))
    return "\n\n".join(sections)


def github_annotation(report: str) -> str:
    flattened = " | ".join(line.strip() for line in report.splitlines() if line.strip())
    if len(flattened) > 5000:
        flattened = flattened[:4997] + "..."
    flattened = flattened.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return f"::error title=Emulator boot failure diagnostics::{flattened}"


def main() -> int:
    workspace = Path(os.environ.get("GITHUB_WORKSPACE", Path.cwd()))
    avd_home = Path(os.environ.get("ANDROID_AVD_HOME", Path.home() / ".android" / "avd"))
    report = collect_report(workspace, avd_home)
    output_path = workspace / "artifacts" / "emulator-boot-failure.txt"
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report + "\n", encoding="utf-8")
    print(report)
    print(github_annotation(report))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
