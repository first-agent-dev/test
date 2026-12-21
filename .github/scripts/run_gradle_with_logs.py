#!/usr/bin/env python3
"""Run a Gradle wrapper command and publish fresh test output on local machines.

The project gradlew scripts delegate here so targeted tests, failed test builds,
and new modules are captured without requiring a suite-specific runner. CI and
higher-level acceptance wrappers opt out because they own their artifact bundle.
"""
from __future__ import annotations

import os
import shutil
import subprocess
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path

import publish_android_test_logs as publisher

ROOT = Path(__file__).resolve().parents[2]


def _looks_like_test_task(command: list[str]) -> bool:
    """Recognize Gradle verification task names, including custom test tasks."""
    task_args = [arg for arg in command if not arg.startswith("-")]
    markers = ("test", "check", "verify", "verification", "instrumentation")
    return any(any(marker in arg.lower() for marker in markers) for arg in task_args)


def _forward_chunk(chunk: bytes) -> None:
    stream = getattr(sys.stdout, "buffer", None)
    if stream is not None:
        stream.write(chunk)
        stream.flush()
    else:
        sys.stdout.write(chunk.decode(errors="replace"))
        sys.stdout.flush()


def run(command: list[str], root: Path = ROOT) -> int:
    if not command:
        print("No Gradle command was provided", file=sys.stderr)
        return 2
    if (
        os.environ.get("GRADLE_AUTO_LOG_PUBLISH", "1").lower() in {"0", "false", "no"}
        or os.environ.get("ANDROID_LOG_BUNDLE_MANAGED", "").lower() in {"1", "true", "yes"}
        or publisher._is_ci()
    ):
        return subprocess.call(command, cwd=root)

    started_at = datetime.now(timezone.utc)
    before = publisher.snapshot_log_inputs(root)
    source_provenance = publisher.snapshot_source_provenance(root)
    try:
        with tempfile.TemporaryFile() as console:
            process = subprocess.Popen(command, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            assert process.stdout is not None
            while True:
                chunk = os.read(process.stdout.fileno(), 64 * 1024)
                if not chunk:
                    break
                console.write(chunk)
                _forward_chunk(chunk)
            process.stdout.close()
            exit_code = process.wait()
            console.flush()
            console.seek(0)
            console_size = os.fstat(console.fileno()).st_size

            failures_only = os.environ.get("GRADLE_AUTO_LOG_FAILURES_ONLY", "").lower() in {
                "1", "true", "yes"
            }
            if failures_only and exit_code == 0:
                print("Gradle succeeded; automatic run-log bundle suppressed (failure-only mode)")
                return exit_code

            changed = publisher._changed_log_inputs(root, before)
            if not changed and not _looks_like_test_task(command):
                return exit_code

            # Reports are the primary evidence. Keep the Gradle console too, especially
            # for compile/setup failures that happen before JUnit can write XML.
            if not changed and not console_size:
                return exit_code
            if console_size:
                stamp = started_at.strftime("%Y%m%dT%H%M%S")
                console_path = root / "artifacts" / "gradle-console" / f"{stamp}-{os.getpid()}.log"
                console_path.parent.mkdir(parents=True, exist_ok=True)
                with console_path.open("wb") as destination:
                    shutil.copyfileobj(console, destination)

        try:
            bundle = publisher.publish_run_logs(
                root=root,
                before=before,
                started_at=started_at,
                test_exit_code=exit_code,
                command=command,
                source_provenance=source_provenance,
            )
            print(f"Gradle test logs published: {bundle.as_posix()}")
        except (publisher.LogPublicationError, OSError, ValueError) as failure:
            print(f"Gradle test log publication failed: {failure}", file=sys.stderr)
            # Preserve a failing Gradle status. If Gradle passed but its required
            # evidence could not be published, make the wrapper command fail closed.
            if exit_code == 0:
                return 1
        return exit_code
    except OSError as failure:
        print(f"Could not run Gradle command: {failure}", file=sys.stderr)
        return 127


def main() -> int:
    args = sys.argv[1:]
    if args and args[0] == "--":
        args = args[1:]
    return run(args)


if __name__ == "__main__":
    raise SystemExit(main())
