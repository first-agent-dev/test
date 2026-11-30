#!/usr/bin/env python3
"""Fail-closed ADB target selection and exact Android package-state helpers."""
from __future__ import annotations

import argparse
import re
import subprocess
from pathlib import Path
from typing import Sequence


_PACKAGE_RE = re.compile(r"^[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+$")


class TargetStateError(RuntimeError):
    """The ADB target or package state could not be established safely."""


def require_only_online_device(adb: Sequence[str], serial: str, timeout: int = 30) -> None:
    """Require Gradle's connected-test target set to be the selected single device."""
    try:
        result = subprocess.run(
            [*adb, "devices", "-l"],
            capture_output=True,
            text=True,
            check=False,
            timeout=timeout,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise TargetStateError(f"Could not query ADB devices: {exc}") from exc
    if result.returncode != 0:
        raise TargetStateError(
            f"adb devices -l failed with exit={result.returncode}: "
            f"{result.stderr.strip() or result.stdout.strip() or '<empty>'}"
        )

    lines = result.stdout.splitlines()
    if not lines or lines[0].strip() != "List of devices attached":
        raise TargetStateError("adb devices -l returned an unexpected device-list header")
    online: list[str] = []
    for line in lines[1:]:
        fields = line.split()
        if not fields:
            continue
        if len(fields) < 2:
            raise TargetStateError(f"Malformed adb devices -l record: {line!r}")
        if fields[1] == "device":
            online.append(fields[0])
    if online != [serial]:
        raise TargetStateError(
            f"Gradle connected tests require exactly the selected online device {serial!r}; "
            f"found online devices: {online!r}"
        )


def query_installed_package(
    adb: Sequence[str], serial: str, package: str, timeout: int = 30, cwd: Path | None = None
) -> bool:
    """Return exact package presence; malformed output and command failures are errors."""
    if not _PACKAGE_RE.fullmatch(package):
        raise TargetStateError(f"Invalid Android package name: {package!r}")
    if not serial or serial.strip() != serial:
        raise TargetStateError(f"Invalid Android serial: {serial!r}")
    try:
        result = subprocess.run(
            [*adb, "-s", serial, "shell", "pm", "list", "packages", package],
            cwd=cwd,
            capture_output=True,
            text=True,
            check=False,
            timeout=timeout,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise TargetStateError(f"Package Manager query failed for {package}: {exc}") from exc
    if result.returncode != 0:
        detail = " ".join(part.strip() for part in (getattr(result, "stdout", ""), getattr(result, "stderr", "")) if part.strip())
        raise TargetStateError(
            f"Package Manager query failed for {package}: exit={result.returncode}, "
            f"output={detail or '<empty>'}"
        )

    installed = False
    for raw_line in result.stdout.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if not line.startswith("package:"):
            raise TargetStateError(f"Malformed package-list output for {package}: {line!r}")
        listed_package = line[len("package:"):]
        if not _PACKAGE_RE.fullmatch(listed_package):
            raise TargetStateError(f"Malformed package-list entry for {package}: {line!r}")
        installed |= listed_package == package
    return installed


def clear_package_if_installed(
    adb: Sequence[str], serial: str, package: str, timeout: int = 60, cwd: Path | None = None
) -> bool:
    """Clear only an installed exact package; return False for a clean absent package."""
    if not query_installed_package(adb, serial, package, cwd=cwd):
        print(f"PASS Android target state: {package} absent on {serial}; pm clear skipped")
        return False
    try:
        result = subprocess.run(
            [*adb, "-s", serial, "shell", "pm", "clear", package],
            cwd=cwd,
            capture_output=True,
            text=True,
            check=False,
            timeout=timeout,
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        raise TargetStateError(f"pm clear failed for installed package {package}: {exc}") from exc
    if result.returncode != 0 or result.stdout.strip() != "Success":
        detail = " ".join(part.strip() for part in (getattr(result, "stdout", ""), getattr(result, "stderr", "")) if part.strip())
        raise TargetStateError(
            f"pm clear failed for installed package {package}: exit={result.returncode}, "
            f"output={detail or '<empty>'}"
        )
    print(f"PASS Android target state: cleared exact package {package} on {serial}")
    return True


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb", help="ADB executable")
    parser.add_argument("--serial", default="emulator-5554", help="selected ADB serial")
    parser.add_argument(
        "--require-only-online-device",
        action="store_true",
        help="fail unless the selected serial is the sole online ADB device",
    )
    args = parser.parse_args(argv)
    try:
        # This helper is an explicit preflight entrypoint: target selection is never optional.
        require_only_online_device([args.adb], args.serial)
        print(f"PASS Android target preflight: only online device is {args.serial}")
    except TargetStateError as exc:
        print(f"::error title=Android target-device preflight::{exc}")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
