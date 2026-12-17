#!/usr/bin/env python3
"""Publish sanitized, failed Android CI log bundles to the checked-out branch.

The owning CI jobs continue uploading artifacts. A separate write-scoped job uses
this script after a failed run to mirror only verified failed bundles into the
repo's append-only run-logs directory. PRs, open-PR branches, and unavailable pushes
retain the existing workflow-artifact fallback.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import sys
from pathlib import Path, PurePosixPath
from typing import Any

import publish_android_test_logs as publisher

MAX_MANIFEST_BYTES = 4 * 1024 * 1024


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _read_manifest(bundle: Path) -> tuple[bytes, dict[str, Any]]:
    if bundle.is_symlink() or not bundle.is_dir():
        raise publisher.LogPublicationError(f"Invalid downloaded bundle directory: {bundle}")
    manifest_path = bundle / "run-manifest.json"
    if manifest_path.is_symlink() or not manifest_path.is_file():
        raise publisher.LogPublicationError(f"Run bundle manifest not found: {manifest_path}")
    if manifest_path.stat().st_size > MAX_MANIFEST_BYTES:
        raise publisher.LogPublicationError(f"Run manifest is too large: {manifest_path}")
    try:
        payload = manifest_path.read_bytes()
        raw: Any = json.loads(payload)
    except (OSError, json.JSONDecodeError) as exc:
        raise publisher.LogPublicationError(f"Could not read run manifest {manifest_path}: {exc}") from exc
    if not isinstance(raw, dict):
        raise publisher.LogPublicationError(f"Run manifest root must be an object: {manifest_path}")
    return payload, raw


def _failed_bundle(manifest: dict[str, Any], bundle: Path) -> bool:
    result = manifest.get("result")
    if result == "PASS":
        print(f"Skipping successful bundle: {bundle}")
        return False
    if result != "FAIL_OR_INTERRUPTED":
        raise publisher.LogPublicationError(f"Unexpected result {result!r} in {bundle}/run-manifest.json")
    exit_code = manifest.get("test_exit_code")
    if isinstance(exit_code, bool) or not isinstance(exit_code, int) or exit_code == 0:
        raise publisher.LogPublicationError(f"Failure bundle has an invalid test_exit_code: {bundle}")
    return True


def _safe_relative_path(raw_path: Any, *, bundle: Path) -> PurePosixPath:
    if not isinstance(raw_path, str) or "\\" in raw_path:
        raise publisher.LogPublicationError(f"Unsafe file path in {bundle}/run-manifest.json: {raw_path!r}")
    relative = PurePosixPath(raw_path)
    if (
        relative.is_absolute()
        or not relative.parts
        or relative.as_posix() != raw_path
        or any(part in {"", ".", ".."} for part in relative.parts)
    ):
        raise publisher.LogPublicationError(f"Unsafe file path in {bundle}/run-manifest.json: {raw_path!r}")
    return relative


def _copy_failure_bundle(
    *,
    root: Path,
    source_bundle: Path,
    manifest_payload: bytes,
    manifest: dict[str, Any],
    run_id: str,
    attempt: str,
    index: int,
) -> Path:
    omitted = manifest.get("omitted", [])
    if not isinstance(omitted, list):
        raise publisher.LogPublicationError(f"Invalid omitted-file list in {source_bundle}/run-manifest.json")
    if omitted:
        raise publisher.LogPublicationError(
            f"Refusing incomplete CI bundle ({len(omitted)} omitted files): {source_bundle}"
        )

    entries = manifest.get("files")
    if not isinstance(entries, list):
        raise publisher.LogPublicationError(f"Invalid files list in {source_bundle}/run-manifest.json")

    source_root = source_bundle.resolve(strict=True)
    copy_plan: list[tuple[Path, PurePosixPath, int]] = []
    seen: set[str] = set()
    total_bytes = 0
    for entry in entries:
        if not isinstance(entry, dict):
            raise publisher.LogPublicationError(f"Invalid file entry in {source_bundle}/run-manifest.json")
        relative = _safe_relative_path(entry.get("path"), bundle=source_bundle)
        relative_name = relative.as_posix()
        if relative_name == "run-manifest.json" or relative_name in seen:
            raise publisher.LogPublicationError(f"Duplicate or reserved bundle path: {relative_name}")
        seen.add(relative_name)
        size = entry.get("size_bytes")
        digest = entry.get("sha256")
        if isinstance(size, bool) or not isinstance(size, int) or size < 0:
            raise publisher.LogPublicationError(f"Invalid size for CI bundle file: {relative_name}")
        if size > publisher.MAX_FILE_BYTES:
            raise publisher.LogPublicationError(f"CI bundle file exceeds the per-file limit: {relative_name}")
        if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
            raise publisher.LogPublicationError(f"Invalid SHA-256 for CI bundle file: {relative_name}")
        total_bytes += size
        if total_bytes > publisher.MAX_BUNDLE_BYTES:
            raise publisher.LogPublicationError("CI log bundle exceeds the safe aggregate size limit")

        source_file = source_bundle.joinpath(*relative.parts)
        if source_file.is_symlink() or not source_file.is_file():
            raise publisher.LogPublicationError(f"Manifest-listed CI output is missing or unsafe: {relative_name}")
        try:
            resolved_file = source_file.resolve(strict=True)
            resolved_file.relative_to(source_root)
        except (OSError, ValueError) as exc:
            raise publisher.LogPublicationError(f"CI output escapes its downloaded bundle: {relative_name}") from exc
        if source_file.stat().st_size != size or _sha256(source_file) != digest:
            raise publisher.LogPublicationError(f"CI output does not match its manifest: {relative_name}")
        copy_plan.append((source_file, relative, size))

    source_sha = str(manifest.get("source_commit", "unknown"))
    if not re.fullmatch(r"[0-9a-fA-F]{7,40}", source_sha):
        source_sha = "unknown"
    bundle_name = f"ci{run_id}-attempt-{attempt}-{index:02d}-{source_sha[:12].lower()}"
    destination_relative = publisher.BUNDLE_ROOT / bundle_name
    destination = root / destination_relative
    collision = 1
    while destination.exists():
        destination_relative = publisher.BUNDLE_ROOT / f"{bundle_name}-{collision}"
        destination = root / destination_relative
        collision += 1
    destination.mkdir(parents=True, exist_ok=False)
    try:
        for source_file, relative, _size in copy_plan:
            target = destination.joinpath(*relative.parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source_file, target)
        (destination / "run-manifest.json").write_bytes(manifest_payload)
        publisher._verify_bundle_inventory(root, destination_relative)
    except (OSError, publisher.LogPublicationError):
        shutil.rmtree(destination, ignore_errors=True)
        raise
    return destination


def _discover_bundles(artifact_root: Path) -> list[Path]:
    root = artifact_root.resolve(strict=True)
    if not root.is_dir():
        raise publisher.LogPublicationError(f"Downloaded artifact directory not found: {root}")
    found: list[Path] = []
    for directory, child_dirs, filenames in os.walk(root, topdown=True, followlinks=False):
        current = Path(directory)
        child_dirs[:] = [name for name in child_dirs if not (current / name).is_symlink()]
        if "run-manifest.json" in filenames:
            manifest = current / "run-manifest.json"
            if not manifest.is_symlink() and manifest.is_file():
                found.append(current)
    return sorted(found, key=lambda item: item.as_posix().lower())


def _append_step_summary(markdown: str) -> None:
    """Expose durable bundle locations outside the downloadable job-log archive."""
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if not summary_path:
        return
    try:
        with Path(summary_path).open("a", encoding="utf-8") as summary:
            summary.write(markdown)
    except OSError as exc:
        print(f"::warning title=Android failure log summary::Could not update job summary: {exc}")


def publish_failure_bundles(
    *,
    root: Path,
    source_bundles: list[Path],
    run_id: str,
    attempt: str,
) -> list[Path]:
    """Copy and push every failed bundle, leaving successful job bundles uncommitted."""
    if not re.fullmatch(r"[0-9]+", run_id) or not re.fullmatch(r"[0-9]+", attempt):
        raise publisher.LogPublicationError("GitHub run ID and attempt must be decimal numbers")
    root = root.resolve()
    seen_manifests: set[str] = set()
    published: list[Path] = []
    failure_index = 0
    for source_bundle in source_bundles:
        manifest_payload, manifest = _read_manifest(source_bundle)
        manifest_digest = hashlib.sha256(manifest_payload).hexdigest()
        if manifest_digest in seen_manifests:
            print(f"Skipping duplicate CI log bundle: {source_bundle}")
            continue
        seen_manifests.add(manifest_digest)
        if not _failed_bundle(manifest, source_bundle):
            continue
        failure_index += 1
        destination = _copy_failure_bundle(
            root=root,
            source_bundle=source_bundle,
            manifest_payload=manifest_payload,
            manifest=manifest,
            run_id=run_id,
            attempt=attempt,
            index=failure_index,
        )
        relative = destination.relative_to(root)
        publisher.publish_existing_bundle(root, destination)
        published.append(relative)
        print(f"Published failed CI log bundle: {relative.as_posix()}")
    if published:
        summary = [
            "## Repository copies of Android CI failure logs\n\n",
            f"Published {len(published)} failed bundle(s) for run `{run_id}` (attempt `{attempt}`):\n\n",
            *(f"- `{path.as_posix()}`\n" for path in published),
            "\nEach bundle contains sanitized outputs and `run-manifest.json`.\n",
        ]
        _append_step_summary("".join(summary))
    else:
        print("No failed bundle manifests found; no log commit was pushed.")
        _append_step_summary(
            f"## Repository copies of Android CI failure logs\n\n"
            f"No failed bundles were available for run `{run_id}` (attempt `{attempt}`); "
            "no repository log commit was pushed.\n"
        )
    return published


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    source_group = parser.add_mutually_exclusive_group(required=True)
    source_group.add_argument("--artifact-root", type=Path, help="Root directory containing downloaded GitHub artifacts")
    source_group.add_argument("--bundle", type=Path, help="One existing run bundle to retry publication for")
    parser.add_argument("--run-id", required=True, help="GitHub Actions run ID")
    parser.add_argument("--attempt", default="1", help="GitHub Actions run attempt")
    parser.add_argument("--root", type=Path, default=publisher.ROOT, help="Checked-out repository branch to update")
    args = parser.parse_args(argv)
    try:
        if args.artifact_root is not None:
            sources = _discover_bundles(args.artifact_root)
            if not sources:
                message = (
                    f"No run-manifest.json files found under `{args.artifact_root}`; "
                    "no repository log commit was pushed."
                )
                print(message)
                _append_step_summary(
                    f"## Repository copies of Android CI failure logs\n\n{message}\n"
                )
                return 0
        elif args.bundle is not None:
            sources = [args.bundle]
        else:
            parser.error("Either --artifact-root or --bundle is required")
        publish_failure_bundles(
            root=args.root,
            source_bundles=sources,
            run_id=args.run_id,
            attempt=args.attempt,
        )
    except (publisher.LogPublicationError, OSError, ValueError) as exc:
        print(f"ERROR: CI failure log publication failed: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
