#!/usr/bin/env python3
"""Run a top-level local test/gate command and publish its complete log bundle once.

On hosted CI, this is a transparent pass-through; workflow artifact upload remains the
remote store. On local Windows runs it captures the console, fingerprints source state
before launch, and delegates collection/push/race handling to publish_android_test_logs.
"""
from __future__ import annotations

import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

import publish_android_test_logs as publisher

ROOT = Path(__file__).resolve().parents[2]


def _write_console_chunk(stream, chunk: bytes) -> None:
    stream.write(chunk)
    stream.flush()
    output = getattr(sys.stdout, "buffer", None)
    if output is not None:
        output.write(chunk)
        output.flush()
    else:
        sys.stdout.write(chunk.decode("utf-8", errors="replace"))
        sys.stdout.flush()


def run(command: list[str], root: Path = ROOT) -> int:
    if not command:
        print("No test/gate command was provided", file=sys.stderr)
        return 2

    publish = publisher.should_publish_local_logs()
    started_at = datetime.now(timezone.utc)
    before = publisher.snapshot_log_inputs(root) if publish else {}
    provenance = publisher.snapshot_source_provenance(root) if publish else None
    env = os.environ.copy()
    env["ANDROID_LOG_BUNDLE_MANAGED"] = "1"
    env["GRADLE_AUTO_LOG_PUBLISH"] = "0"

    if not publish:
        return subprocess.call(command, cwd=root, env=env)

    console_path = root / "artifacts" / "test-gate-console" / (
        f"{started_at.strftime('%Y%m%dT%H%M%S%fZ')}-{os.getpid()}.log"
    )
    console_path.parent.mkdir(parents=True, exist_ok=True)
    exit_code = 127
    try:
        with console_path.open("wb") as console:
            try:
                process = subprocess.Popen(
                    command,
                    cwd=root,
                    env=env,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                )
            except OSError as failure:
                message = f"Could not start test/gate command {command!r}: {failure}\n".encode()
                _write_console_chunk(console, message)
            else:
                assert process.stdout is not None
                try:
                    while True:
                        chunk = os.read(process.stdout.fileno(), 64 * 1024)
                        if not chunk:
                            break
                        _write_console_chunk(console, chunk)
                    process.stdout.close()
                    exit_code = process.wait()
                except KeyboardInterrupt:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
                    exit_code = 130
                    _write_console_chunk(console, b"\nInterrupted; publishing the partial test/gate bundle.\n")

        try:
            bundle = publisher.publish_run_logs(
                root=root,
                before=before,
                started_at=started_at,
                test_exit_code=exit_code,
                command=command,
                source_provenance=provenance,
            )
            print(f"Test/gate logs published: {bundle.as_posix()}")
        except (publisher.LogPublicationError, OSError, ValueError) as failure:
            print(f"Test/gate log publication failed: {failure}", file=sys.stderr)
            if exit_code == 0:
                exit_code = 1
        return exit_code
    except OSError as failure:
        print(f"Could not capture test/gate output: {failure}", file=sys.stderr)
        return exit_code if exit_code != 0 else 1


def main() -> int:
    args = sys.argv[1:]
    if args and args[0] == "--":
        args = args[1:]
    return run(args)


if __name__ == "__main__":
    raise SystemExit(main())
