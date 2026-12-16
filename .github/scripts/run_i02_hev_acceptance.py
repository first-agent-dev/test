#!/usr/bin/env python3
"""Run the complete local I02 gate and publish one log bundle after all phases."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from typing import Mapping, Sequence

sys.path.insert(0, str(Path(__file__).resolve().parent))
import publish_android_test_logs

ROOT = Path(__file__).resolve().parents[2]
GATE_SCRIPT = ".github/scripts/run_i02_hev_acceptance.sh"
ARTIFACTS_DIR = Path("artifacts")
CONSOLE_LOG = ARTIFACTS_DIR / "full-i02-gate-console.log"


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb", help="Android Debug Bridge executable")
    parser.add_argument("--sdk", default=None, help="Android SDK root (inferred from --adb or SDK environment variables when omitted)")
    parser.add_argument("--bash", default=None, help="Bash executable (auto-discovered when omitted)")
    parser.add_argument("--no-publish-logs", action="store_true", help="Disable local log bundle commit/push")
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


def _probe(command: list[str], *, timeout: float = 15.0) -> subprocess.CompletedProcess[str] | None:
    try:
        return subprocess.run(command, capture_output=True, text=True, timeout=timeout, check=False)
    except (OSError, subprocess.SubprocessError):
        return None


def _resolve_java(environ: Mapping[str, str]) -> tuple[Path, Path]:
    """Find and execute-probe a Java 17+ runtime; never trust JAVA_HOME or PATH presence alone."""
    executable_name = "java.exe" if os.name == "nt" else "java"
    candidates: list[Path] = []
    java_home = environ.get("JAVA_HOME")
    if java_home:
        candidates.append(Path(java_home).expanduser() / "bin" / executable_name)
    located = shutil.which(executable_name, path=environ.get("PATH"))
    if located:
        candidates.append(Path(located))

    failures: list[str] = []
    seen: set[str] = set()
    for candidate in candidates:
        key = str(candidate).casefold()
        if key in seen:
            continue
        seen.add(key)
        result = _probe([str(candidate), "-version"])
        output = "\n".join((result.stdout, result.stderr)) if result else "not executable"
        match = re.search(r'(?:version\s+"|openjdk\s+)(\d+)(?:[.\\"+\-]|$)', output, re.IGNORECASE)
        if result and result.returncode == 0 and match and int(match.group(1)) >= 17:
            resolved = candidate.resolve()
            resolved_home = resolved.parent.parent
            javac_name = "javac.exe" if os.name == "nt" else "javac"
            javac = resolved_home / "bin" / javac_name
            compiler = _probe([str(javac), "-version"])
            compiler_output = "\n".join((compiler.stdout, compiler.stderr)) if compiler else ""
            compiler_match = re.search(r"javac\s+(\d+)(?:[.\\+\-]|$)", compiler_output, re.IGNORECASE)
            if compiler and compiler.returncode == 0 and compiler_match and int(compiler_match.group(1)) >= 17:
                return resolved, resolved_home
            failures.append(f"{resolved_home}: Java is {match.group(1)} but JDK compiler javac 17+ did not pass its execution probe")
            continue
        version = match.group(1) if match else "unknown"
        failures.append(f"{candidate}: Java {version}; required 17+" if result else f"{candidate}: could not execute")

    details = "; ".join(failures) if failures else "JAVA_HOME and PATH contained no candidate"
    raise ValueError(f"Java/JDK setup error: {details}. Install/select JDK 17+ and set JAVA_HOME.")


def _resolve_adb(args: argparse.Namespace, sdk_root: Path, environ: Mapping[str, str]) -> Path:
    """Select a concrete executable ADB, preferring the selected SDK over PATH aliases."""
    name = "adb.exe" if os.name == "nt" else "adb"
    requested = str(args.adb)
    candidates: list[Path] = []
    if requested in {"adb", "adb.exe"}:
        candidates.append(sdk_root / "platform-tools" / name)
    requested_path = Path(requested).expanduser()
    if requested_path.is_absolute() or requested_path.parent != Path("."):
        candidates.append(requested_path)
    else:
        located = shutil.which(requested, path=environ.get("PATH"))
        if located:
            candidates.append(Path(located))
        if requested not in {"adb", "adb.exe"}:
            candidates.append(sdk_root / "platform-tools" / name)

    failures: list[str] = []
    seen: set[str] = set()
    for candidate in candidates:
        key = str(candidate).casefold()
        if key in seen:
            continue
        seen.add(key)
        result = _probe([str(candidate), "version"])
        if result and result.returncode == 0 and "Android Debug Bridge" in (result.stdout + result.stderr):
            resolved = candidate.resolve()
            if resolved.parent.name.casefold() == "platform-tools" and resolved.parent.parent != sdk_root.resolve():
                raise ValueError(
                    f"ADB/SDK mismatch: {resolved} belongs to {resolved.parent.parent}, "
                    f"but selected SDK is {sdk_root.resolve()}. Select matching --adb and --sdk paths."
                )
            return resolved
        failures.append(f"{candidate}: missing or failed `adb version` probe")
    detail = "; ".join(failures) if failures else "no candidate path"
    raise ValueError(f"ADB setup error: {detail}. Install Android SDK platform-tools or pass --adb <adb executable>.")


def _validate_bash(bash: str) -> str:
    result = _probe([bash, "--version"])
    if not result or result.returncode != 0 or "bash" not in (result.stdout + result.stderr).lower():
        raise ValueError(f"Bash setup error: selected executable did not pass `--version`: {bash}")
    return str(Path(bash).resolve())


def _windows_friendly_path(value: str) -> str:
    # Forward slashes are accepted by Win32 CreateProcess and survive Git Bash env passing.
    return value.replace("\\", "/") if os.name == "nt" else value


def _sdk_root_from_adb(adb: str) -> Path | None:
    """Infer an SDK root only when adb is located in its standard platform-tools directory."""
    resolved = shutil.which(adb) if not Path(adb).is_absolute() else adb
    if not resolved:
        return None
    adb_path = Path(resolved).resolve()
    if adb_path.parent.name.casefold() != "platform-tools":
        return None
    return adb_path.parent.parent


def _resolve_sdk_root(args: argparse.Namespace, environ: Mapping[str, str]) -> Path:
    """Select one existing SDK root and fail before launching a partial acceptance run."""
    requested = args.sdk
    candidate: Path | None
    if requested:
        candidate = Path(requested).expanduser()
        source = "--sdk"
    else:
        candidate = _sdk_root_from_adb(args.adb)
        source = "--adb"
        if candidate is None:
            requested = environ.get("ANDROID_HOME") or environ.get("ANDROID_SDK_ROOT")
            if requested:
                candidate = Path(requested).expanduser()
                source = "ANDROID_HOME/ANDROID_SDK_ROOT"

    if candidate is None or not candidate.is_dir():
        value = str(candidate) if candidate is not None else "<not configured>"
        raise ValueError(
            f"Android SDK root is unavailable ({source}: {value}). Pass --sdk <SDK root>, "
            "or set ANDROID_HOME/ANDROID_SDK_ROOT and rerun."
        )
    return candidate.resolve()


def _gate_environment(
    args: argparse.Namespace,
    environ: Mapping[str, str],
    sdk_root: Path,
    *,
    adb: Path | None = None,
    java_home: Path | None = None,
    python: Path | None = None,
) -> dict[str, str]:
    """Explicitly hand probed tool executables and the same SDK root to all child phases."""
    result = dict(environ)
    sdk = _windows_friendly_path(str(sdk_root))
    result["ANDROID_HOME"] = sdk
    result["ANDROID_SDK_ROOT"] = sdk
    result["ANDROID_ADB"] = _windows_friendly_path(str(adb or args.adb))
    result["GATE_PYTHON"] = _windows_friendly_path(str(python or Path(sys.executable).resolve()))
    if java_home is not None:
        result["JAVA_HOME"] = _windows_friendly_path(str(java_home))
        result["JAVA_EXE"] = _windows_friendly_path(str(java_home / "bin" / ("java.exe" if os.name == "nt" else "java")))
    result["PATH"] = os.pathsep.join(
        [str(sdk_root / "platform-tools"), str(java_home / "bin") if java_home else "", result.get("PATH", "")]
    ).rstrip(os.pathsep)
    # This orchestrator publishes one immutable bundle after the entire gate;
    # suppress per-Gradle wrapper publication from its nested commands.
    result["GRADLE_AUTO_LOG_PUBLISH"] = "0"
    result["ANDROID_LOG_BUNDLE_MANAGED"] = "1"
    return result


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


def _restore_artifacts(backup: Path, existed_before: bool) -> None:
    artifacts = ROOT / ARTIFACTS_DIR
    if artifacts.exists():
        shutil.rmtree(artifacts)
    if existed_before:
        shutil.copytree(backup, artifacts, symlinks=True)


def _preflight_local_toolchain(args: argparse.Namespace, environ: Mapping[str, str]) -> tuple[str, Path, Path, Path, Path]:
    """Resolve/probe every runtime before the shell gate can inspect or mutate a device."""
    python_executable = Path(sys.executable).resolve()
    if "windowsapps" in str(python_executable).casefold() or not _probe([str(python_executable), "-c", "import sys"]):
        raise ValueError("Python setup error: current interpreter is not a working installed executable; use run_i02_hev_acceptance.ps1.")
    bash = _find_bash(args.bash)
    if not bash:
        raise ValueError("Bash setup error: Git Bash was not found. Install Git for Windows or pass --bash <path-to-bash.exe>.")
    bash = _validate_bash(bash)
    sdk_root = _resolve_sdk_root(args, environ)
    adb = _resolve_adb(args, sdk_root, environ)
    _, java_home = _resolve_java(environ)
    return bash, sdk_root, adb, java_home, python_executable


def run_full_gate(args: argparse.Namespace) -> int:
    # Complete read-only toolchain discovery before the shell gate can touch a device.
    try:
        bash, sdk_root, adb, java_home, python_executable = _preflight_local_toolchain(args, os.environ)
    except ValueError as failure:
        print(f"SETUP_ERROR[toolchain]: {failure}", file=sys.stderr)
        return 2

    artifacts = ROOT / ARTIFACTS_DIR
    had_artifacts = artifacts.is_dir()
    gate_status = 127
    cleanup_failed = False
    preserve_generated_artifacts = False
    with tempfile.TemporaryDirectory(prefix="i02-full-gate-artifacts-") as temporary:
        backup = Path(temporary) / "artifacts-before-run"
        try:
            if had_artifacts:
                shutil.copytree(artifacts, backup, symlinks=True)
            should_publish = publish_android_test_logs.should_publish_local_logs(disabled=args.no_publish_logs)
            before = publish_android_test_logs.snapshot_log_inputs(ROOT) if should_publish else {}
            source_provenance = publish_android_test_logs.snapshot_source_provenance(ROOT) if should_publish else None
            started_at = datetime.now(timezone.utc)
            env = _gate_environment(
                args,
                os.environ,
                sdk_root,
                adb=adb,
                java_home=java_home,
                python=python_executable,
            )
            print(f"Android SDK root passed to gate: {env['ANDROID_HOME']}")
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
                            "--sdk",
                            str(sdk_root),
                            "--adb",
                            args.adb,
                            *( ["--bash", args.bash] if args.bash else [] ),
                            *( ["--no-publish-logs"] if args.no_publish_logs else [] ),
                        ],
                        source_provenance=source_provenance,
                    )
                    manifest = json.loads((ROOT / bundle / "run-manifest.json").read_text(encoding="utf-8"))
                    omitted = manifest.get("omitted", [])
                    if omitted:
                        paths = ", ".join(str(item.get("path", "?")) for item in omitted)
                        print(f"Full-gate bundle omitted oversized/unreadable log files: {paths}", file=sys.stderr)
                        gate_status = 1
                    else:
                        print(f"Full-gate logs published: {bundle.as_posix()}")
                except (publish_android_test_logs.LogPublicationError, OSError, ValueError) as failure:
                    print(f"Full-gate log publication failed: {failure}", file=sys.stderr)
                    print("Generated artifacts are preserved under artifacts/ for recovery.", file=sys.stderr)
                    preserve_generated_artifacts = True
                    if gate_status == 0:
                        gate_status = 1
        except OSError as failure:
            print(f"Could not snapshot full-gate artifacts: {failure}", file=sys.stderr)
            gate_status = gate_status or 1
        finally:
            if preserve_generated_artifacts:
                print("Skipping artifacts/ cleanup because log publication did not complete.", file=sys.stderr)
            else:
                try:
                    _restore_artifacts(backup, had_artifacts)
                except OSError as failure:
                    print(f"Could not restore pre-run artifacts directory: {failure}", file=sys.stderr)
                    cleanup_failed = True

    if cleanup_failed and gate_status == 0:
        gate_status = 1
    return gate_status


def main(argv: Sequence[str] | None = None) -> int:
    return run_full_gate(parse_args(argv))


if __name__ == "__main__":
    raise SystemExit(main())
