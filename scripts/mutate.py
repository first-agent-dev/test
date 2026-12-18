#!/usr/bin/env python3
"""Mutation testing with exact restoration and fail-closed crash recovery.

Generic usage:
  python3 scripts/mutate.py --cmd './scripts/test_local.sh --jvm-journal' \
      --expect-failure-regex '(?m)^FAIL ' \
      --mut 'path/to/File.kt|||exact old text|||replacement' [--mut ...]

Built-in preset:
  python3 scripts/mutate.py --preset journal-f4

A mutation is killed only when the test command exits nonzero AND emits the
configured assertion-failure witness. Compile/setup/timeout failures do not
count as kills. Original bytes are journaled under the repository's Git dir;
SIGINT/SIGTERM restore them, and `--restore-pending` recovers after SIGKILL or
machine interruption. The script refuses concurrent mutation runs.
"""
from __future__ import annotations

import argparse
from collections import Counter
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
from typing import Any, Literal

WS = Path(__file__).resolve().parent.parent
JOURNAL = "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetryJournal.kt"
JOURNAL_F4_MUTATIONS = [
    f"{JOURNAL}|||Lane.COALESCED -> scheduler.scheduleCoalesced(PERSIST_COALESCE_WINDOW_MS, persistTask)|||Lane.COALESCED -> scheduler.executePromptly(persistTask)",
    f"{JOURNAL}|||const val PERSIST_COALESCE_WINDOW_MS = 1_000L|||const val PERSIST_COALESCE_WINDOW_MS = 5_000L",
    f"{JOURNAL}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.PROMPT\n                }}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.COALESCED\n                }}",
]
JOURNAL_F4_CMD = "./scripts/test_local.sh --jvm-journal"
JOURNAL_FAILURE_RE = re.compile(r"(?m)^FAIL [^\n]+\n")
JOURNAL_SUMMARY_RE = re.compile(r"(?m)^TOTAL tests=\d+ failed=[1-9]\d* skipped=\d+\s*$")
RECOVERY_DIR_NAME = "arena-mutate-recovery"
LOCK_FILE_NAME = "arena-mutate.lock"


@dataclass(frozen=True)
class Snapshot:
    path: Path
    relative_path: str
    data: bytes
    mode: int


@dataclass(frozen=True)
class Mutation:
    snapshot: Snapshot
    old: str
    new: str


@dataclass(frozen=True)
class CommandResult:
    returncode: int
    stdout: str
    stderr: str
    timed_out: bool = False

    @property
    def output(self) -> str:
        return f"{self.stdout}{self.stderr}"


class MutationInterrupted(Exception):
    def __init__(self, signum: int) -> None:
        super().__init__(f"received signal {signum}")
        self.signum = signum


ACTIVE_PROCESS: subprocess.Popen[str] | None = None


def _normalize_newlines(text: str) -> tuple[str, list[int]]:
    """Normalize newlines and map normalized character offsets to original offsets."""
    normalized: list[str] = []
    offsets = [0]
    index = 0
    while index < len(text):
        char = text[index]
        if char == "\r":
            index += 2 if index + 1 < len(text) and text[index + 1] == "\n" else 1
            normalized.append("\n")
        else:
            index += 1
            normalized.append(char)
        offsets.append(index)
    return "".join(normalized), offsets


def _newline_for_replacement(text: str, start: int, end: int) -> str:
    local = re.findall(r"\r\n|\r|\n", text[start:end])
    available = local or re.findall(r"\r\n|\r|\n", text)
    if not available:
        return "\n"
    return Counter(available).most_common(1)[0][0]


