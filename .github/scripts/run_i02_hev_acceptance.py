#!/usr/bin/env python3
"""Run the complete local I02 gate and publish one log bundle after all phases."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from typing import Sequence

sys.path.insert(0, str(Path(__file__).resolve().parent))
import publish_android_test_logs

ROOT = Path(__file__).resolve().parents[2]
GATE_SCRIPT = ".github/scripts/run_i02_hev_acceptance.sh"
CONSOLE_LOG = Path("artifacts/full-i02-gate-console.log")


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb", help="Android Debug Bridge executable")
    parser.add_argument("--bash", default=None, help="Bash executable (auto-discovered when omitted)")
    parser.add_argument("--no-publish-logs", action="store_true", help="Disable local Windows log bundle commit/push")
    return parser.parse_args(argv)


def _find_bash(explicit: str | None) -> str | None:
    if explicit:
        return explicit
    located = shutil.which("bash")
    if located:
        return located
    if os.name == "nt":
        git = shutil.which("git")
        if git:
            git_root = Path(git).resolve().parent.parent
            for candidate in (git_root / "bin" / "bash.exe", git_root / "usr" / "bin" / "bash.exe"):
                if candidate.is_file():
                    return str(candidate)
    return None


def _windows_friendly_path(value: str) -> str:
    # Forward slashes are accepted by Win32 CreateProcess and survive Git Bash env passing.
    return value.replace("\\", "/") if os.name == "nt" else value


def _stream_gate(command: list[str], env: dict[str, str]) -> int:
    log_path = ROOT / CONSOLE_LOG
    log_path.parent.mkdir(parents=True, exist_ok=True)
    process: subprocess.Popen[str] | None = None
    with log_path.open("w", encoding="utf-8", errors="replace") as log:
        try:
            process = subprocess.Popen(
                command,
                cwd=ROOT,
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                encoding="utf-8",
                errors="replace",
                bufsize=1,
            )
            assert process.stdout is not None
            with process.stdout:
                for line in process.stdout:
                    sys.stdout.write(line)
                    sys.stdout.flush()
                    log.write(line)
                    log.flush()
            return process.wait()
        except OSError as failure:
            message = f"Could not launch full I02 gate: {failure}\n"
            sys.stderr.write(message)
            log.write(message)
            return 127
        except KeyboardInterrupt:
            if process is not None and process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)
            return 130


def run_full_gate(args: argparse.Namespace) -> int:
    bash = _find_bash(args.bash)
    if not bash:
        print("Bash was not found. Install Git for Windows or pass --bash <path-to-bash.exe>.", file=sys.stderr)
        return 127

    should_publish = publish_android_test_logs.should_publish_local_logs(disabled=args.no_publish_logs)
    before = publish_android_test_logs.snapshot_log_inputs(ROOT) if should_publish else {}
    started_at = datetime.now(timezone.utc)
    env = os.environ.copy()
    env["ANDROID_ADB"] = _windows_friendly_path(args.adb)
    env["GATE_PYTHON"] = _windows_friendly_path(sys.executable)
    command = [bash, GATE_SCRIPT]
    gate_status = _stream_gate(command, env)

    if should_publish:
        try:
            bundle = publish_android_test_logs.publish_run_logs(
                root=ROOT,
                before=before,
                started_at=started_at,
                test_exit_code=gate_status,
                command=[
                    sys.executable,
                    Path(__file__).name,
                    "--adb",
                    args.adb,
                    *( ["--bash", args.bash] if args.bash else [] ),
                    *( ["--no-publish-logs"] if args.no_publish_logs else [] ),
                ],
            )
            manifest = json.loads((ROOT / bundle / "run-manifest.json").read_text(encoding="utf-8"))
            omitted = manifest.get("omitted", [])
            if omitted:
                paths = ", ".join(str(item.get("path", "?")) for item in omitted)
                print(f"Full-gate bundle omitted oversized/unreadable log files: {paths}", file=sys.stderr)
                if gate_status == 0:
                    gate_status = 1
            print(f"Full-gate logs published: {bundle.as_posix()}")
        except (publish_android_test_logs.LogPublicationError, OSError, ValueError) as failure:
            print(f"Full-gate log publication failed: {failure}", file=sys.stderr)
            if gate_status == 0:
                gate_status = 1
    return gate_status


def main(argv: Sequence[str] | None = None) -> int:
    return run_full_gate(parse_args(argv))


if __name__ == "__main__":
    raise SystemExit(main())
