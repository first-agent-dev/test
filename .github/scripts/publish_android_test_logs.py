#!/usr/bin/env python3
"""Snapshot a completed local test run and push only its log bundle.

Local Gradle wrappers and higher-level acceptance runners call this after test
cleanup. CI is deliberately excluded: hosted jobs use their normal artifact upload,
and this helper never pushes source changes or force-updates a branch.
"""
from __future__ import annotations

import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path, PurePosixPath
from typing import Mapping

ROOT = Path(__file__).resolve().parents[2]
BUNDLE_ROOT = Path("worklogs/android-dpi-tg-bypass/acceptance/run-logs")
# Discover outputs by their conventional role, not by the current I02 selectors or
# module name. New suites should write under artifacts/, a logs/reports directory,
# or Gradle's standard build/{test-results,reports,outputs/androidTest-results} trees.
TEST_OUTPUT_DIR_NAMES = {
    "artifacts", "log", "logs", "report", "reports",
    "test-output", "test-outputs", "test-report", "test-reports",
    "test-result", "test-results", "androidtest-results", "androidtests",
    "surefire-reports", "failsafe-reports", "junit-reports", "allure-results",
    "allure-report", "playwright-report", "cypress", "connected_android_test_additional_output",
}
LOG_SUFFIXES = {
    ".log", ".txt", ".xml", ".json", ".html", ".pb", ".png",
    ".trace", ".out", ".csv", ".trx", ".junit", ".jsonl", ".ndjson", ".sarif", ".yaml",
}
WALK_EXCLUDED_DIRS = {
    ".git", ".gradle", ".idea", ".venv", ".arena", ".cache",
    "node_modules", "__pycache__", "unselected files", ".next", ".nuxt",
    ".svelte-kit", ".turbo", ".nox", ".tox", ".pytest_cache",
    ".mypy_cache", ".ruff_cache",
}
# The full I02 gate includes raw logcat plus per-phase mutation diagnostics.
# Keep the combined publish below the workspace's 128 MiB patchset ceiling.
MAX_FILE_BYTES = 64 * 1024 * 1024
MAX_BUNDLE_BYTES = 100 * 1024 * 1024

_URL_QUERY = re.compile(r"(?P<url>https?://[^\s\"'<>?#]+)\?[^\s\"'<>#]*", re.IGNORECASE)
_HEADER_SECRET = re.compile(
    r"(?im)^(\s*(?:authorization|proxy-authorization|cookie|set-cookie)\s*:\s*).+$"
)
_KEY_VALUE_SECRET = re.compile(
    r"(?i)(\b[\w.-]*(?:bearer|api[_-]?key|access[_-]?token|refresh[_-]?token|token|password|passwd|secret|credential)[\w.-]*\b)"
    r"([\"']?\s*[:=]\s*)([\"']?)([^\s,;\"']+)(\3)"
)


class LogPublicationError(RuntimeError):
    """A run bundle could not be committed/pushed safely."""


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _is_test_output_file(path: Path, root: Path) -> bool:
    """Recognize common suite output conventions without knowing suite/selector names."""
    try:
        relative = path.relative_to(root)
    except ValueError:
        return False
    parts = tuple(part.lower() for part in relative.parts)
    bundle_parts = tuple(part.lower() for part in BUNDLE_ROOT.parts)
    if parts[:len(bundle_parts)] == bundle_parts:
        return False

    # Dedicated artifact/log/report directories may contain new formats or HTML
    # support assets, so collect every regular file in those output trees.
    if any(part in TEST_OUTPUT_DIR_NAMES for part in parts[:-1]):
        return True

    # Also catch conventional log/report/result filenames outside a named output dir.
    name = path.name.lower()
    suffix = path.suffix.lower()
    return suffix == ".log" or (
        suffix in LOG_SUFFIXES
        and any(
            token in name
            for token in ("log", "report", "result", "test-output", "test_result", "junit", "pytest", "surefire", "allure")
        )
    )


def _raise_walk_error(error: OSError) -> None:
    """Do not silently publish a partial inventory when an output directory is unreadable."""
    raise error


def _iter_test_output_files(root: Path):
    """Walk the checkout for fresh output files, excluding VCS and dependency caches."""
    root = root.resolve()
    for directory, child_dirs, filenames in os.walk(
        root, topdown=True, onerror=_raise_walk_error, followlinks=False,
    ):
        current = Path(directory)
        child_dirs[:] = [
            name for name in child_dirs
            if name.lower() not in WALK_EXCLUDED_DIRS
            and not (current / name).is_symlink()
        ]
        for filename in filenames:
            path = current / filename
            if path.is_symlink():
                continue
            if _is_test_output_file(path, root):
                yield path


