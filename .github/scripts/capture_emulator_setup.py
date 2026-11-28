#!/usr/bin/env python3
"""Capture non-secret AVD setup facts before the emulator process starts."""
from __future__ import annotations

import os
import subprocess
from datetime import datetime, timezone
from pathlib import Path


def command_output(*command: str) -> str:
    try:
        result = subprocess.run(command, check=False, capture_output=True, text=True, timeout=15)
    except (OSError, subprocess.TimeoutExpired) as exc:
        return f"$ {' '.join(command)}\n<unavailable: {exc}>"
    output = (result.stdout + result.stderr).strip()
    return f"$ {' '.join(command)} (exit {result.returncode})\n{output or '<no output>'}"


def main() -> int:
    avd_home = Path(os.environ.get("ANDROID_AVD_HOME", Path.home() / ".android" / "avd"))
    android_home = Path(os.environ.get("ANDROID_HOME", "/usr/local/lib/android/sdk"))
    output_path = Path(os.environ.get("EMULATOR_DIAGNOSTICS_FILE", "artifacts/emulator-startup-diagnostics.txt"))

    sections = [
        "Android emulator pre-launch diagnostics (no credentials or environment dump)",
        f"Captured UTC: {datetime.now(timezone.utc).isoformat()}",
        f"ANDROID_AVD_HOME: {avd_home}",
        f"ANDROID_HOME: {android_home}",
        command_output("df", "-h", str(avd_home)),
        command_output("du", "-sh", str(avd_home)),
        command_output(str(android_home / "emulator" / "emulator"), "-version"),
        command_output("adb", "devices", "-l"),
    ]

    config_files = sorted(avd_home.glob("*.avd/config.ini"))
    if config_files:
        for config_file in config_files:
            try:
                lines = config_file.read_text(encoding="utf-8").splitlines()
            except OSError as exc:
                sections.append(f"AVD config {config_file}: <unavailable: {exc}>")
                continue
            partition = [line for line in lines if line.startswith("disk.dataPartition.size=")]
            sections.extend(
                [
                    f"AVD config: {config_file}",
                    "disk.dataPartition.size entries: " + (", ".join(partition) if partition else "<none>"),
                    "Relevant resource and storage configuration:",
                    *(line for line in lines if line.startswith(("hw.cpu.", "hw.ramSize=", "vm.heapSize=", "disk.", "sdcard."))),
                ]
            )
    else:
        sections.append(f"No AVD config.ini found below {avd_home}")

    report = "\n\n".join(sections) + "\n"
    output_path.parent.mkdir(parents=True, exist_ok=True)
    output_path.write_text(report, encoding="utf-8")
    print(report, end="")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        annotation = " | ".join(line.strip() for line in report.splitlines() if line.strip())
        annotation = annotation.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")
        print(f"::notice title=Android emulator pre-launch diagnostics::{annotation}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
