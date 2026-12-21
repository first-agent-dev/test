#!/usr/bin/env python3
"""Fetch the pinned Gradle binary from the Gradle GitHub release as an opt-in fallback."""
from __future__ import annotations

import hashlib
import os
from pathlib import Path, PurePosixPath
import shutil
import stat
import subprocess
import sys
import tempfile
import zipfile


def wrapper_distribution(properties: Path) -> tuple[str, str, str]:
    values: dict[str, str] = {}
    for line in properties.read_text(encoding="utf-8").splitlines():
        if not line or line.lstrip().startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        values[key.strip()] = value.strip().replace("\\:", ":")
    url = values.get("distributionUrl", "")
    filename = url.rsplit("/", 1)[-1]
    suffix = "-bin.zip"
    if not filename.startswith("gradle-") or not filename.endswith(suffix):
        raise ValueError(f"unsupported wrapper distribution URL: {url!r}")
    version = filename[len("gradle-") : -len(suffix)]
    checksum = values.get("distributionSha256Sum", "").lower()
    if len(checksum) != 64 or any(char not in "0123456789abcdef" for char in checksum):
        raise ValueError("gradle-wrapper.properties must pin a 64-character distributionSha256Sum")
    return version, checksum, f"https://github.com/gradle/gradle-distributions/releases/download/v{version}/{filename}"


def _extract_verified(archive: Path, destination: Path, version: str) -> Path:
    expected_root = f"gradle-{version}"
    destination.mkdir(parents=True, exist_ok=True)
    root = destination.resolve()
    with zipfile.ZipFile(archive) as bundle:
        for info in bundle.infolist():
            member = PurePosixPath(info.filename)
            if member.is_absolute() or ".." in member.parts:
                raise ValueError(f"unsafe path in verified Gradle archive: {info.filename!r}")
            target = (root / Path(*member.parts)).resolve()
            if target != root and root not in target.parents:
                raise ValueError(f"Gradle archive path escapes extraction root: {info.filename!r}")
            if member.parts[0] != expected_root:
                raise ValueError(f"unexpected top-level path in Gradle archive: {info.filename!r}")
            if info.is_dir():
                target.mkdir(parents=True, exist_ok=True)
                continue
            target.parent.mkdir(parents=True, exist_ok=True)
            with bundle.open(info) as source, target.open("wb") as output:
                shutil.copyfileobj(source, output)
            mode = (info.external_attr >> 16) & 0o777
            target.chmod(mode if mode else 0o644)
    executable = destination / expected_root / "bin" / "gradle"
    if not executable.is_file():
        raise ValueError("verified archive did not contain bin/gradle")
    executable.chmod(executable.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)
    return executable


def provision(properties: Path, cache_root: Path) -> Path:
    version, expected_sha256, url = wrapper_distribution(properties)
    installed = cache_root / f"gradle-{version}" / "bin" / "gradle"
    if installed.is_file() and os.access(installed, os.X_OK):
        return installed
    if shutil.which("curl") is None:
        raise RuntimeError("curl is required for the opt-in GitHub Gradle fallback")

    cache_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=f"gradle-{version}-", dir=cache_root) as temporary:
        staging = Path(temporary)
        archive = staging / f"gradle-{version}-bin.zip"
        result = subprocess.run(
            [
                "curl",
                "--fail",
                "--location",
                "--show-error",
                "--retry",
                "2",
                "--retry-all-errors",
                "--connect-timeout",
                "15",
                "--max-time",
                "900",
                "--output",
                str(archive),
                url,
            ],
            text=True,
            capture_output=True,
            check=False,
        )
        if result.returncode != 0:
            detail = result.stderr.strip() or f"curl exited {result.returncode}"
            raise RuntimeError(f"GitHub release asset download failed from {url}: {detail}")
        checksum = hashlib.sha256()
        with archive.open("rb") as source:
            for chunk in iter(lambda: source.read(1024 * 1024), b""):
                checksum.update(chunk)
        digest = checksum.hexdigest()
        if digest != expected_sha256:
            raise RuntimeError(
                f"Gradle GitHub archive SHA-256 mismatch: expected {expected_sha256}, got {digest}"
            )

        extracted = staging / "unpacked"
        executable = _extract_verified(archive, extracted, version)
        final_directory = cache_root / f"gradle-{version}"
        if final_directory.exists():
            shutil.rmtree(final_directory)
        shutil.move(str(extracted / f"gradle-{version}"), final_directory)
        return final_directory / "bin" / "gradle"


def main() -> int:
    if len(sys.argv) != 2:
        print("usage: gradle_github_fallback.py <gradle-wrapper.properties>", file=sys.stderr)
        return 2
    properties = Path(sys.argv[1])
    gradle_user_home = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    cache = gradle_user_home / "arena-github-distributions"
    try:
        executable = provision(properties, cache)
    except (OSError, ValueError, RuntimeError, zipfile.BadZipFile) as failure:
        print(f"Gradle GitHub fallback unavailable: {failure}", file=sys.stderr)
        return 1
    print(executable)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