def apply_mutation(snapshot: Snapshot, old: str, new: str) -> bytes:
    """Apply one LF-authored anchor while preserving all untouched source bytes/EOLs."""
    try:
        original = snapshot.data.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValueError(f"mutation target is not UTF-8 text: {snapshot.relative_path}: {exc}") from exc
    normalized, offsets = _normalize_newlines(original)
    normalized_old, _ = _normalize_newlines(old)
    normalized_new, _ = _normalize_newlines(new)
    count = normalized.count(normalized_old)
    if not normalized_old or count != 1:
        raise ValueError(
            f"anchor in {snapshot.relative_path} occurs {count}x (need exactly 1): {old[:80]!r}"
        )
    start = normalized.index(normalized_old)
    end = start + len(normalized_old)
    original_start = offsets[start]
    original_end = offsets[end]
    newline = _newline_for_replacement(original, original_start, original_end)
    replacement = normalized_new.replace("\n", newline)
    mutated = original[:original_start] + replacement + original[original_end:]
    return mutated.encode("utf-8")


def _git_dir() -> Path:
    try:
        result = subprocess.run(
            ["git", "rev-parse", "--absolute-git-dir"],
            cwd=WS,
            capture_output=True,
            text=True,
            check=False,
        )
    except OSError as exc:
        raise RuntimeError(f"could not run git to find the recovery directory: {exc}") from exc
    if result.returncode != 0 or not result.stdout.strip():
        detail = result.stderr.strip() or "not inside a Git worktree"
        raise RuntimeError(f"could not find the Git directory: {detail}")
    return Path(result.stdout.strip()).resolve()


def _is_pid_alive(pid: int) -> bool:
    if pid <= 0:
        return False
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    except OSError:
        return False
    return True


def _read_lock_pid(lock_path: Path) -> int | None:
    try:
        raw = lock_path.read_text(encoding="ascii").strip()
    except (OSError, UnicodeError):
        return None
    try:
        pid = int(raw)
    except ValueError:
        return None
    return pid if pid > 0 else None


def _atomic_write(path: Path, data: bytes, mode: int) -> None:
    """Atomically replace a file, preserving its original permission bits."""
    if not path.parent.is_dir():
        raise OSError(f"parent directory does not exist: {path.parent}")
    descriptor, temporary_name = tempfile.mkstemp(prefix=f".{path.name}.mutate-", dir=path.parent)
    temporary = Path(temporary_name)
    try:
        with os.fdopen(descriptor, "wb") as output:
            output.write(data)
            output.flush()
            os.fsync(output.fileno())
        os.chmod(temporary, mode)
        os.replace(temporary, path)
        try:
            directory_fd = os.open(path.parent, os.O_RDONLY)
        except OSError:
            return
        try:
            os.fsync(directory_fd)
        finally:
            os.close(directory_fd)
    finally:
        try:
            temporary.unlink(missing_ok=True)
        except OSError:
            pass


def _load_backups(recovery_dir: Path) -> list[tuple[Path, bytes, int]]:
    manifest_path = recovery_dir / "manifest.json"
    if not manifest_path.is_file():
        # Mutations are not applied until after the manifest is committed.
        return []
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise RuntimeError(f"cannot read mutation recovery manifest {manifest_path}: {exc}") from exc
    if not isinstance(manifest, dict) or manifest.get("version") != 1 or manifest.get("workspace") != str(WS):
        raise RuntimeError(f"unsupported or mismatched mutation recovery manifest: {manifest_path}")
    entries = manifest.get("files")
    if not isinstance(entries, list) or not entries:
        raise RuntimeError(f"mutation recovery manifest has no file snapshots: {manifest_path}")

    backups: list[tuple[Path, bytes, int]] = []
    for entry in entries:
        if not isinstance(entry, dict):
            raise RuntimeError(f"invalid file entry in mutation recovery manifest: {manifest_path}")
        relative = entry.get("path")
        backup_name = entry.get("backup")
        expected_hash = entry.get("sha256")
        mode = entry.get("mode")
        if (
            not isinstance(relative, str)
            or not relative
            or Path(relative).is_absolute()
            or ".." in Path(relative).parts
            or not isinstance(backup_name, str)
            or Path(backup_name).name != backup_name
            or not isinstance(expected_hash, str)
            or not isinstance(mode, int)
            or mode < 0
        ):
            raise RuntimeError(f"invalid path/hash/mode in mutation recovery manifest: {manifest_path}")
        target = (WS / relative).resolve()
        try:
            target.relative_to(WS.resolve())
        except ValueError as exc:
            raise RuntimeError(f"recovery target escapes the repository: {relative}") from exc
        backup_path = recovery_dir / backup_name
        try:
            data = backup_path.read_bytes()
        except OSError as exc:
            raise RuntimeError(f"missing mutation backup {backup_path}: {exc}") from exc
        if hashlib.sha256(data).hexdigest() != expected_hash:
            raise RuntimeError(f"mutation backup checksum mismatch: {backup_path}")
        backups.append((target, data, stat.S_IMODE(mode)))
    return backups


