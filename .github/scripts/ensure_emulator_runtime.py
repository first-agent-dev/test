#!/usr/bin/env python3
"""Install and verify emulator shared libraries, exposing failures via Checks annotations."""
from __future__ import annotations

import os
import subprocess
from pathlib import Path
from typing import Callable

Runner = Callable[[list[str]], tuple[int, str]]


def run_command(command: list[str]) -> tuple[int, str]:
    try:
        result = subprocess.run(command, check=False, capture_output=True, text=True, timeout=300)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return 127, str(exc)
    return result.returncode, (result.stdout + result.stderr).strip()


def libpulse_entries(listing: str) -> str:
    matches = [line for line in listing.splitlines() if "libpulse.so.0" in line]
    return "\n".join(matches) or "<libpulse.so.0 not registered>"


def collect_diagnostics(android_home: Path, runner: Runner = run_command) -> tuple[int, str]:
    sections = ["Emulator shared-library setup diagnostics"]
    status, listing = runner(["ldconfig", "-p"])
    sections.append(f"$ ldconfig -p (exit {status}); matching libpulse entry\n{libpulse_entries(listing)}")

    if status != 0:
        return status, "\n\n".join(sections)

    if "libpulse.so.0" not in listing:
        update_status, update_output = runner(["sudo", "apt-get", "update"])
        sections.append(f"$ sudo apt-get update (exit {update_status})\n{update_output or '<no output>'}")
        if update_status != 0:
            return update_status, "\n\n".join(sections)

        installed = False
        for package in ("libpulse0", "libpulse0t64"):
            install_command = ["sudo", "apt-get", "install", "-y", package]
            install_status, install_output = runner(install_command)
            sections.append(f"$ {' '.join(install_command)} (exit {install_status})\n{install_output or '<no output>'}")
            if install_status == 0:
                installed = True
                break
        if not installed:
            return 1, "\n\n".join(sections)

        status, listing = runner(["ldconfig", "-p"])
        sections.append(f"$ ldconfig -p after install (exit {status}); matching libpulse entry\n{libpulse_entries(listing)}")
        if status != 0 or "libpulse.so.0" not in listing:
            return 1, "\n\n".join(sections)

    emulator = android_home / "emulator" / "emulator"
    version_status, version_output = runner([str(emulator), "-version"])
    sections.append(f"$ {emulator} -version (exit {version_status})\n{version_output or '<no output>'}")
    if version_status != 0:
        qemu = android_home / "emulator" / "qemu" / "linux-x86_64" / "qemu-system-x86_64"
        ldd_status, ldd_output = runner(["ldd", str(qemu)])
        sections.append(f"$ ldd {qemu} (exit {ldd_status})\n{ldd_output or '<no output>'}")
        return version_status, "\n\n".join(sections)

    return 0, "\n\n".join(sections)


def github_annotation(level: str, report: str) -> str:
    flattened = " | ".join(line.strip() for line in report.splitlines() if line.strip())
    if len(flattened) > 5000:
        flattened = flattened[:4997] + "..."
    flattened = flattened.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
    return f"::{level} title=Android emulator runtime dependencies::{flattened}"


def main() -> int:
    android_home = Path(os.environ.get("ANDROID_HOME", "/usr/local/lib/android/sdk"))
    output_path = Path(os.environ.get("EMULATOR_RUNTIME_DIAGNOSTICS_FILE", "artifacts/emulator-runtime-diagnostics.txt"))
    status, report = collect_diagnostics(android_home)
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report + "\n", encoding="utf-8")
    print(report)
    print(github_annotation("notice" if status == 0 else "error", report))
    return 0 if status == 0 else status


if __name__ == "__main__":
    raise SystemExit(main())
