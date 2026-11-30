#!/usr/bin/env python3
"""Prove the candidate journal producer and real UI caller edge with exact Android assertions."""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence

ROOT = Path(__file__).resolve().parents[2]
ACTIVITY = Path("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt")
RESULTS = Path("app/build/outputs/androidTest-results/connected")
ARTIFACTS = Path("artifacts/candidate-recovery-mutations")
SELECTOR_CLASS = "dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest"
SELECTOR_METHOD = "prepareInterruptedCandidateForProcessDeath"
SELECTOR = f"{SELECTOR_CLASS}#{SELECTOR_METHOD}"
PACKAGE = "io.github.firstagentdev.byezapret"

JOURNAL_PRODUCER = b'if (!persistCandidateJournal("candidate_active")) {'
JOURNAL_BYPASS = b'if (false) {'
UI_CALLER = b'findViewById<Button>(R.id.test_candidate_button).setOnClickListener { beginCandidateTest() }'
UI_BYPASS = b'findViewById<Button>(R.id.test_candidate_button).setOnClickListener { startProxy() }'


class MutationError(RuntimeError):
    """A mutation was not killed by its exact target acceptance assertion."""


@dataclass(frozen=True)
class Mutation:
    name: str
    anchor: bytes
    replacement: bytes
    expected_failure: str


MUTATIONS = (
    Mutation(
        "candidate-journal-producer-removed",
        JOURNAL_PRODUCER,
        JOURNAL_BYPASS,
        "The durable recovery journal must be committed before host-side process interruption",
    ),
    Mutation(
        "candidate-ui-caller-bypassed",
        UI_CALLER,
        UI_BYPASS,
        "Process-death preparation must reach a running candidate",
    ),
)


def _replace_exactly_once(original: bytes, anchor: bytes, replacement: bytes, label: str) -> bytes:
    choices = (anchor, anchor.replace(b"\n", b"\r\n")) if b"\n" in anchor else (anchor,)
    found = [candidate for candidate in dict.fromkeys(choices) if original.count(candidate) == 1]
    total = sum(original.count(candidate) for candidate in dict.fromkeys(choices))
    if total != 1:
        raise MutationError(f"{label}: expected one source anchor, found {total}")
    chosen = found[0]
    rendered = replacement
    if b"\r\n" in chosen:
        rendered = replacement.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    return original.replace(chosen, rendered, 1)


def _gradle_command(root: Path, platform: str | None = None) -> list[str]:
    is_windows = (os.name if platform is None else platform) == "nt"
    wrapper = root / ("gradlew.bat" if is_windows else "gradlew")
    return [str(wrapper)] if wrapper.is_file() else ["gradle"]


