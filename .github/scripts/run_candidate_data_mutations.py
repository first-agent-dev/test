#!/usr/bin/env python3
"""Run fail-closed Android mutations for hostlist validation and manual-report semantics."""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import android_target_state
import android_test_results
from typing import Sequence

ROOT = Path(__file__).resolve().parents[2]
HOSTLIST_SOURCE = Path("app/src/main/kotlin/io/github/firstagentdev/byezapret/ByedpiHostlist.kt")
ACTIVITY_SOURCE = Path("app/src/main/kotlin/io/github/firstagentdev/byezapret/MainActivity.kt")
RESULTS = Path("app/build/outputs/androidTest-results/connected")
ARTIFACTS = Path("artifacts/candidate-data-mutations")
PACKAGE = "io.github.firstagentdev.byezapret"
TEST_CLASS = "dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest"
HOSTLIST_METHOD = "composeDomainsAndRejectUnsupportedEntries"
REPORT_METHOD = "manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback"
HOSTLIST_SELECTOR = f"{TEST_CLASS}#{HOSTLIST_METHOD}"
REPORT_SELECTOR = f"{TEST_CLASS}#{REPORT_METHOD}"

HOSTLIST_VALIDATION = (
    '                val domain = canonicalDomain(entry)\n'
    '                    ?: return HostlistResult.Rejected("Некорректный домен hostlist, строка ${index + 1}")'
).encode("utf-8")
HOSTLIST_MUTANT = (
    '                val domain = (if (entry == "example.com/24") "example.com" else canonicalDomain(entry))\n'
    '                    ?: return HostlistResult.Rejected("Некорректный домен hostlist, строка ${index + 1}")'
).encode("utf-8")
REPORT_CALL = 'reportCandidate("Пользователь сообщил: настройка сработала")'.encode("utf-8")
REPORT_MUTANT = 'reportCandidate("Соединение подтверждено автоматически")'.encode("utf-8")


class MutationError(RuntimeError):
    """A mutation was not killed at its intended exact Android assertion."""


@dataclass(frozen=True)
class Mutation:
    name: str
    source: Path
    anchor: bytes
    replacement: bytes
    selector: str
    expected_failure: str


MUTATIONS = (
    Mutation(
        "cidr-hostlist-accepted",
        HOSTLIST_SOURCE,
        HOSTLIST_VALIDATION,
        HOSTLIST_MUTANT,
        HOSTLIST_SELECTOR,
        "Hostlist validation must reject unsupported entry: example.com/24",
    ),
    Mutation(
        "manual-report-claims-automatic-connectivity",
        ACTIVITY_SOURCE,
        REPORT_CALL,
        REPORT_MUTANT,
        REPORT_SELECTOR,
        "Outcome must remain explicitly user-reported",
    ),
)


def _replace_exactly_once(original: bytes, anchor: bytes, replacement: bytes, label: str) -> bytes:
    variants = [anchor]
    if b"\n" in anchor:
        variants.append(anchor.replace(b"\n", b"\r\n"))
    distinct = tuple(dict.fromkeys(variants))
    total = sum(original.count(value) for value in distinct)
    if total != 1:
        raise MutationError(f"{label}: expected exactly one source anchor, found {total}")
    selected = next(value for value in distinct if original.count(value) == 1)
    rendered = replacement
    if b"\r\n" in selected:
        rendered = replacement.replace(b"\r\n", b"\n").replace(b"\n", b"\r\n")
    return original.replace(selected, rendered, 1)


def _gradle_command(root: Path) -> list[str]:
    windows = os.name == "nt"
    wrapper = root / ("gradlew.bat" if windows else "gradlew")
    return [str(wrapper)] if wrapper.is_file() else ["gradle"]


