#!/usr/bin/env python3
"""Compatibility validator for the source-discovered JVM test gate.

The old per-method workflow/EXPECTED registration was retired. Gradle now runs
all `@Test` methods, and the CI summarizer compares its JUnit XML inventory with
current test sources. This command intentionally makes no edits; it verifies a
selector against that same source inventory so old agent instructions fail safe.

Usage:
    python3 scripts/gate_add.py 'ClassName#method'
    python3 scripts/gate_add.py 'pkg.ClassName.method'
"""
from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TEST_ROOT = ROOT / "app" / "src" / "test"
sys.path.insert(0, str(ROOT / ".github" / "scripts"))

from summarize_jvm_test_results import discover_source_test_methods  # noqa: E402

CLASS_NAME_RE = re.compile(r"[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*")
METHOD_NAME_RE = re.compile(r"(?:[A-Za-z_][A-Za-z0-9_]*|`[^`\r\n]+`)")


def parse_selector(raw: str) -> tuple[str, str]:
    selector = raw.strip()
    if "#" in selector:
        if selector.count("#") != 1:
            raise ValueError(f"expected one '#' separator in selector: {raw}")
        class_name, method = selector.split("#", 1)
    else:
        if "." not in selector:
            raise ValueError(f"need ClassName#method or pkg.ClassName.method, got: {raw}")
        class_name, method = selector.rsplit(".", 1)
    if not CLASS_NAME_RE.fullmatch(class_name):
        raise ValueError(f"bad class/package name in selector: {raw}")
    if not METHOD_NAME_RE.fullmatch(method):
        raise ValueError(f"bad method name in selector: {raw}")
    return class_name, method


def resolve_selector(raw: str, inventory: set[tuple[str, str]]) -> tuple[str, str]:
    class_name, method = parse_selector(raw)
    if "." in class_name:
        candidates = sorted(
            (fqcn, source_method)
            for fqcn, source_method in inventory
            if fqcn == class_name and source_method == method
        )
    else:
        candidates = sorted(
            (fqcn, source_method)
            for fqcn, source_method in inventory
            if fqcn.rsplit(".", 1)[-1] == class_name and source_method == method
        )
    if not candidates:
        raise ValueError(f"selector is not a declared @Test method: {raw}")
    if len(candidates) > 1:
        names = ", ".join(f"{fqcn}#{name}" for fqcn, name in candidates)
        raise ValueError(f"simple class name is ambiguous; use a fully qualified selector: {names}")
    return candidates[0]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("selectors", nargs="+", help="ClassName#method or pkg.ClassName.method")
    arguments = parser.parse_args(argv)

    inventory, source_errors = discover_source_test_methods(TEST_ROOT)
    if source_errors:
        for error in source_errors:
            print(f"ERROR: {error}", file=sys.stderr)
        return 1

    failures: list[str] = []
    validated: list[tuple[str, str]] = []
    for raw in arguments.selectors:
        try:
            resolved = resolve_selector(raw, inventory)
        except ValueError as exc:
            failures.append(str(exc))
        else:
            validated.append(resolved)

    if failures:
        for failure in failures:
            print(f"ERROR: {failure}", file=sys.stderr)
        return 1

    for class_name, method in validated:
        print(f"VALIDATED {class_name}#{method}: auto-discovered; no manual gate registration required")
    print(f"source-discovered JVM selectors validated: {len(validated)}; files changed: 0")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
