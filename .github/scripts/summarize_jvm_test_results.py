#!/usr/bin/env python3
"""Enforce full JVM test discovery from Gradle JUnit XML and current @Test sources."""
from __future__ import annotations

import argparse
import os
import re
import sys
import xml.etree.ElementTree as ET
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_REPORT_ROOT = ROOT / "app" / "build" / "test-results" / "testDebugUnitTest"
DEFAULT_SOURCE_ROOT = ROOT / "app" / "src" / "test"

KOTLIN_TEST_METHOD_RE = re.compile(
    r"(?m)^[ \t]*@(?:org\.junit\.)?Test(?:[ \t]*\([^\r\n]*\))?[ \t]*\r?\n"
    r"(?:[ \t]*\r?\n)*"
    r"[ \t]*(?:(?:public|internal|private|protected|suspend|override|final|open|inline|tailrec|operator|infix)[ \t]+)*"
    r"fun[ \t]+(?P<method>`[^`\r\n]+`|[A-Za-z_][A-Za-z0-9_]*)[ \t]*\("
)
JAVA_TEST_METHOD_RE = re.compile(
    r"(?m)^[ \t]*@(?:org\.junit\.)?Test(?:[ \t]*\([^\r\n]*\))?[ \t]*\r?\n"
    r"[ \t]*(?:(?:public|protected|private|static|final|synchronized)[ \t]+)*"
    r"(?:[A-Za-z_$][A-Za-z0-9_.$<>?, \t\[\]]*[ \t]+)?"
    r"(?P<method>[A-Za-z_$][A-Za-z0-9_$]*)[ \t]*\("
)
PACKAGE_RE = re.compile(r"(?m)^[ \t]*package[ \t]+([A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*)")
CLASS_RE = re.compile(
    r"(?m)^[ \t]*(?:(?:public|internal|private|protected|abstract|open|sealed|data|inner|final|static)[ \t]+)*"
    r"class[ \t]+([A-Za-z_$][A-Za-z0-9_$]*)\b"
)

Selector = tuple[str, str]
Outcome = tuple[Selector, str, str]


def discover_source_test_methods(source_root: Path) -> tuple[set[Selector], list[str]]:
    """Discover exact JUnit4 `@Test` methods from Kotlin/Java source, without a maintained selector list."""
    errors: list[str] = []
    if not source_root.is_dir():
        return set(), [f"JVM test source directory does not exist: `{source_root}`."]

    expected: set[Selector] = set()
    for source_file in sorted((*source_root.rglob("*.kt"), *source_root.rglob("*.java"))):
        try:
            source = source_file.read_text(encoding="utf-8")
        except OSError as exc:
            errors.append(f"Could not read JVM test source `{source_file}`: {exc}")
            continue

        if source_file.suffix == ".kt":
            method_matches = [match.group("method") for match in KOTLIN_TEST_METHOD_RE.finditer(source)]
        else:
            method_matches = [match.group("method") for match in JAVA_TEST_METHOD_RE.finditer(source)]
        if not method_matches:
            continue

        package_match = PACKAGE_RE.search(source)
        if package_match is None:
            errors.append(f"JVM test source with @Test methods has no package declaration: `{source_file}`.")
            continue
        declared_classes = set(CLASS_RE.findall(source))
        if source_file.stem not in declared_classes:
            errors.append(
                "JVM test source class does not match filename; expected class "
                f"`{source_file.stem}` in `{source_file}`."
            )
            continue

        class_name = f"{package_match.group(1)}.{source_file.stem}"
        for method in method_matches:
            selector = (class_name, method)
            if selector in expected:
                errors.append(f"Duplicate @Test source selector `{class_name}#{method}` in `{source_file}`.")
            expected.add(selector)

    return expected, errors


def _integer_attribute(element: ET.Element, attribute: str, label: str) -> int | None:
    raw = element.attrib.get(attribute)
    if raw is None:
        return None
    try:
        value = int(raw)
    except ValueError:
        return None
    if value < 0:
        return None
    return value


def _case_outcome(case: ET.Element, label: str, errors: list[str]) -> tuple[str, str]:
    markers = [(name, case.find(name)) for name in ("failure", "error", "skipped")]
    present = [(name, element) for name, element in markers if element is not None]
    if len(present) > 1:
        errors.append(f"JUnit testcase `{label}` contains multiple outcome markers.")
    if not present:
        return "PASS", ""

    name, element = present[0]
    assert element is not None
    if name == "failure":
        outcome = "FAIL"
    elif name == "error":
        outcome = "ERROR"
    else:
        outcome = "SKIPPED"
    detail = element.attrib.get("message", "") or (element.text or "").strip()
    return outcome, detail