def _restore_from_disk(recovery_dir: Path) -> bool:
    if not recovery_dir.exists():
        return False
    backups = _load_backups(recovery_dir)
    if not backups:
        shutil.rmtree(recovery_dir)
        return False
    # Validate every backup before touching any target, then restore each atomically.
    for target, data, mode in backups:
        _atomic_write(target, data, mode)
    for target, data, mode in backups:
        if target.read_bytes() != data or stat.S_IMODE(target.stat().st_mode) != mode:
            raise RuntimeError(f"restoration verification failed for {target}")
    return True


def _recover_pending(git_dir: Path, *, explicit: bool) -> int:
    recovery_dir = git_dir / RECOVERY_DIR_NAME
    lock_path = git_dir / LOCK_FILE_NAME
    if not recovery_dir.exists() and not lock_path.exists():
        if explicit:
            print("No pending mutation recovery found.")
        return 0

    pid = _read_lock_pid(lock_path) if lock_path.exists() else None
    if pid is not None and _is_pid_alive(pid):
        print(f"mutation recovery is owned by live process {pid}; refusing concurrent restore", file=sys.stderr)
        return 2
    if lock_path.exists() and pid is None:
        print(
            f"cannot determine owner of mutation lock {lock_path}; inspect it before removing it",
            file=sys.stderr,
        )
        return 2

    try:
        restored = _restore_from_disk(recovery_dir)
        if recovery_dir.exists():
            shutil.rmtree(recovery_dir)
        if lock_path.exists():
            lock_path.unlink()
    except (OSError, RuntimeError) as exc:
        print(f"MUTATION RECOVERY FAILED: {exc}; backup retained for manual recovery", file=sys.stderr)
        return 2

    if restored:
        print("INTERRUPTED MUTATION RESTORED: source bytes and modes match the durable Git-dir backup.")
    else:
        print("Cleared stale mutation setup state; no source file had been changed.")
    if explicit:
        return 0
    print("Re-run the mutation command only after reviewing the restored worktree.", file=sys.stderr)
    return 2