def snapshot_log_inputs(root: Path = ROOT) -> dict[str, tuple[int, int, str]]:
    """Hash candidate suite outputs before a run so stale reports are not relabeled."""
    root = root.resolve()
    snapshot: dict[str, tuple[int, int, str]] = {}
    for path in _iter_test_output_files(root):
        try:
            stat = path.stat()
            relative = path.relative_to(root).as_posix()
            snapshot[relative] = (stat.st_size, stat.st_mtime_ns, _sha256(path))
        except OSError:
            # Output directories may be concurrently cleaned by Gradle. The later
            # collector records any artifact that remains readable after the run.
            continue
    return snapshot


def _changed_log_inputs(
    root: Path,
    before: Mapping[str, tuple[int, int, str]],
) -> list[Path]:
    root = root.resolve()
    changed: list[Path] = []
    for path in _iter_test_output_files(root):
        relative = path.relative_to(root).as_posix()
        try:
            stat = path.stat()
            current = (stat.st_size, stat.st_mtime_ns, _sha256(path))
        except OSError:
            # Carry unreadable candidates into the collector so it records an omission
            # and refuses to push a partial bundle instead of silently losing this log.
            changed.append(path)
            continue
        if before.get(relative) != current:
            changed.append(path)
    return sorted(changed, key=lambda item: item.relative_to(root).as_posix().lower())


def _sanitize_bytes(path: Path, payload: bytes) -> bytes:
    # Sanitize newly introduced text formats too (for example .trace or .out).
    # Preserve arbitrary binary artifacts; known textual formats retain replacement
    # decoding so one malformed byte cannot bypass publication or redaction.
    known_text_suffixes = {
        ".log", ".txt", ".xml", ".json", ".html", ".csv",
        ".trace", ".out", ".trx", ".junit", ".jsonl", ".ndjson", ".sarif", ".yaml",
    }
    known_text = path.suffix.lower() in known_text_suffixes
    if not known_text:
        if b"\x00" in payload:
            return payload
        try:
            text = payload.decode("utf-8")
        except UnicodeDecodeError:
            return payload
    else:
        text = payload.decode("utf-8", errors="replace")
    text = _HEADER_SECRET.sub(r"\1[REDACTED]", text)
    text = _KEY_VALUE_SECRET.sub(r"\1\2\3[REDACTED]\5", text)
    text = _URL_QUERY.sub(r"\g<url>?[REDACTED]", text)
    return text.encode("utf-8")


def _sanitize_command(command: list[str] | None) -> list[str]:
    """Redact inline and separate secret-valued CLI arguments in run metadata."""
    arguments = list(command if command is not None else sys.argv)
    safe: list[str] = []
    redact_next = False
    secret_option = re.compile(
        r"(?i)^--?[\w.-]*(?:token|password|passwd|secret|credential|api[_-]?key)$"
    )
    for argument in arguments:
        if redact_next:
            safe.append("[REDACTED]")
            redact_next = False
            continue
        text = _sanitize_bytes(Path("command.txt"), argument.encode("utf-8", errors="replace")).decode("utf-8")
        safe.append(text)
        if secret_option.fullmatch(argument):
            redact_next = True
    return safe


def _git(root: Path, *args: str, check: bool = True) -> subprocess.CompletedProcess[str]:
    try:
        result = subprocess.run(
            ["git", *args],
            cwd=root,
            capture_output=True,
            text=True,
            errors="replace",
            check=False,
        )
    except OSError as exc:
        raise LogPublicationError(f"Could not run git {' '.join(args)}: {exc}") from exc
    if check and result.returncode != 0:
        detail = result.stderr.strip() or result.stdout.strip() or f"exit {result.returncode}"
        raise LogPublicationError(f"git {' '.join(args)} failed: {detail}")
    return result