def _command(command: Sequence[str], cwd: Path, timeout_seconds: int) -> tuple[int, str]:
    args = list(command)
    if os.name == "nt" and args and args[0].lower().endswith((".bat", ".cmd")):
        args = [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", "call", *args]
    result = subprocess.run(
        args,
        cwd=cwd,
        env=os.environ.copy(),
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        errors="replace",
        timeout=timeout_seconds,
        check=False,
    )
    return result.returncode, result.stdout


def _reset_target_data(root: Path, adb: str) -> None:
    """Use shared exact-package reset; absence is clean, errors fail closed."""
    serial = os.environ.get("ANDROID_SERIAL", "emulator-5554")
    try:
        cleared = android_target_state.clear_package_if_installed(
            [adb], serial, PACKAGE, cwd=root
        )
    except android_target_state.TargetStateError as exc:
        prefix = "could not query installed app package" if "Package Manager query failed" in str(exc) else "could not reset app data"
        raise MutationError(f"{prefix}: {exc}") from exc
    action = "cleared-installed-package" if cleared else "skip-clear-absent"
    print(
        f"PASS candidate-data app-state reset: serial={serial} package={PACKAGE} "
        f"installed={str(cleared).lower()} action={action}"
    )

def _clear_reports(root: Path) -> None:
    result_root = root / RESULTS
    if result_root.exists():
        for report in result_root.rglob("TEST-*.xml"):
            report.unlink()


def _read_cases(root: Path) -> list[ET.Element]:
    result_root = root / RESULTS
    reports = sorted(result_root.rglob("TEST-*.xml")) if result_root.exists() else []
    cases: list[ET.Element] = []
    for report in reports:
        try:
            cases.extend(ET.parse(report).getroot().findall(".//testcase"))
        except (ET.ParseError, OSError) as exc:
            raise MutationError(f"could not parse Android JUnit report {report}: {exc}") from exc
    return cases


def _case_key(case: ET.Element) -> str:
    return f"{case.attrib.get('classname', '')}#{case.attrib.get('name', '')}"


def _failure_detail(case: ET.Element) -> tuple[str, str]:
    for tag, outcome in (("error", "ERROR"), ("failure", "FAIL"), ("skipped", "SKIPPED")):
        node = case.find(tag)
        if node is not None:
            return outcome, "\n".join((node.attrib.get("message", ""), node.text or ""))
    return "PASS", ""


def _phase_cases(root: Path, selectors: Sequence[str]) -> dict[str, ET.Element]:
    cases = _read_cases(root)
    observed = [_case_key(case) for case in cases]
    if len(observed) != len(selectors) or set(observed) != set(selectors):
        raise MutationError(f"expected exact Android selectors {list(selectors)} collected once; observed {observed}")
    return {_case_key(case): case for case in cases}


def _run_phase(
    root: Path,
    gradle: Sequence[str],
    phase: str,
    selectors: Sequence[str],
    expected_mutation_failure: str | None = None,
) -> None:
    _clear_reports(root)
    artifact_dir = root / ARTIFACTS / phase
    artifact_dir.mkdir(parents=True, exist_ok=True)
    command = [
        *gradle,
        "--no-daemon",
        ":app:connectedDebugAndroidTest",
        f"-Pandroid.testInstrumentationRunnerArguments.class={','.join(selectors)}",
    ]
    status, output = _command(command, root, 15 * 60)
    (artifact_dir / "gradle.log").write_text(output, encoding="utf-8")
    reports = sorted((root / RESULTS).rglob("TEST-*.xml")) if (root / RESULTS).exists() else []
    for index, report in enumerate(reports, start=1):
        shutil.copy2(report, artifact_dir / f"junit-{index}-{report.name}")
    cases = _phase_cases(root, selectors)

    if expected_mutation_failure is None:
        non_pass = {key: _failure_detail(case) for key, case in cases.items() if _failure_detail(case)[0] != "PASS"}
        if status != 0 or non_pass:
            raise MutationError(f"{phase}: baseline/restored selectors must pass; Gradle exit={status}, results={non_pass}")
        print(f"PASS {phase}: collected and passed exact selectors {list(selectors)}")
        return

    target = selectors[0]
    outcome, detail = _failure_detail(cases[target])
    failure_node = cases[target].find("failure")
    failure_message = (
        android_test_results.failure_assertion_message(failure_node)
        if failure_node is not None
        else ""
    )
    if status == 0 or outcome != "FAIL" or failure_message != expected_mutation_failure:
        raise MutationError(
            f"{phase}: expected exact collected assertion message {expected_mutation_failure!r}; "
            f"Gradle exit={status}, result={outcome}: {detail}"
        )
    print(f"KILLED {phase}: {target} failed at intended assertion {expected_mutation_failure!r}")


def run_mutations(root: Path, gradle: Sequence[str], adb: str) -> None:
    originals: dict[Path, bytes] = {}
    for mutation in MUTATIONS:
        path = root / mutation.source
        try:
            originals[path] = path.read_bytes()
        except OSError as exc:
            raise MutationError(f"cannot read mutation source {mutation.source}: {exc}") from exc

    try:
        _reset_target_data(root, adb)
        _run_phase(root, gradle, "baseline-hostlist", [HOSTLIST_SELECTOR])
        _reset_target_data(root, adb)
        _run_phase(root, gradle, "baseline-manual-report", [REPORT_SELECTOR])

        for mutation in MUTATIONS:
            source = root / mutation.source
            mutated = _replace_exactly_once(
                originals[source], mutation.anchor, mutation.replacement, mutation.name
            )
            _reset_target_data(root, adb)
            source.write_bytes(mutated)
            try:
                _run_phase(
                    root,
                    gradle,
                    mutation.name,
                    [mutation.selector],
                    expected_mutation_failure=mutation.expected_failure,
                )
            finally:
                source.write_bytes(originals[source])
                if source.read_bytes() != originals[source]:
                    raise MutationError(f"{mutation.name}: source was not byte-for-byte restored")

        _reset_target_data(root, adb)
        _run_phase(root, gradle, "restored", [HOSTLIST_SELECTOR, REPORT_SELECTOR])
    finally:
        for source, original in originals.items():
            source.write_bytes(original)
            if source.read_bytes() != original:
                raise MutationError(f"mutation source did not restore byte-for-byte: {source}")
        _clear_reports(root)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gradle", nargs="+", help="Optional explicit Gradle command")
    parser.add_argument("--adb", default=os.environ.get("ANDROID_ADB", "adb"))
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
        run_mutations(ROOT, args.gradle or _gradle_command(ROOT), args.adb)
    except (MutationError, OSError, subprocess.SubprocessError) as exc:
        print(f"::error title=Candidate data mutation gate::{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
