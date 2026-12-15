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


def redact_diagnostic_line(line: str) -> str:
    """Avoid echoing native parser values into Actions logs or annotations."""
    return re.sub(r"(?i)(invalid value:).*", r"\1 <redacted>", line)


def clip_diagnostic_line(line: str, limit: int = 500) -> str:
    return line if len(line) <= limit else line[: limit - 3] + "..."


def iter_capped_lines(stream: Iterable[str], max_read: int = 4_096) -> Iterable[str]:
    """Yield lines with bounded per-line reads, discarding oversized line tails."""
    reader = getattr(stream, "readline")
    while True:
        line = reader(max_read + 1)
        if not line:
            return
        if len(line) > max_read and not line.endswith(("\n", "\r")):
            while True:
                remainder = reader(max_read + 1)
                if not remainder or remainder.endswith(("\n", "\r")):
                    break
            line = line[:max_read] + "...<line tail discarded>"
        yield line


def tail(path: Path, count: int = 100) -> str:
    try:
        with path.open(encoding="utf-8", errors="replace") as stream:
            lines = deque(
                (
                    clip_diagnostic_line(redact_diagnostic_line(line.rstrip("\r\n")))
                    for line in iter_capped_lines(stream)
                ),
                maxlen=count,
            )
    except OSError as exc:
        return f"<unavailable: {exc}>"
    return "\n".join(lines) or "<empty>"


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
        return "\n".join(clip_diagnostic_line(redact_diagnostic_line(lines[index])) for index in sorted(selected)[-limit:])
    return "\n".join(clip_diagnostic_line(redact_diagnostic_line(line)) for line in lines[-min(limit, 30):]) or "<empty>"


def bounded_diagnostic_lines(
    lines: Iterable[str], max_lines: int, max_chars: int, label: str = "diagnostic"
) -> str:
    bounded_lines = [clip_diagnostic_line(line) for line in lines]
    rendered = "\n".join(bounded_lines[-max_lines:])
    if len(rendered) > max_chars:
        prefix = f"<older {label} lines truncated>\n"
        rendered = prefix + rendered[-(max_chars - len(prefix)):]
    return rendered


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
            matches.append(clip_diagnostic_line(redact_diagnostic_line(line.rstrip("\r\n"))))
    if not matches:
        return "<no validator-tag/process lifecycle lines in captured logcat>"
    return bounded_diagnostic_lines(matches, max_lines, max_chars, "validator")


def exception_context(output: str | Iterable[str], max_lines: int = 24, max_chars: int = 1_800) -> str:
    """Capture bounded context around Android crashes and validator service stack frames."""
    marker = re.compile(
        r"FATAL EXCEPTION|Fatal signal|tombstone|am_crash|am_anr|libc:\s+Fatal|"
        r"ByedpiValidatorService\.[\w$]+\(|AndroidRuntime.*(?:Exception|Error|Caused by:)",
        re.IGNORECASE,
    )
    lines = output.splitlines() if isinstance(output, str) else output
    recent: deque[str] = deque(maxlen=4)
    context: deque[str] = deque(maxlen=max_lines)
    following = 0

    def append_context(line: str) -> None:
        safe_line = clip_diagnostic_line(redact_diagnostic_line(line.rstrip("\r\n")))
        if safe_line not in context:
            context.append(safe_line)

    for line in lines:
        if marker.search(line):
            for previous in recent:
                append_context(previous)
            append_context(line)
            following = 6
        elif following:
            append_context(line)
            following -= 1
        recent.append(line)

    if not context:
        return "<no crash/exception or validator stack-frame context in captured logcat>"
    return bounded_diagnostic_lines(context, max_lines, max_chars, "crash/exception")


def validator_logcat_file(path: Path) -> str:
    """Scan the whole logcat file in a bounded-memory stream; report read errors as data."""
    try:
        with path.open(encoding="utf-8", errors="replace") as stream:
            return validator_logcat(iter_capped_lines(stream))
    except OSError as exc:
        return f"<unavailable: {exc}>"


def engine_logcat(output: str | Iterable[str], max_lines: int = 28, max_chars: int = 1_800) -> str:
    """Keep app-engine and native listener startup/teardown evidence visible in CI checks."""
    marker = re.compile(
        r"ByedpiEngine|ByedpiNative|byedpi-engine|(?:ActivityManager|ActivityTaskManager|am_proc_(?:start|died)).*"
        r"(?::engine\b|ByedpiEngineService)",
        re.IGNORECASE,
    )
    lines = output.splitlines() if isinstance(output, str) else output
    matches: deque[str] = deque(maxlen=max_lines)
    for line in lines:
        if marker.search(line):
            matches.append(clip_diagnostic_line(redact_diagnostic_line(line.rstrip("\r\n"))))
    if not matches:
        return "<no engine-tag/process lifecycle lines in captured logcat>"
    return bounded_diagnostic_lines(matches, max_lines, max_chars, "engine")


