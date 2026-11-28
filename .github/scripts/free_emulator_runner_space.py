#!/usr/bin/env python3
"""Reclaim unused hosted-runner toolchains and require safe free space before QEMU."""
from __future__ import annotations

import os
import subprocess
from pathlib import Path
from typing import Callable, Sequence

MIN_FREE_KB = 9_000_000
DEFAULT_CLEANUP_PATHS = (Path("/usr/share/dotnet"), Path("/opt/ghc"))
Runner = Callable[[list[str]], tuple[int, str]]


def run_command(command: list[str]) -> tuple[int, str]:
    try:
        result = subprocess.run(command, check=False, capture_output=True, text=True, timeout=300)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return 127, str(exc)
    return result.returncode, (result.stdout + result.stderr).strip()


def available_kb(df_output: str) -> int:
    rows = [line.split() for line in df_output.splitlines() if line.strip()]
    if len(rows) < 2 or len(rows[1]) < 4:
        raise ValueError(f"Could not parse `df -Pk /` output: {df_output}")
    return int(rows[1][3])


def free_runner_space(
    cleanup_paths: Sequence[Path] = DEFAULT_CLEANUP_PATHS,
    runner: Runner = run_command,
) -> tuple[int, str]:
    sections = ["Android emulator runner disk-capacity cleanup"]
    before_status, before_df = runner(["df", "-Pk", "/"])
    sections.append(f"$ df -Pk / before cleanup (exit {before_status})\n{before_df or '<no output>'}")
    if before_status != 0:
        return before_status, "\n\n".join(sections)

    for path in cleanup_paths:
        if not path.exists():
            sections.append(f"Unused toolchain absent; skipped: {path}")
            continue
        if path.is_symlink():
            return 1, "\n\n".join(sections + [f"Refusing to delete symlink cleanup target: {path}"])
        size_status, size_output = runner(["du", "-sk", str(path)])
        sections.append(f"$ du -sk {path} (exit {size_status})\n{size_output or '<no output>'}")
        if size_status != 0:
            return size_status, "\n\n".join(sections)
        remove_command = ["sudo", "rm", "-rf", "--", str(path)]
        remove_status, remove_output = runner(remove_command)
        sections.append(f"$ {' '.join(remove_command)} (exit {remove_status})\n{remove_output or '<no output>'}")
        if remove_status != 0:
            return remove_status, "\n\n".join(sections)

    clean_status, clean_output = runner(["sudo", "apt-get", "clean"])
    sections.append(f"$ sudo apt-get clean (exit {clean_status})\n{clean_output or '<no output>'}")
    if clean_status != 0:
        return clean_status, "\n\n".join(sections)

    after_status, after_df = runner(["df", "-Pk", "/"])
    sections.append(f"$ df -Pk / after cleanup (exit {after_status})\n{after_df or '<no output>'}")
    if after_status != 0:
        return after_status, "\n\n".join(sections)
    free_kb = available_kb(after_df)
    sections.append(f"Available after cleanup: {free_kb} KiB ({free_kb / 1000:.0f} MB); required minimum: {MIN_FREE_KB} KiB")
    if free_kb < MIN_FREE_KB:
        return 1, "\n\n".join(sections)
    return 0, "\n\n".join(sections)


def github_annotation(level: str, report: str) -> str:
    flattened = " | ".join(line.strip() for line in report.splitlines() if line.strip())
    if len(flattened) > 5000:
        flattened = flattened[:4997] + "..."
    flattened = flattened.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return f"::{level} title=Android emulator runner disk capacity::{flattened}"


def main() -> int:
    status, report = free_runner_space()
    output_path = Path(os.environ.get("EMULATOR_DISK_DIAGNOSTICS_FILE", "artifacts/runner-disk-diagnostics.txt"))
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report + "\n", encoding="utf-8")
    print(report)
    print(github_annotation("notice" if status == 0 else "error", report))
    return 0 if status == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