def _invoke(command: Sequence[str], cwd: Path, timeout_seconds: int) -> tuple[int, str]:
    invocation = list(command)
    if os.name == "nt" and invocation and invocation[0].lower().endswith((".bat", ".cmd")):
        invocation = [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", "call", *invocation]
    completed = subprocess.run(
        [*invocation, "--no-daemon", ":app:connectedDebugAndroidTest", f"-Pandroid.testInstrumentationRunnerArguments.class={SELECTOR}"],
        cwd=cwd,
        env=os.environ.copy(),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        timeout=timeout_seconds,
        check=False,
    )
    return completed.returncode, completed.stdout


def _case_result(root: Path) -> tuple[str, str]:
    reports = sorted((root / RESULTS).rglob("TEST-*.xml"))
    cases: list[ET.Element] = []
    for report in reports:
        try:
            xml_root = ET.parse(report).getroot()
        except (ET.ParseError, OSError) as exc:
            raise MutationError(f"could not parse Android result {report}: {exc}") from exc
        cases.extend(xml_root.findall(".//testcase"))
    matches = [
        case for case in cases
        if case.attrib.get("classname") == SELECTOR_CLASS and case.attrib.get("name") == SELECTOR_METHOD
    ]
    if len(matches) != 1 or len(cases) != 1:
        names = [f"{case.attrib.get('classname')}#{case.attrib.get('name')}" for case in cases]
        raise MutationError(f"expected exactly {SELECTOR} collected once; observed {names}")
    case = matches[0]
    failure = case.find("failure")
    error = case.find("error")
    if error is not None:
        return "ERROR", "\n".join((error.attrib.get("message", ""), error.text or ""))
    if failure is not None:
        return "FAIL", "\n".join((failure.attrib.get("message", ""), failure.text or ""))
    if case.find("skipped") is not None:
        return "SKIPPED", "test was skipped"
    return "PASS", ""


def _clear_result_reports(root: Path) -> None:
    result_root = root / RESULTS
    if result_root.exists():
        for report in result_root.rglob("TEST-*.xml"):
            report.unlink()


def _run_phase(root: Path, gradle: Sequence[str], phase: str, expected: str | None) -> None:
    result_root = root / RESULTS
    if result_root.exists():
        for report in result_root.rglob("TEST-*.xml"):
            report.unlink()
    artifact_dir = root / ARTIFACTS / phase
    artifact_dir.mkdir(parents=True, exist_ok=True)
    status, output = _invoke(gradle, root, 15 * 60)
    (artifact_dir / "gradle.log").write_text(output, encoding="utf-8")
    reports = sorted(result_root.rglob("TEST-*.xml")) if result_root.exists() else []
    for index, report in enumerate(reports):
        shutil.copy2(report, artifact_dir / f"junit-{index + 1}-{report.name}")
    outcome, detail = _case_result(root)
    if expected is None:
        if status != 0 or outcome != "PASS":
            raise MutationError(
                f"{phase}: restored-source baseline must pass; Gradle exit={status}, result={outcome}: {detail}"
            )
        print(f"PASS {phase}: exact {SELECTOR} collected and passed")
        return
    if status == 0 or outcome != "FAIL" or expected not in detail:
        raise MutationError(
            f"{phase}: expected collected assertion failure containing {expected!r}; "
            f"Gradle exit={status}, result={outcome}: {detail}"
        )
    print(f"KILLED {phase}: exact selector failed at expected assertion {expected!r}")


def _reset_target_data(root: Path, adb: str) -> None:
    """Treat an absent target package as clean state; clear data only when installed."""
    serial = os.environ.get("ANDROID_SERIAL", "emulator-5554")
    query = subprocess.run(
        [adb, "-s", serial, "shell", "pm", "list", "packages", PACKAGE],
        cwd=root,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        timeout=45,
        check=False,
    )
    if query.returncode != 0:
        raise MutationError(
            f"could not query installed target app before candidate mutation phase: "
            f"exit={query.returncode}, output={query.stdout.strip()}"
        )
    exact_package_line = f"package:{PACKAGE}"
    if not any(line.strip() == exact_package_line for line in query.stdout.splitlines()):
        return

    completed = subprocess.run(
        [adb, "-s", serial, "shell", "pm", "clear", PACKAGE],
        cwd=root,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        timeout=45,
        check=False,
    )
    if completed.returncode != 0 or "Success" not in completed.stdout:
        raise MutationError(
            f"could not reset target app data before candidate mutation phase: "
            f"exit={completed.returncode}, output={completed.stdout.strip()}"
        )


def run_mutations(root: Path, gradle: Sequence[str], adb: str) -> None:
    source = root / ACTIVITY
    try:
        original = source.read_bytes()
    except OSError as exc:
        raise MutationError(f"cannot read candidate production source {ACTIVITY}: {exc}") from exc

    original_bytes = original
    try:
        _reset_target_data(root, adb)
        _run_phase(root, gradle, "baseline", expected=None)
        _reset_target_data(root, adb)
        for mutation in MUTATIONS:
            mutated = _replace_exactly_once(original_bytes, mutation.anchor, mutation.replacement, mutation.name)
            source.write_bytes(mutated)
            try:
                _run_phase(root, gradle, mutation.name, expected=mutation.expected_failure)
            finally:
                source.write_bytes(original_bytes)
            if source.read_bytes() != original_bytes:
                raise MutationError(f"{mutation.name}: source was not byte-for-byte restored")
            _reset_target_data(root, adb)
        _run_phase(root, gradle, "restored", expected=None)
        _reset_target_data(root, adb)
    finally:
        source.write_bytes(original_bytes)
        if source.read_bytes() != original_bytes:
            raise MutationError("candidate source did not restore byte-for-byte after mutation suite")
        _clear_result_reports(root)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", nargs="+", help="Optional explicit Gradle command; defaults to the repository wrapper")
    parser.add_argument("--adb", default=os.environ.get("ANDROID_ADB", "adb"))
    args = parser.parse_args(argv)
    try:
        run_mutations(ROOT, args.gradle or _gradle_command(ROOT), args.adb)
    except (MutationError, OSError, subprocess.SubprocessError) as exc:
        print(f"::error title=Candidate recovery mutation gate::{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
