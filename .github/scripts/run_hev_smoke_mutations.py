#!/usr/bin/env python3
"""Run exact Android HEV-smoke producer and JNI-edge mutation checks."""
from __future__ import annotations

import argparse
import shutil
import signal
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from typing import Sequence

ROOT = Path(__file__).resolve().parents[2]
CMAKE_FILE = Path("app/src/main/cpp/CMakeLists.txt")
JNI_FILE = Path("app/src/main/cpp/hev_jni.c")
RESULTS_DIR = Path("app/build/outputs/androidTest-results/connected")
ARTIFACT_DIR = Path("artifacts/hev-smoke-mutations")
SELECTOR_CLASS = "dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest"
SELECTOR_METHOD = "hevNativeBridgeLoadsPinnedRevisionAndExposesStats"
SELECTOR = f"{SELECTOR_CLASS}#{SELECTOR_METHOD}"
CMAKE_PRODUCER_LINE = "add_subdirectory(hev)"
JNI_STATS_CALL = "hev_socks5_tunnel_stats(&tx_packets, &tx_bytes, &rx_packets, &rx_bytes);"


class MutationVerificationError(RuntimeError):
    """A mutation did not produce its expected collected Android test result."""


def _replace_once(path: Path, original: bytes, old: bytes, new: bytes) -> None:
    if original.count(old) != 1:
        raise MutationVerificationError(
            f"Expected exactly one mutation anchor in {path}, found {original.count(old)}"
        )
    path.write_bytes(original.replace(old, new, 1))


def _clear_raw_xml(root: Path) -> None:
    results = root / RESULTS_DIR
    if not results.exists():
        return
    for xml_file in results.rglob("TEST-*.xml"):
        xml_file.unlink()


def _run_command(
    root: Path,
    gradle: Sequence[str],
    args: Sequence[str],
    log_path: Path,
    timeout_seconds: int,
) -> int:
    log_path.parent.mkdir(parents=True, exist_ok=True)
    command = [*gradle, *args]
    with log_path.open("w", encoding="utf-8") as log:
        log.write("$ " + " ".join(command) + "\n")
        log.flush()
        try:
            completed = subprocess.run(
                command,
                cwd=root,
                stdout=log,
                stderr=subprocess.STDOUT,
                check=False,
                timeout=timeout_seconds,
            )
        except subprocess.TimeoutExpired as exc:
            raise MutationVerificationError(
                f"Gradle timed out after {timeout_seconds}s: {' '.join(command)}"
            ) from exc
    return completed.returncode


def _read_one_case(root: Path, phase_dir: Path) -> tuple[ET.Element, ET.Element]:
    xml_files = sorted((root / RESULTS_DIR).rglob("TEST-*.xml"))
    if len(xml_files) != 1:
        raise MutationVerificationError(
            f"{phase_dir.name}: expected exactly one JUnit XML for {SELECTOR}, found {len(xml_files)}"
        )
    destination = phase_dir / xml_files[0].name
    shutil.copy2(xml_files[0], destination)
    try:
        report = ET.parse(xml_files[0]).getroot()
    except (ET.ParseError, OSError) as exc:
        raise MutationVerificationError(f"{phase_dir.name}: invalid JUnit XML: {exc}") from exc

    cases = report.findall(".//testcase")
    if len(cases) != 1:
        raise MutationVerificationError(
            f"{phase_dir.name}: expected exactly one collected testcase, found {len(cases)}"
        )
    case = cases[0]
    if (case.get("classname"), case.get("name")) != (SELECTOR_CLASS, SELECTOR_METHOD):
        raise MutationVerificationError(
            f"{phase_dir.name}: wrong testcase collected: {case.get('classname')}#{case.get('name')}"
        )
    if case.find("skipped") is not None:
        raise MutationVerificationError(f"{phase_dir.name}: mutation selector was skipped")
    if case.find("error") is not None:
        raise MutationVerificationError(
            f"{phase_dir.name}: selector errored instead of producing a test assertion result"
        )
    return report, case


