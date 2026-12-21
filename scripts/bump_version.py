#!/usr/bin/env python3
"""Bump the app version in app/build.gradle.kts (QoL replacement for hand-rolled sed).

Usage:
    python3 scripts/bump_version.py --version-name 0.6.1-rc-4          # versionCode +1
    python3 scripts/bump_version.py --version-name 0.6.1 --version-code 12
    python3 scripts/bump_version.py --version-name 0.6.1-rc-4 --dry-run

Rules (release contract in .github/workflows/android-release.yml):
  - the git tag must equal `v<versionName>` (the workflow rejects a mismatch), so the
    script prints the suggested tag for the release step;
  - versionCode must strictly increase (Android upgrade contract).
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

DEFAULT_FILE = Path("app/build.gradle.kts")
VERSION_NAME_RE = re.compile(r"^\d+\.\d+\.\d+(?:-[A-Za-z0-9][A-Za-z0-9.\-]*)?$")


def read_versions(text: str) -> tuple[int, str]:
    code_match = re.search(r'^\s*versionCode\s*=\s*(\d+)\s*$', text, re.MULTILINE)
    name_match = re.search(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', text, re.MULTILINE)
    if not code_match or not name_match:
        raise ValueError("could not locate versionCode/versionName lines in the build file")
    return int(code_match.group(1)), name_match.group(1)


def apply_versions(text: str, version_code: int, version_name: str) -> str:
    text = re.sub(
        r'^(\s*versionCode\s*=\s*)\d+(\s*)$',
        lambda m: f"{m.group(1)}{version_code}{m.group(2)}",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    text = re.sub(
        r'^(\s*versionName\s*=\s*")[^"]+(")\s*$',
        lambda m: f"{m.group(1)}{version_name}{m.group(2)}",
        text,
        count=1,
        flags=re.MULTILINE,
    )
    return text


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--version-name", required=True, help="new versionName, e.g. 0.6.1-rc-4")
    parser.add_argument("--version-code", type=int, default=None, help="new versionCode (default: old + 1)")
    parser.add_argument("--file", type=Path, default=DEFAULT_FILE, help="build file to edit (tests override)")
    parser.add_argument("--dry-run", action="store_true", help="print the change without writing")
    args = parser.parse_args(argv)

    if not VERSION_NAME_RE.match(args.version_name):
        print(f"ERROR: versionName {args.version_name!r} does not match X.Y.Z[-suffix]", file=sys.stderr)
        return 2

    text = args.file.read_text(encoding="utf-8")
    old_code, old_name = read_versions(text)
    new_code = args.version_code if args.version_code is not None else old_code + 1
    if new_code <= old_code:
        print(
            f"ERROR: versionCode must strictly increase (old={old_code}, new={new_code})",
            file=sys.stderr,
        )
        return 2

    updated = apply_versions(text, new_code, args.version_name)
    print(f"{args.file}: versionCode {old_code} -> {new_code}, versionName {old_name} -> {args.version_name}")
    print(f"suggested release tag: v{args.version_name}")
    if args.dry_run:
        print("dry-run: file not written")
        return 0
    args.file.write_text(updated, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