class RecoverySession:
    def __init__(self, snapshots: list[Snapshot], git_dir: Path) -> None:
        self.snapshots = snapshots
        self.recovery_dir = git_dir / RECOVERY_DIR_NAME
        self.lock_path = git_dir / LOCK_FILE_NAME
        self.pid = os.getpid()
        self.entered = False

    def __enter__(self) -> RecoverySession:
        try:
            descriptor = os.open(self.lock_path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError as exc:
            raise RuntimeError(f"mutation lock already exists: {self.lock_path}; inspect/recover it first") from exc
        try:
            os.write(descriptor, f"{self.pid}\n".encode("ascii"))
            os.fsync(descriptor)
        except OSError:
            self.lock_path.unlink(missing_ok=True)
            raise
        finally:
            os.close(descriptor)

        try:
            self.recovery_dir.mkdir(mode=0o700)
            entries: list[dict[str, Any]] = []
            for index, snapshot in enumerate(self.snapshots):
                backup_name = f"{index:04d}.bin"
                backup_path = self.recovery_dir / backup_name
                with backup_path.open("xb") as backup:
                    backup.write(snapshot.data)
                    backup.flush()
                    os.fsync(backup.fileno())
                entries.append({
                    "path": snapshot.relative_path,
                    "backup": backup_name,
                    "mode": snapshot.mode,
                    "sha256": hashlib.sha256(snapshot.data).hexdigest(),
                })
            manifest = {
                "version": 1,
                "workspace": str(WS),
                "files": entries,
            }
            manifest_bytes = (json.dumps(manifest, ensure_ascii=False, sort_keys=True) + "\n").encode("utf-8")
            _atomic_write(self.recovery_dir / "manifest.json", manifest_bytes, 0o600)
            self.entered = True
            return self
        except BaseException:
            shutil.rmtree(self.recovery_dir, ignore_errors=True)
            self.lock_path.unlink(missing_ok=True)
            raise

    def restore(self) -> None:
        restored = _restore_from_disk(self.recovery_dir)
        if not restored:
            raise RuntimeError("durable mutation backup disappeared before restoration")

    def close(self) -> None:
        self.restore()
        shutil.rmtree(self.recovery_dir)
        self.lock_path.unlink(missing_ok=True)
        self.entered = False

    def __exit__(self, exc_type: object, exc: object, traceback: object) -> Literal[False]:
        if self.entered:
            self.close()
        return False


def _prepare_mutations(requested: list[str]) -> tuple[list[Mutation], list[Snapshot]]:
    snapshots_by_path: dict[Path, Snapshot] = {}
    mutations: list[Mutation] = []
    for raw_mutation in requested:
        parts = raw_mutation.split("|||", 2)
        if len(parts) != 3:
            raise ValueError(f"bad --mut (need PATH|||OLD|||NEW): {raw_mutation[:80]}")
        path, old, new = parts
        if not old:
            raise ValueError(f"mutation anchor must not be empty: {path}")
        supplied_path = Path(path)
        target = (supplied_path if supplied_path.is_absolute() else WS / supplied_path).resolve()
        try:
            relative = target.relative_to(WS.resolve())
        except ValueError as exc:
            raise ValueError(f"mutation target must be inside the repository: {path}") from exc
        if not target.is_file():
            raise ValueError(f"mutation target not found: {path}")
        tracked = subprocess.run(
            ["git", "ls-files", "--error-unmatch", "--", relative.as_posix()],
            cwd=WS,
            capture_output=True,
            text=True,
            check=False,
        )
        if tracked.returncode != 0:
            raise ValueError(
                f"mutation target is NOT git-tracked: {path} — durable mutation recovery requires a tracked file"
            )
        snapshot = snapshots_by_path.get(target)
        if snapshot is None:
            try:
                data = target.read_bytes()
            except OSError as exc:
                raise ValueError(f"cannot read mutation target {path}: {exc}") from exc
            try:
                decoded = data.decode("utf-8")
            except UnicodeDecodeError as exc:
                raise ValueError(f"mutation target is not UTF-8 text: {path}: {exc}") from exc
            normalized, _ = _normalize_newlines(decoded)
            normalized_old, _ = _normalize_newlines(old)
            count = normalized.count(normalized_old)
            if count != 1:
                raise ValueError(
                    f"anchor in {path} occurs {count}x (need exactly 1): {old[:80]!r}"
                )
            snapshot = Snapshot(target, relative.as_posix(), data, stat.S_IMODE(target.stat().st_mode))
            snapshots_by_path[target] = snapshot
        else:
            normalized, _ = _normalize_newlines(snapshot.data.decode("utf-8"))
            normalized_old, _ = _normalize_newlines(old)
            count = normalized.count(normalized_old)
            if count != 1:
                raise ValueError(
                    f"anchor in {path} occurs {count}x (need exactly 1): {old[:80]!r}"
                )
        mutations.append(Mutation(snapshot, old, new))
    return mutations, list(snapshots_by_path.values())


def _terminate_active_process(process: subprocess.Popen[str]) -> None:
    if process.poll() is not None:
        return
    if os.name == "posix":
        try:
            os.killpg(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
        try:
            process.communicate(timeout=2)
            return
        except subprocess.TimeoutExpired:
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
    else:
        process.kill()
    try:
        process.communicate(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        process.communicate()


def run_cmd(cmd: str, timeout_seconds: float) -> CommandResult:
    """Run one test command with a bounded lifetime and terminate its process group on timeout."""
    global ACTIVE_PROCESS
    env = os.environ.copy()
    env["MUTATE_RUNNER_PID"] = str(os.getpid())
    try:
        process = subprocess.Popen(
            cmd,
            shell=True,
            cwd=WS,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            errors="replace",
            start_new_session=(os.name == "posix"),
        )
    except OSError as exc:
        return CommandResult(127, "", f"could not start test command: {exc}\n")

    ACTIVE_PROCESS = process
    try:
        try:
            stdout, stderr = process.communicate(timeout=timeout_seconds)
            return CommandResult(process.returncode or 0, stdout, stderr)
        except subprocess.TimeoutExpired:
            _terminate_active_process(process)
            stdout, stderr = process.communicate()
            return CommandResult(124, stdout, stderr + f"\ncommand timed out after {timeout_seconds:g}s\n", True)
    finally:
        if process.poll() is None:
            _terminate_active_process(process)
        ACTIVE_PROCESS = None


def _show_command_result(result: CommandResult) -> None:
    if result.stdout:
        sys.stdout.write(result.stdout)
        if not result.stdout.endswith("\n"):
            sys.stdout.write("\n")
    if result.stderr:
        sys.stderr.write(result.stderr)
        if not result.stderr.endswith("\n"):
            sys.stderr.write("\n")


def _is_journal_assertion_failure(result: CommandResult) -> bool:
    return (
        not result.timed_out
        and result.returncode != 0
        and JOURNAL_FAILURE_RE.search(result.output) is not None
        and JOURNAL_SUMMARY_RE.search(result.output) is not None
    )


def _run_mutations(
    cmd: str,
    mutations: list[Mutation],
    snapshots: list[Snapshot],
    timeout_seconds: float,
    expected_failure: re.Pattern[str] | None,
    *,
    journal_preset: bool,
    git_dir: Path,
) -> int:
    try:
        session = RecoverySession(snapshots, git_dir)
    except OSError as exc:
        print(f"cannot initialize mutation recovery: {exc}", file=sys.stderr)
        return 2
    try:
        with session:
            baseline = run_cmd(cmd, timeout_seconds)
            _show_command_result(baseline)
            if baseline.returncode != 0 or baseline.timed_out:
                print("BASELINE RED/INCOMPLETE: tests must complete green before mutation.", file=sys.stderr)
                return 1
            print("baseline GREEN")

            survivors: list[int] = []
            invalid: list[int] = []
            for index, mutation in enumerate(mutations, 1):
                mutated_bytes = apply_mutation(mutation.snapshot, mutation.old, mutation.new)
                _atomic_write(mutation.snapshot.path, mutated_bytes, mutation.snapshot.mode)
                result = run_cmd(cmd, timeout_seconds)
                _show_command_result(result)
                # Restore immediately, before classifying output or trying another mutant.
                session.restore()
                if result.returncode == 0 and not result.timed_out:
                    survivors.append(index)
                    print(f"M{index}: SURVIVED (tests stayed green — weak test)")
                    continue
                killed = (
                    _is_journal_assertion_failure(result)
                    if journal_preset
                    else result.returncode != 0
                    and not result.timed_out
                    and expected_failure is not None
                    and expected_failure.search(result.output) is not None
                )
                if killed:
                    print(f"M{index}: KILLED by the expected assertion-failure witness")
                else:
                    invalid.append(index)
                    print(
                        f"M{index}: INVALID RED (nonzero/timeout without the expected test-failure witness); "
                        "this does not count as a mutation kill",
                        file=sys.stderr,
                    )

            # A final baseline run verifies restored sources still pass. Check bytes again
            # because a custom test command must not rewrite its own mutation target.
            restored_baseline = run_cmd(cmd, timeout_seconds)
            _show_command_result(restored_baseline)
            changed_after_final = [
                snapshot.relative_path
                for snapshot in snapshots
                if not snapshot.path.is_file() or snapshot.path.read_bytes() != snapshot.data
            ]
            if changed_after_final:
                session.restore()
                print(
                    f"RESTORE FAILED: final test command changed source file(s): {changed_after_final}",
                    file=sys.stderr,
                )
                return 1
            if restored_baseline.returncode != 0 or restored_baseline.timed_out:
                print("RESTORE FAILED: tests red/incomplete after source restoration", file=sys.stderr)
                return 1
            print("RESTORE GREEN")
            if invalid:
                print(f"INCOMPLETE: invalid mutation run(s): {invalid}", file=sys.stderr)
                return 1
            return 1 if survivors else 0
    except MutationInterrupted as exc:
        print(f"Mutation interrupted by signal {exc.signum}; restoring durable source snapshots.", file=sys.stderr)
        return 128 + exc.signum
    except (OSError, RuntimeError, ValueError) as exc:
        print(f"MUTATION FAILED: {exc}", file=sys.stderr)
        return 1
    return 1


def _handle_signal(signum: int, _frame: object) -> None:
    raise MutationInterrupted(signum)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Mutation test a green test command or a built-in preset.")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--preset", choices=("journal-f4",), help="run the built-in F4 journal mutation set")
    mode.add_argument("--cmd", help="shell command that runs the tests (custom mutation mode)")
    parser.add_argument("--mut", action="append", metavar="PATH|||OLD|||NEW",
                        help="exact mutation (repeatable; required with --cmd)")
    parser.add_argument("--expect-failure-regex",
                        help="custom mode: regex that must identify a real test assertion failure")
    parser.add_argument("--timeout-seconds", type=float, default=600,
                        help="per-test-command timeout (default: 600 seconds)")
    parser.add_argument("--restore-pending", action="store_true",
                        help="restore an interrupted mutation from the durable Git-dir backup and exit")
    args = parser.parse_args(argv)

    if args.restore_pending:
        if args.preset or args.cmd or args.mut or args.expect_failure_regex:
            parser.error("--restore-pending cannot be combined with a mutation command")
        try:
            return _recover_pending(_git_dir(), explicit=True)
        except RuntimeError as exc:
            print(f"MUTATION RECOVERY FAILED: {exc}", file=sys.stderr)
            return 2

    if args.preset is None and args.cmd is None:
        parser.error("choose --preset or --cmd")
    if args.timeout_seconds <= 0:
        parser.error("--timeout-seconds must be positive")

    if args.preset:
        if args.mut or args.expect_failure_regex:
            parser.error("--mut/--expect-failure-regex cannot be combined with --preset")
        cmd = JOURNAL_F4_CMD
        requested_mutations = JOURNAL_F4_MUTATIONS
        expected_failure = None
        journal_preset = True
    else:
        if not args.mut:
            parser.error("custom mutation mode requires at least one --mut")
        if not args.expect_failure_regex:
            parser.error("custom mode requires --expect-failure-regex so infrastructure failures cannot count as kills")
        try:
            expected_failure = re.compile(args.expect_failure_regex)
        except re.error as exc:
            parser.error(f"invalid --expect-failure-regex: {exc}")
        cmd = args.cmd
        requested_mutations = args.mut
        journal_preset = False

    try:
        git_dir = _git_dir()
    except RuntimeError as exc:
        print(f"MUTATION PREFLIGHT FAILED: {exc}", file=sys.stderr)
        return 2

    # Recover before checking anchors: the previous process may have left one of
    # those exact anchors replaced by a mutant.
    if (git_dir / RECOVERY_DIR_NAME).exists() or (git_dir / LOCK_FILE_NAME).exists():
        return _recover_pending(git_dir, explicit=False)

    try:
        mutations, snapshots = _prepare_mutations(requested_mutations)
    except (OSError, ValueError) as exc:
        print(f"MUTATION PREFLIGHT FAILED: {exc}", file=sys.stderr)
        return 2

    prior_handlers: dict[signal.Signals, Any] = {}
    for signum in (signal.SIGINT, signal.SIGTERM):
        prior_handlers[signum] = signal.getsignal(signum)
        signal.signal(signum, _handle_signal)
    try:
        return _run_mutations(
            cmd,
            mutations,
            snapshots,
            args.timeout_seconds,
            expected_failure,
            journal_preset=journal_preset,
            git_dir=git_dir,
        )
    finally:
        for signum, handler in prior_handlers.items():
            signal.signal(signum, handler)


if __name__ == "__main__":
    sys.exit(main())
