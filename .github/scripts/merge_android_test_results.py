#!/usr/bin/env python3
"""Merge independently run Android instrumentation phases into one strict JUnit report."""
from __future__ import annotations

import argparse
import copy
import os
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path


class MergeError(RuntimeError):
    """A phased instrumentation report is missing, malformed, or ambiguous."""


def merge_reports(inputs: list[Path], output: Path) -> int:
    if not inputs:
        raise MergeError("no Android instrumentation phase reports were supplied")

    cases: list[ET.Element] = []
    seen: set[tuple[str, str]] = set()
    failures = errors = skipped = 0
    elapsed = 0.0
    for report in inputs:
        try:
            root = ET.parse(report).getroot()
        except (ET.ParseError, OSError) as exc:
            raise MergeError(f"could not parse phase report {report}: {exc}") from exc
        source_cases = root.findall(".//testcase")
        if not source_cases:
            raise MergeError(f"phase report contains no testcases: {report}")
        for case in source_cases:
            key = (case.attrib.get("classname", ""), case.attrib.get("name", ""))
            if not key[0] or not key[1]:
                raise MergeError(f"phase report has a testcase without class/name: {report}")
            if key in seen:
                raise MergeError(f"duplicate Android selector across phases: {key[0]}#{key[1]}")
            seen.add(key)
            cloned = copy.deepcopy(case)
            failures += cloned.find("failure") is not None
            errors += cloned.find("error") is not None
            skipped += cloned.find("skipped") is not None
            try:
                elapsed += max(0.0, float(cloned.attrib.get("time", "0")))
            except ValueError:
                pass
            cases.append(cloned)

    suite = ET.Element(
        "testsuite",
        {
            "name": "i02-phased-instrumentation",
            "tests": str(len(cases)),
            "failures": str(failures),
            "errors": str(errors),
            "skipped": str(skipped),
            "time": f"{elapsed:.3f}",
        },
    )
    for case in cases:
        suite.append(case)

    output.parent.mkdir(parents=True, exist_ok=True)
    fd, temporary_name = tempfile.mkstemp(prefix=f".{output.name}.", suffix=".tmp", dir=output.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            ET.ElementTree(suite).write(stream, encoding="utf-8", xml_declaration=True)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary_name, output)
    except BaseException:
        try:
            os.unlink(temporary_name)
        except OSError:
            pass
        raise
    return len(cases)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("inputs", nargs="+", type=Path)
    args = parser.parse_args(argv)
    try:
        count = merge_reports(args.inputs, args.output)
    except MergeError as exc:
        print(f"::error title=Android phase report merge::{exc}", file=sys.stderr)
        return 1
    print(f"Merged {count} exact Android testcase result(s) into {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