def snapshot_source_provenance(root: Path = ROOT) -> dict[str, object]:
    """Fingerprint the source tree at run start, including tracked edits and untracked inputs."""
    root = root.resolve()
    commit_result = _git(root, "rev-parse", "HEAD", check=False)
    branch_result = _git(root, "rev-parse", "--abbrev-ref", "HEAD", check=False)
    if commit_result.returncode != 0 or branch_result.returncode != 0:
        # Lightweight harnesses and source archives may not carry .git metadata.
        # Preserve the run instead of failing before execution; production Git
        # checkouts still record the full commit/diff/untracked-input provenance.
        unavailable: dict[str, object] = {
            "captured_at_utc": datetime.now(timezone.utc).isoformat(),
            "source_commit": "unknown",
            "source_branch": os.environ.get("GITHUB_REF_NAME", "unknown"),
            "source_tree_clean": None,
            "tracked_diff_sha256": None,
            "untracked_inputs": [],
            "source_provenance_status": "git metadata unavailable",
        }
        unavailable["source_tree_fingerprint_sha256"] = hashlib.sha256(
            json.dumps(unavailable, sort_keys=True, separators=(",", ":")).encode("utf-8")
        ).hexdigest()
        return unavailable
    commit = commit_result.stdout.strip()
    branch = branch_result.stdout.strip()
    try:
        tracked = subprocess.run(
            ["git", "diff", "--binary", "HEAD", "--"],
            cwd=root,
            capture_output=True,
            check=False,
        )
        untracked = subprocess.run(
            ["git", "ls-files", "--others", "--exclude-standard", "-z"],
            cwd=root,
            capture_output=True,
            check=False,
        )
    except OSError as exc:
        raise LogPublicationError(f"Could not fingerprint source worktree: {exc}") from exc
    if tracked.returncode != 0 or untracked.returncode != 0:
        detail = (tracked.stderr + untracked.stderr).decode("utf-8", errors="replace").strip()
        raise LogPublicationError(f"Could not fingerprint source worktree: {detail or 'git query failed'}")

    untracked_inputs: list[dict[str, object]] = []
    for raw_path in untracked.stdout.split(b"\0"):
        if not raw_path:
            continue
        relative = os.fsdecode(raw_path)
        path = root / relative
        if _is_test_output_file(path, root):
            continue
        if path.is_symlink():
            untracked_inputs.append({
                "path": Path(relative).as_posix(),
                "kind": "symlink",
                "target_sha256": hashlib.sha256(os.fsencode(os.readlink(path))).hexdigest(),
            })
            continue
        if not path.is_file():
            continue
        untracked_inputs.append({
            "path": Path(relative).as_posix(),
            "kind": "file",
            "size_bytes": path.stat().st_size,
            "sha256": _sha256(path),
        })
    untracked_inputs.sort(key=lambda item: str(item["path"]))
    tracked_digest = hashlib.sha256(tracked.stdout).hexdigest()
    source_tree_clean = not tracked.stdout and not untracked_inputs
    fingerprint_payload = json.dumps(
        {
            "source_commit": commit,
            "tracked_diff_sha256": tracked_digest,
            "untracked_inputs": untracked_inputs,
        },
        ensure_ascii=False,
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    return {
        "captured_at_utc": datetime.now(timezone.utc).isoformat(),
        "source_commit": commit,
        "source_branch": branch,
        "source_tree_clean": source_tree_clean,
        "tracked_diff_sha256": tracked_digest,
        "untracked_inputs": untracked_inputs,
        "source_tree_fingerprint_sha256": hashlib.sha256(fingerprint_payload).hexdigest(),
    }


def _git_blob(root: Path, path: str, revision: str = "HEAD") -> bytes:
    """Read committed blob bytes without text decoding or platform newline conversion."""
    try:
        result = subprocess.run(
            ["git", "cat-file", "blob", f"{revision}:{path}"],
            cwd=root,
            capture_output=True,
            check=False,
        )
    except OSError as exc:
        raise LogPublicationError(f"Could not read committed log blob {path}: {exc}") from exc
    if result.returncode != 0:
        detail = result.stderr.decode("utf-8", errors="replace").strip() or f"exit {result.returncode}"
        raise LogPublicationError(f"Could not read committed log blob {path}: {detail}")
    return result.stdout


def _is_ci() -> bool:
    return os.environ.get("GITHUB_ACTIONS", "").lower() == "true" or os.environ.get("CI", "").lower() == "true"


def should_publish_local_logs(*, platform_name: str | None = None, disabled: bool = False) -> bool:
    """Top-level local runs on any host publish; CI and nested gates use their owning bundle."""
    managed = os.environ.get("ANDROID_LOG_BUNDLE_MANAGED", "").lower() in {"1", "true", "yes"}
    opted_out = os.environ.get("GRADLE_AUTO_LOG_PUBLISH", "1").lower() in {"0", "false", "no"}
    return not _is_ci() and not disabled and not managed and not opted_out


def run_under_local_log_bundle(command: list[str], *, root: Path = ROOT) -> int | None:
    """Re-exec a standalone gate under the shared publisher on local non-CI hosts."""
    if not should_publish_local_logs():
        return None
    wrapper = root / ".github" / "scripts" / "run_test_with_logs.py"
    return subprocess.call(
        [sys.executable, str(wrapper), "--", *command],
        cwd=root,
    )


def _verify_bundle_inventory(root: Path, bundle_relative: Path) -> set[str]:
    """Fail closed unless every manifest-listed output exists in the on-disk bundle."""
    bundle = root / bundle_relative
    manifest_path = bundle / "run-manifest.json"
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise LogPublicationError(f"Could not validate run bundle manifest: {exc}") from exc
    if not isinstance(manifest, dict):
        raise LogPublicationError("Run bundle manifest root must be a JSON object")
    entries = manifest.get("files")
    if not isinstance(entries, list):
        raise LogPublicationError("Run bundle manifest has no valid files list")

    expected = {"run-manifest.json"}
    for entry in entries:
        if not isinstance(entry, dict):
            raise LogPublicationError("Run bundle manifest contains an invalid file entry")
        relative = entry.get("path")
        if not isinstance(relative, str) or "\\" in relative:
            raise LogPublicationError(f"Run bundle contains an unsafe manifest path: {relative!r}")
        pure_path = PurePosixPath(relative)
        if pure_path.is_absolute() or not pure_path.parts or any(part in {"", ".", ".."} for part in pure_path.parts):
            raise LogPublicationError(f"Run bundle contains an unsafe manifest path: {relative!r}")
        if relative in expected:
            raise LogPublicationError(f"Duplicate or reserved path in run manifest: {relative}")
        expected.add(relative)
        file_path = bundle.joinpath(*pure_path.parts)
        if file_path.is_symlink() or not file_path.is_file():
            raise LogPublicationError(f"Manifest-listed output is missing from bundle: {relative}")
        try:
            size = int(entry["size_bytes"])
            digest = str(entry["sha256"])
        except (KeyError, TypeError, ValueError) as exc:
            raise LogPublicationError(f"Invalid size/hash in run manifest for {relative}") from exc
        if file_path.stat().st_size != size or _sha256(file_path) != digest:
            raise LogPublicationError(f"Manifest size/hash mismatch for bundled output: {relative}")

    actual = {
        path.relative_to(bundle).as_posix()
        for path in bundle.rglob("*")
        if path.is_file() and not path.is_symlink()
    }
    if actual != expected:
        missing = sorted(expected - actual)
        unexpected = sorted(actual - expected)
        raise LogPublicationError(
            f"Run bundle inventory differs from manifest; missing={missing}, unexpected={unexpected}"
        )
    return {f"{bundle_relative.as_posix()}/{relative}" for relative in expected}


def _verify_committed_bundle(root: Path, bundle_relative: Path, revision: str = "HEAD") -> None:
    expected_paths = _verify_bundle_inventory(root, bundle_relative)
    bundle_arg = bundle_relative.as_posix()
    actual_paths = set(_git(
        root,
        "ls-tree", "-r", "--name-only", revision, "--", bundle_arg,
    ).stdout.splitlines())
    if actual_paths != expected_paths:
        raise LogPublicationError(
            "Committed log tree does not match the run manifest; "
            f"missing={sorted(expected_paths - actual_paths)}, unexpected={sorted(actual_paths - expected_paths)}"
        )

    bundle = root / bundle_relative
    manifest_bytes = (bundle / "run-manifest.json").read_bytes()
    manifest = json.loads(manifest_bytes.decode("utf-8"))
    entries = {entry["path"]: entry for entry in manifest["files"]}
    for committed_path in sorted(expected_paths):
        relative = committed_path.removeprefix(bundle_arg + "/")
        committed_bytes = _git_blob(root, committed_path, revision)
        if relative == "run-manifest.json":
            expected_size = len(manifest_bytes)
            expected_hash = hashlib.sha256(manifest_bytes).hexdigest()
        else:
            entry = entries[relative]
            expected_size = int(entry["size_bytes"])
            expected_hash = str(entry["sha256"])
        actual_hash = hashlib.sha256(committed_bytes).hexdigest()
        if len(committed_bytes) != expected_size or actual_hash != expected_hash:
            raise LogPublicationError(
                f"Committed log blob differs from manifest (possible Git EOL/filter conversion): {relative}"
            )


def _git_with_index(root: Path, index_path: Path, *args: str) -> str:
    """Run Git against a private index, preserving the user's staged and unstaged changes."""
    environment = os.environ.copy()
    environment["GIT_INDEX_FILE"] = str(index_path)
    try:
        result = subprocess.run(
            ["git", *args], cwd=root, env=environment,
            capture_output=True, text=True, errors="replace", check=False,
        )
    except OSError as exc:
        raise LogPublicationError(f"Could not run isolated-index git {' '.join(args)}: {exc}") from exc
    if result.returncode != 0:
        detail = result.stderr.strip() or result.stdout.strip() or f"exit {result.returncode}"
        raise LogPublicationError(f"Isolated-index git {' '.join(args)} failed: {detail}")
    return result.stdout.strip()


def _publish_bundle_commit(root: Path, bundle_relative: Path, message: str) -> None:
    """Create and push a log-only commit based on remote HEAD without moving local refs."""
    branch = _git(root, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    if branch in {"", "HEAD"}:
        raise LogPublicationError(f"Detached HEAD; run bundle remains at {bundle_relative.as_posix()}")
    if _git(root, "remote", "get-url", "origin", check=False).returncode != 0:
        raise LogPublicationError(f"No origin remote; run bundle remains at {bundle_relative.as_posix()}")

    bundle_arg = bundle_relative.as_posix()
    expected_paths = _verify_bundle_inventory(root, bundle_relative)
    remote_ref = f"refs/remotes/origin/{branch}"
    for _attempt in range(3):
        fetch = _git(root, "fetch", "--no-tags", "origin", f"refs/heads/{branch}:{remote_ref}", check=False)
        if fetch.returncode != 0:
            detail = fetch.stderr.strip() or fetch.stdout.strip() or f"exit {fetch.returncode}"
            raise LogPublicationError(
                f"Could not fetch origin/{branch}; run bundle remains at {bundle_arg}: {detail}"
            )
        remote_head = _git(root, "rev-parse", remote_ref).stdout.strip()
        existing = set(_git(
            root, "ls-tree", "-r", "--name-only", remote_head, "--", bundle_arg,
        ).stdout.splitlines())
        if existing == expected_paths:
            try:
                _verify_committed_bundle(root, bundle_relative, remote_head)
            except LogPublicationError:
                # An older partial commit may use the same bundle path. Rebuild
                # the complete bundle below; inventory checks prevent extra paths.
                pass
            else:
                return

        with tempfile.TemporaryDirectory(prefix="android-log-index-") as temporary:
            index_path = Path(temporary) / "index"
            _git_with_index(root, index_path, "read-tree", remote_head)
            _git_with_index(
                root, index_path, "-c", "core.longpaths=true", "add", "-f", "--", bundle_arg,
            )
            indexed = set(_git_with_index(root, index_path, "ls-files", "--cached", "--", bundle_arg).splitlines())
            if indexed != expected_paths:
                raise LogPublicationError(
                    "Private Git index does not contain the complete run bundle; "
                    f"missing={sorted(expected_paths - indexed)}, unexpected={sorted(indexed - expected_paths)}"
                )
            tree = _git_with_index(root, index_path, "write-tree")
            commit = _git(
                root,
                "-c", "user.name=Arena Android test log publisher",
                "-c", "user.email=arena-test-logs@users.noreply.github.com",
                "commit-tree", tree, "-p", remote_head, "-m", message,
            ).stdout.strip()
        _verify_committed_bundle(root, bundle_relative, commit)
        try:
            pushed = _git(root, "push", "origin", f"{commit}:refs/heads/{branch}", check=False)
        except LogPublicationError as exc:
            raise LogPublicationError(
                f"Log bundle at {bundle_arg} could not be pushed: {exc}. "
                "The local bundle is preserved; publish this existing bundle without rerunning tests."
            ) from exc
        if pushed.returncode == 0:
            return
        detail = pushed.stderr.strip() or pushed.stdout.strip() or f"exit {pushed.returncode}"
        if any(marker in detail.lower() for marker in ("non-fast-forward", "fetch first", "stale info", "rejected")):
            continue
        raise LogPublicationError(
            f"Log bundle at {bundle_arg} could not be pushed: {detail}. "
            "The local bundle is preserved; publish this existing bundle without rerunning tests."
        )
    raise LogPublicationError(
        f"origin/{branch} kept advancing while publishing {bundle_arg}; "
        "the complete local bundle is preserved for a later publish attempt."
    )


def _try_fast_forward_after_publish(root: Path, bundle_relative: Path) -> str:
    """Track the just-published bundle locally when a clean checkout can fast-forward safely.

    The remote push is authoritative and must not fail because local source edits exist.
    In that case, leave the worktree and index untouched and explain how to sync later.
    """
    branch = _git(root, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    if branch in {"", "HEAD"}:
        return "local checkout remains unchanged (detached HEAD)"
    remote_ref = f"refs/remotes/origin/{branch}"
    fetch = _git(root, "fetch", "--no-tags", "origin", f"refs/heads/{branch}:{remote_ref}", check=False)
    if fetch.returncode != 0:
        detail = fetch.stderr.strip() or fetch.stdout.strip() or f"exit {fetch.returncode}"
        return f"remote push succeeded; local checkout was not synchronized (fetch failed: {detail})"

    remote_head = _git(root, "rev-parse", remote_ref).stdout.strip()
    try:
        _verify_committed_bundle(root, bundle_relative, remote_head)
    except LogPublicationError as exc:
        return f"remote push succeeded; local checkout was not synchronized (remote bundle verification failed: {exc})"

    local_head = _git(root, "rev-parse", "HEAD").stdout.strip()
    if local_head == remote_head:
        return "local branch already matches origin"
    tracked_changes = (
        _git(root, "diff", "--quiet", check=False).returncode != 0
        or _git(root, "diff", "--cached", "--quiet", check=False).returncode != 0
    )
    if tracked_changes:
        return (
            "remote push succeeded; local fast-forward skipped to preserve staged/unstaged source changes. "
            "The bundle remains local and may appear as untracked alongside incoming additions."
        )
    ancestor = _git(root, "merge-base", "--is-ancestor", "HEAD", remote_ref, check=False)
    if ancestor.returncode != 0:
        return "remote push succeeded; local fast-forward skipped because local HEAD is not an ancestor of origin"

    bundle = root / bundle_relative
    bundle_arg = bundle_relative.as_posix()
    tracked_bundle_paths = _git(root, "ls-files", "--cached", "--", bundle_arg).stdout.splitlines()
    backup_dir: Path | None = None
    backup_bundle: Path | None = None
    moved_bundle = False
    try:
        if bundle.exists() and not tracked_bundle_paths:
            # Git refuses a fast-forward if untracked files occupy paths added by
            # the remote commit, even if they are byte-for-byte identical. Move only
            # this verified, wholly-untracked bundle aside. If part of the bundle is
            # already tracked, keep it in place: moving it would hide unchanged tracked
            # files from Git's checkout during a repair/retry.
            backup_dir = Path(tempfile.mkdtemp(prefix=".android-log-sync-", dir=bundle.parent))
            backup_bundle = backup_dir / bundle.name
            shutil.move(str(bundle), str(backup_bundle))
            moved_bundle = True

        merge = _git(root, "merge", "--ff-only", remote_ref, check=False)
        if merge.returncode != 0:
            detail = merge.stderr.strip() or merge.stdout.strip() or f"exit {merge.returncode}"
            if moved_bundle and backup_bundle is not None and backup_bundle.exists() and not bundle.exists():
                shutil.move(str(backup_bundle), str(bundle))
                if backup_dir is not None:
                    shutil.rmtree(backup_dir, ignore_errors=True)
                moved_bundle = False
            return f"remote push succeeded; local fast-forward failed safely: {detail}"

        _verify_committed_bundle(root, bundle_relative, "HEAD")
        if backup_dir is not None:
            shutil.rmtree(backup_dir)
        return "local branch fast-forwarded; published bundle is now tracked"
    except (OSError, LogPublicationError) as exc:
        if moved_bundle and backup_bundle is not None and backup_bundle.exists() and not bundle.exists():
            try:
                shutil.move(str(backup_bundle), str(bundle))
                if backup_dir is not None:
                    shutil.rmtree(backup_dir, ignore_errors=True)
            except OSError as restore_error:
                return (
                    "remote push succeeded, but local sync failed and the original bundle was preserved at "
                    f"{backup_bundle}: {exc}; restore error: {restore_error}"
                )
        elif moved_bundle and backup_bundle is not None and backup_bundle.exists():
            return (
                "remote push succeeded, but local sync failed; the verified source bundle remains at "
                f"{backup_bundle}: {exc}"
            )
        return f"remote push succeeded; local synchronization was skipped safely: {exc}"


def publish_existing_bundle(root: Path, bundle_path: Path) -> Path:
    """Commit/push an already-created local bundle after resolving branch connectivity."""
    root = root.resolve()
    candidate = bundle_path if bundle_path.is_absolute() else root / bundle_path
    candidate = candidate.resolve()
    bundle_root = (root / BUNDLE_ROOT).resolve()
    try:
        relative = candidate.relative_to(bundle_root)
    except ValueError as exc:
        raise LogPublicationError(f"Existing bundle must be under {BUNDLE_ROOT.as_posix()}") from exc
    manifest_path = candidate / "run-manifest.json"
    if not candidate.is_dir() or not manifest_path.is_file():
        raise LogPublicationError(f"Run bundle/manifest not found: {candidate}")
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise LogPublicationError(f"Could not read run manifest: {exc}") from exc
    if isinstance(manifest, dict) and manifest.get("result") == "PASS":
        # E364: the same failure-only contract for re-published bundles (the
        # hosted runner sync path): PASS bundles are never committed/pushed.
        print("Bundle result is PASS; skipping push — log commits are pushed only on failure")
        return BUNDLE_ROOT / relative
    omitted = manifest.get("omitted", []) if isinstance(manifest, dict) else None
    if omitted:
        raise LogPublicationError(
            f"Refusing to push incomplete run bundle ({len(omitted)} omitted files): {candidate}. "
            "Recover the omitted outputs or increase the safe bundle limit before publishing."
        )

    bundle_relative = BUNDLE_ROOT / relative
    _verify_bundle_inventory(root, bundle_relative)
    stamp = candidate.name.split("-", 1)[0]
    source_sha = str(manifest.get("source_commit", "unknown"))[:12]
    message = f"test logs: {stamp} {source_sha} [skip ci]"
    _publish_bundle_commit(root, bundle_relative, message)
    sync_status = _try_fast_forward_after_publish(root, bundle_relative)
    print(f"Log bundle publication: {sync_status}")
    return BUNDLE_ROOT / relative


def publish_run_logs(
    *,
    root: Path = ROOT,
    before: Mapping[str, tuple[int, int, str]],
    started_at: datetime,
    test_exit_code: int,
    command: list[str] | None = None,
    push: bool = True,
    source_provenance: Mapping[str, object] | None = None,
) -> Path:
    """Write one immutable, sanitized run directory and optionally push a log-only commit."""
    root = root.resolve()
    if started_at.tzinfo is None:
        started_at = started_at.replace(tzinfo=timezone.utc)
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    source_state = dict(source_provenance or snapshot_source_provenance(root))
    source_commit = str(source_state.get("source_commit", "unknown"))
    source_sha = source_commit[:12]
    bundle_relative = BUNDLE_ROOT / f"{stamp}-{source_sha}"
    bundle = root / bundle_relative
    # Ensure timestamp collisions never overwrite a previous run.
    suffix = 1
    while bundle.exists():
        bundle_relative = BUNDLE_ROOT / f"{stamp}-{source_sha}-{suffix}"
        bundle = root / bundle_relative
        suffix += 1
    bundle.mkdir(parents=True, exist_ok=False)

    copied: list[dict[str, object]] = []
    omitted: list[dict[str, str]] = []
    total = 0
    for source in _changed_log_inputs(root, before):
        relative = source.relative_to(root)
        try:
            if source.stat().st_size > MAX_FILE_BYTES:
                omitted.append({"path": relative.as_posix(), "reason": f"exceeds {MAX_FILE_BYTES} byte per-file limit"})
                continue
            payload = _sanitize_bytes(source, source.read_bytes())
        except OSError as exc:
            omitted.append({"path": relative.as_posix(), "reason": f"read failed: {exc}"})
            continue
        if len(payload) > MAX_FILE_BYTES:
            omitted.append({"path": relative.as_posix(), "reason": f"exceeds {MAX_FILE_BYTES} byte per-file limit after redaction"})
            continue
        if total + len(payload) > MAX_BUNDLE_BYTES:
            omitted.append({"path": relative.as_posix(), "reason": f"bundle exceeds {MAX_BUNDLE_BYTES} byte limit"})
            continue
        destination = bundle / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(payload)
        total += len(payload)
        copied.append({
            "path": relative.as_posix(),
            "size_bytes": len(payload),
            "sha256": hashlib.sha256(payload).hexdigest(),
        })

    branch = str(source_state.get("source_branch") or _git(root, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip())
    manifest = {
        "format": 1,
        "started_at_utc": started_at.astimezone(timezone.utc).isoformat(),
        "finished_at_utc": datetime.now(timezone.utc).isoformat(),
        "source_commit": source_sha,
        "source_provenance": source_state,
        "branch": branch,
        "result": "PASS" if test_exit_code == 0 else "FAIL_OR_INTERRUPTED",
        "test_exit_code": test_exit_code,
        "command": _sanitize_command(command),
        "platform": platform.platform(),
        "python": platform.python_version(),
        "android_serial": os.environ.get("ANDROID_SERIAL", "emulator-5554"),
        "sanitization": "query strings, common auth headers and token/password/secret key-values redacted",
        "files": copied,
        "omitted": omitted,
    }
    manifest_path = bundle / "run-manifest.json"
    manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    manifest_path.write_bytes(_sanitize_bytes(manifest_path, manifest_bytes))
    _verify_bundle_inventory(root, bundle_relative)

    print(f"Saved Android test run bundle: {bundle_relative.as_posix()} ({len(copied)} files, {total} bytes)")
    if test_exit_code == 0:
        # E364: log-only commits are pushed only on failure — green runs keep the
        # branch untouched so active development never races log publication.
        print("Run passed; keeping the bundle local — log commits are pushed only on failure")
        return bundle_relative
    if omitted:
        paths = ", ".join(item.get("path", "?") for item in omitted)
        if push and not _is_ci():
            raise LogPublicationError(
                f"Refusing to publish incomplete run bundle at {bundle_relative.as_posix()}; "
                f"{len(omitted)} output file(s) were omitted: {paths}. "
                "The complete local manifest is retained; recover outputs or adjust safe limits before publishing."
            )
        print(f"WARNING: run bundle records {len(omitted)} omitted output(s): {paths}", file=sys.stderr)
    if not push:
        return bundle_relative
    if _is_ci():
        print("Skipping branch push in CI; the workflow uploads the shared sanitized bundle")
        return bundle_relative

    # Build atop fetched origin/branch through a private index. Source changes in
    # the checkout remain untouched and are never part of this log-only push.
    branch = _git(root, "rev-parse", "--abbrev-ref", "HEAD").stdout.strip()
    commit_message = f"test logs: {stamp} {source_sha} [skip ci]"
    _publish_bundle_commit(root, bundle_relative, commit_message)
    print(f"Pushed log-only commit to origin/{branch}: {commit_message}")
    print(f"Log bundle publication: {_try_fast_forward_after_publish(root, bundle_relative)}")
    return bundle_relative


def main(argv: list[str] | None = None) -> int:
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--publish-existing", type=Path, help="Commit/push this previously created run bundle")
    parser.add_argument("--test-exit-code", type=int)
    parser.add_argument("--started-at", type=str, help="UTC ISO timestamp captured before the run")
    parser.add_argument("--no-push", action="store_true", help="Create only a local bundle")
    parser.add_argument("--github-output", type=Path, help="Append the resulting bundle path as a GitHub step output")
    args = parser.parse_args(argv)
    try:
        if args.publish_existing is not None:
            bundle = publish_existing_bundle(args.root, args.publish_existing)
        else:
            if args.test_exit_code is None or args.started_at is None:
                parser.error("--test-exit-code and --started-at are required unless --publish-existing is used")
            started = datetime.fromisoformat(args.started_at.replace("Z", "+00:00"))
            bundle = publish_run_logs(
                root=args.root,
                before={},
                started_at=started,
                test_exit_code=args.test_exit_code,
                push=not args.no_push,
            )
        if args.github_output is not None:
            with args.github_output.open("a", encoding="utf-8") as output:
                output.write(f"bundle={bundle.as_posix()}\n")
        print(f"Bundle: {bundle.as_posix()}")
        return 0
    except (LogPublicationError, OSError, ValueError) as exc:
        print(f"ERROR: Android test log publication failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