def read_junit_results(report_root: Path) -> tuple[list[Outcome], list[str], int]:
    """Read every Gradle JUnit report, checking each suite's counters against testcase XML."""
    outcomes: list[Outcome] = []
    errors: list[str] = []
    xml_files = sorted(report_root.rglob("TEST-*.xml")) if report_root.is_dir() else []
    if not xml_files:
        errors.append(f"No JVM test XML reports found under `{report_root}`.")
        return outcomes, errors, 0

    for xml_file in xml_files:
        try:
            root = ET.parse(xml_file).getroot()
        except (ET.ParseError, OSError) as exc:
            errors.append(f"Could not parse `{xml_file}`: {exc}")
            continue
        if root.tag not in {"testsuite", "testsuites"}:
            errors.append(f"Unexpected JUnit XML root `{root.tag}` in `{xml_file}`.")
            continue

        suites = list(root.iter("testsuite"))
        if not suites:
            errors.append(f"No `<testsuite>` element found in `{xml_file}`.")
            continue
        for suite_index, suite in enumerate(suites):
            suite_label = f"{xml_file} testsuite[{suite_index}]"
            cases = list(suite.findall("testcase"))
            suite_outcomes = [
                _case_outcome(
                    case,
                    f"{case.attrib.get('classname', '')}#{case.attrib.get('name', '')}",
                    errors,
                )
                for case in cases
            ]
            reported_tests = _integer_attribute(suite, "tests", suite_label)
            if reported_tests is None:
                errors.append(f"JUnit XML suite counter mismatch in `{suite_label}`: missing or invalid tests count.")
            elif reported_tests != len(cases):
                errors.append(
                    f"JUnit XML suite counter mismatch in `{suite_label}`: "
                    f"tests={reported_tests}, testcase elements={len(cases)}."
                )

            for attribute, outcome in (("failures", "FAIL"), ("errors", "ERROR"), ("skipped", "SKIPPED")):
                reported = _integer_attribute(suite, attribute, suite_label)
                if reported is None:
                    continue
                actual = sum(case_outcome == outcome for case_outcome, _ in suite_outcomes)
                if reported != actual:
                    errors.append(
                        f"JUnit XML suite counter mismatch in `{suite_label}`: "
                        f"{attribute}={reported}, testcase outcomes={actual}."
                    )

            for case, (outcome, detail) in zip(cases, suite_outcomes):
                classname = case.attrib.get("classname", "")
                method = case.attrib.get("name", "")
                if not classname or not method:
                    errors.append(f"JUnit testcase in `{xml_file}` is missing classname or name.")
                outcomes.append(((classname, method), outcome, detail))

    return outcomes, errors, len(xml_files)


def summarize(report_root: Path, source_root: Path) -> tuple[str, int]:
    expected, source_errors = discover_source_test_methods(source_root)
    outcomes, report_errors, xml_count = read_junit_results(report_root)
    errors = [*source_errors, *report_errors]

    actual_sequence = [selector for selector, _, _ in outcomes]
    actual = set(actual_sequence)
    passed = sum(outcome == "PASS" for _, outcome, _ in outcomes)
    failed = sum(outcome == "FAIL" for _, outcome, _ in outcomes)
    errored = sum(outcome == "ERROR" for _, outcome, _ in outcomes)
    skipped = sum(outcome == "SKIPPED" for _, outcome, _ in outcomes)
    duplicate_selectors = sorted(selector for selector, count in Counter(actual_sequence).items() if count > 1)

    summary = [
        "### JVM unit-test results",
        f"Declared {len(expected)} JVM @Test method(s) in source; read {xml_count} Gradle XML report(s).",
        f"Collected {len(outcomes)} tests: {passed} passed, {failed} failed, {errored} errors, {skipped} skipped.",
    ]
    for (classname, method), outcome, detail in outcomes:
        summary.append(f"- **{outcome}** `{classname}#{method}`")
        if detail:
            summary.append(f"  - {detail.splitlines()[0]}")

    if not expected:
        errors.append(f"No JVM @Test methods were discovered under `{source_root}`.")
    if not outcomes:
        errors.append("No JVM testcase results were collected from Gradle XML.")
    if len(actual) != len(actual_sequence):
        errors.append(f"Duplicate JVM testcase selector(s): {duplicate_selectors}.")
    if actual != expected or len(actual_sequence) != len(expected):
        errors.append(
            "JVM source/XML inventory mismatch; "
            f"missing={sorted(expected - actual)}, unexpected={sorted(actual - expected)}."
        )
    if failed:
        errors.append(f"{failed} JVM test(s) failed.")
    if errored:
        errors.append(f"{errored} JVM test(s) errored.")
    if skipped:
        errors.append(f"{skipped} JVM test(s) were skipped.")

    if errors:
        summary.extend(f"\n**CI gate:** {error}" for error in errors)
        summary.append("\n**GATE: FAIL**")
    else:
        summary.append("\n**GATE: PASS** — Gradle XML covers every declared source test; no failure, error, or skip was reported.")

    text = "\n".join(summary) + "\n"
    return text, (1 if errors else 0)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--report-root", type=Path, default=DEFAULT_REPORT_ROOT)
    parser.add_argument("--source-root", type=Path, default=DEFAULT_SOURCE_ROOT)
    arguments = parser.parse_args(argv)

    text, status = summarize(arguments.report_root, arguments.source_root)
    print(text, end="")
    if "GITHUB_STEP_SUMMARY" in os.environ:
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as output:
            output.write(text)

    def one_line(value: str) -> str:
        return value.replace("%", "%25").replace("\r", "").replace("\n", "%0A")[:1500]

    if status:
        for line in text.splitlines():
            if line.startswith("**CI gate:** "):
                print(f"::error title=JVM gate::{one_line(line.removeprefix('**CI gate:** '))}")
    return status


if __name__ == "__main__":
    raise SystemExit(main())