def _run_phase(
    root: Path,
    gradle: Sequence[str],
    phase: str,
    expected: str,
    failure_marker: str | None = None,
) -> None:
    phase_dir = root / ARTIFACT_DIR / phase
    phase_dir.mkdir(parents=True, exist_ok=True)
    _clear_raw_xml(root)

    clean_status = _run_command(
        root,
        gradle,
        ["--no-daemon", ":app:clean"],
        phase_dir / "clean.log",
        300,
    )
    if clean_status != 0:
        raise MutationVerificationError(f"{phase}: Gradle clean failed with exit {clean_status}")

    selector_argument = f"-Pandroid.testInstrumentationRunnerArguments.class={SELECTOR}"
    gradle_status = _run_command(
        root,
        gradle,
        ["--no-daemon", ":app:connectedDebugAndroidTest", selector_argument],
        phase_dir / "gradle.log",
        1_500,
    )
    _, case = _read_one_case(root, phase_dir)
    failure = case.find("failure")

    if expected == "pass":
        if gradle_status != 0 or failure is not None:
            raise MutationVerificationError(
                f"{phase}: restored smoke must pass; Gradle exit={gradle_status}, failure={failure is not None}"
            )
        print(f"PASS {phase}: exactly {SELECTOR} collected and passed")
        return

    if expected != "assertion-fail" or failure is None or gradle_status == 0:
        raise MutationVerificationError(
            f"{phase}: expected a collected assertion failure; Gradle exit={gradle_status}, "
            f"failure={failure is not None}"
        )
    failure_text = " ".join((failure.text or "", *[str(v) for v in failure.attrib.values()]))
    if failure_marker is None or failure_marker.lower() not in failure_text.lower():
        raise MutationVerificationError(
            f"{phase}: assertion failure did not contain expected marker {failure_marker!r}: "
            f"{failure_text[:800]}"
        )
    print(f"KILLED {phase}: exact selector collected and failed for expected reason")


def run_mutation_suite(root: Path, gradle: Sequence[str]) -> None:
    cmake_path = root / CMAKE_FILE
    jni_path = root / JNI_FILE
    if not cmake_path.is_file() or not jni_path.is_file():
        raise MutationVerificationError("HEV mutation sources are missing")

    originals = {cmake_path: cmake_path.read_bytes(), jni_path: jni_path.read_bytes()}
    artifact_root = root / ARTIFACT_DIR
    artifact_root.mkdir(parents=True, exist_ok=True)
    _clear_raw_xml(root)
    try:
        _run_phase(root, gradle, "baseline", "pass")

        _replace_once(
            cmake_path,
            originals[cmake_path],
            CMAKE_PRODUCER_LINE.encode("ascii"),
            b"# mutation: HEV producer intentionally removed",
        )
        _run_phase(
            root,
            gradle,
            "producer-removed",
            "assertion-fail",
            "UnsatisfiedLinkError",
        )
        cmake_path.write_bytes(originals[cmake_path])

        _replace_once(
            jni_path,
            originals[jni_path],
            JNI_STATS_CALL.encode("ascii"),
            b"/* mutation: upstream stats caller edge intentionally bypassed */",
        )
        _run_phase(
            root,
            gradle,
            "jni-caller-edge-bypassed",
            "assertion-fail",
            "native output sentinels",
        )
        jni_path.write_bytes(originals[jni_path])

        _run_phase(root, gradle, "restored", "pass")
    finally:
        restore_errors: list[str] = []
        for path, contents in originals.items():
            try:
                path.write_bytes(contents)
                if path.read_bytes() != contents:
                    restore_errors.append(f"restored bytes do not match for {path.relative_to(root)}")
            except OSError as exc:
                restore_errors.append(f"could not restore {path.relative_to(root)}: {exc}")
        try:
            _clear_raw_xml(root)
        except OSError as exc:
            restore_errors.append(f"could not clear mutation JUnit outputs: {exc}")
        if restore_errors:
            raise MutationVerificationError("; ".join(restore_errors))


def _raise_on_termination(signum: int, _frame: object) -> None:
    # Convert TERM into an exception so run_mutation_suite's finally block restores sources.
    raise KeyboardInterrupt(f"received signal {signum}")


def main(argv: Sequence[str] | None = None) -> int:
    signal.signal(signal.SIGINT, _raise_on_termination)
    signal.signal(signal.SIGTERM, _raise_on_termination)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", default="gradle", help="Gradle executable (default: gradle)")
    invocation_args = list(sys.argv[1:] if argv is None else argv)
    args = parser.parse_args(invocation_args)
    import publish_android_test_logs

    logged_status = publish_android_test_logs.run_under_local_log_bundle(
        [sys.executable, str(Path(__file__).resolve()), *invocation_args],
        root=ROOT,
    )
    if logged_status is not None:
        return logged_status
    try:
        run_mutation_suite(ROOT, [args.gradle])
    except KeyboardInterrupt as exc:
        print(f"::error title=HEV smoke mutation verification::Interrupted after source restoration: {exc}", file=sys.stderr)
        return 130
    except (MutationVerificationError, OSError) as exc:
        print(f"::error title=HEV smoke mutation verification::{exc}", file=sys.stderr)
        return 1
    print("HEV smoke mutation gate passed; source mutations restored and raw XML cleared")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