def engine_logcat_file(path: Path) -> str:
    """Scan the whole logcat file in bounded memory for engine lifecycle evidence."""
    try:
        with path.open(encoding="utf-8", errors="replace") as stream:
            return engine_logcat(iter_capped_lines(stream))
    except OSError as exc:
        return f"<unavailable: {exc}>"


def exception_context_file(path: Path) -> str:
    """Scan the whole logcat file for bounded crash context without loading it all."""
    try:
        with path.open(encoding="utf-8", errors="replace") as stream:
            return exception_context(iter_capped_lines(stream))
    except OSError as exc:
        return f"<unavailable: {exc}>"


def collect_engine_live(workspace: Path, runner: Runner = run_command) -> str:
    """E381: targeted, untailed ByedpiEngine lifecycle dump.

    Prefer the whole-file scan of instrumentation-logcat.txt (complete, no
    adb round-trip); fall back to a live targeted dump whose failure detail
    stays visible (the first version reported a bare exit 127 with the
    cause dropped).
    """
    logcat_file = workspace / "artifacts" / "instrumentation-logcat.txt"
    if logcat_file.is_file():
        try:
            with logcat_file.open(encoding="utf-8", errors="replace") as stream:
                # Generous bounds: the first run kept only the last 28 engine
                # lines (1.8k chars), cutting the "Starting isolated engine"
                # head that the #09 root-cause hinges on.
                section = engine_logcat(iter_capped_lines(stream), max_lines=400, max_chars=16_000)
        except OSError as exc:
            section = f"<unavailable: {exc}>"
        if not section.startswith("<no "):
            return section
    status, output = runner(
        ["adb", "-s", "emulator-5554", "logcat", "-d", "-v", "brief", "-s", "ByedpiEngine:*"]
    )
    lines = [
        clip_diagnostic_line(redact_diagnostic_line(line.rstrip("\r\n")))
        for line in output.splitlines()
        if line.strip()
    ]
    if status != 0 or not lines:
        detail = " ".join(output.split())[:300]
        return f"<no ByedpiEngine lines captured (exit {status}: {detail})>"
    return bounded_diagnostic_lines(lines, 60, 4_000, "engine-live")


def engine_annotation(engine_section: str) -> str:
    flattened = " | ".join(line.strip() for line in engine_section.splitlines() if line.strip())
    if len(flattened) > 16_000:
        flattened = flattened[:15_997] + "..."
    flattened = flattened.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return f"::error title=Engine lifecycle logcat (E381):: {flattened}"


def collect_report(
    workspace: Path, avd_home: Path, runner: Runner = run_command, engine_live: str | None = None
) -> str:
    logcat_file = workspace / "artifacts" / "instrumentation-logcat.txt"
    if logcat_file.is_file():
        logcat_output = tail(logcat_file, 1000)
        validator_output = validator_logcat_file(logcat_file)
        engine_output = engine_logcat_file(logcat_file)
        exception_output = exception_context_file(logcat_file)
        logcat_section = (
            f"Instrumentation-time logcat tail ({logcat_file}; relevant lines):\n"
            f"{relevant_logcat(logcat_output)}"
        )
    else:
        logcat_command = ["adb", "-s", "emulator-5554", "logcat", "-d", "-t", "1000", "-v", "brief"]
        logcat_status, logcat_output = runner(logcat_command)
        exception_output = exception_context(logcat_output)
        validator_output = validator_logcat(logcat_output)
        engine_output = engine_logcat(logcat_output)
        logcat_section = (
            f"$ {' '.join(logcat_command)} (exit {logcat_status}; relevant tail)\n"
            f"{relevant_logcat(logcat_output)}"
        )

    if engine_live is None:
        engine_live = collect_engine_live(workspace, runner)
    sections = [
        "Emulator boot/test failure diagnostics",
        "Engine lifecycle logcat (E381, targeted live dump):\n" + engine_live,
        "Crash/exception and validator stack-frame context:\n" + exception_output,
        "Engine-specific stage/process evidence:\n" + engine_output,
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
    engine_live = collect_engine_live(workspace)
    report = collect_report(workspace, avd_home, engine_live=engine_live)
    output_path = workspace / "artifacts" / "emulator-boot-failure.txt"
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report + "\n", encoding="utf-8")
    print(report)
    print(github_annotation(report))
    print(engine_annotation(engine_live))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
