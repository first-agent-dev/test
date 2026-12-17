#!/usr/bin/env python3
"""Register new JVM tests in the exact-gate (idempotent, fail-loud).

Usage:
    python3 scripts/gate_add.py 'ClassName#method' ['pkg.ClassName.method' ...]

Touches exactly two places, keeping them in lockstep:
  1. .github/workflows/android-ci.yml  — appends `--tests '<FQCN>.<method>'`
     after the last existing selector line.
  2. .github/scripts/summarize_jvm_test_results.py — appends
     `("<FQCN>", "<method>"),` inside the EXPECTED set.

Validation (fail-loud, exit 1):
  - selector parses to Class#method;
  - the test class file exists under app/src/test;
  - `fun <method>` exists in that file (typo guard);
  - the anchor lines are found (never writes blind).

Idempotent: selectors already present in BOTH files are skipped.
Exit codes: 0 = added (or nothing to do), 1 = validation/anchor failure.
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

PKG = "dev.firstagent.androidbypass.acceptance"
WF = Path(".github/workflows/android-ci.yml")
SM = Path(".github/scripts/summarize_jvm_test_results.py")
TEST_ROOT = Path("app/src/test")

YML_ANCHOR = re.compile(r"^\s+--tests 'dev\.firstagent\.androidbypass\.acceptance\.[A-Za-z0-9_]+\.[A-Za-z0-9_]+'$")
SM_ANCHOR = re.compile(r'^\s+\("dev\.firstagent\.androidbypass\.acceptance\.[A-Za-z0-9_]+", "[A-Za-z0-9_]+"\),$')


def parse_selector(raw: str) -> tuple[str, str]:
    s = raw.strip()
    if "#" in s:
        cls_part, method = s.split("#", 1)
    else:
        if "." not in s:
            raise ValueError(f"need Class#method or pkg.Class.method, got: {raw}")
        cls_part, method = s.rsplit(".", 1)
    if not re.fullmatch(r"[A-Za-z0-9_]+", method):
        raise ValueError(f"bad method name in: {raw}")
    simple = cls_part.rsplit(".", 1)[-1]
    if not re.fullmatch(r"[A-Z][A-Za-z0-9_]*", simple):
        raise ValueError(f"bad class name in: {raw}")
    fqc_class = cls_part if cls_part.startswith("dev.") else f"{PKG}.{simple}"
    return fqc_class, method


def find_test_file(simple: str) -> Path | None:
    hits = sorted(TEST_ROOT.rglob(f"{simple}.kt"))
    return hits[0] if hits else None


def main(argv: list[str]) -> int:
    if not argv:
        print(__doc__)
        return 1
    if not WF.is_file() or not SM.is_file():
        print("FATAL: workflow or summarizer not found (run from repo root)")
        return 1

    wf_lines = WF.read_text().splitlines(keepends=True)
    sm_lines = SM.read_text().splitlines(keepends=True)

    yml_anchor_idx = max((i for i, ln in enumerate(wf_lines) if YML_ANCHOR.match(ln.rstrip("\n"))), default=-1)
    sm_anchor_idx = max((i for i, ln in enumerate(sm_lines) if SM_ANCHOR.match(ln.rstrip("\n"))), default=-1)
    if yml_anchor_idx == -1 or sm_anchor_idx == -1:
        print(f"FATAL: anchor not found (yml={yml_anchor_idx}, summarizer={sm_anchor_idx}) — refusing to write")
        return 1

    wf_text = "".join(wf_lines)
    sm_text = "".join(sm_lines)

    added, skipped, failures = [], [], []
    pending: set[tuple[str, str]] = set()
    for raw in argv:
        try:
            fqc, method = parse_selector(raw)
        except ValueError as exc:
            failures.append(str(exc))
            continue
        tf = find_test_file(fqc.rsplit(".", 1)[-1])
        if tf is None:
            failures.append(f"test file for {fqc} not found under {TEST_ROOT}")
            continue
        body = tf.read_text()
        if not re.search(rf"fun\s+(`{re.escape(method)}`|{re.escape(method)}\s*\()", body):
            failures.append(f"fun {method} not found in {tf}")
            continue
        yml_sel = f"--tests '{fqc}.{method}'"
        sm_sel = f'("{fqc}", "{method}"),'
        key = (fqc, method)
        if key in pending:
            skipped.append(f"{fqc.rsplit('.', 1)[-1]}#{method}")
            continue
        if yml_sel in wf_text and sm_sel in sm_text:
            skipped.append(f"{fqc.rsplit('.', 1)[-1]}#{method}")
            continue
        if yml_sel in wf_text or sm_sel in sm_text:
            failures.append(f"half-registered (present in only one file): {fqc}.{method}")
            continue
        added.append((fqc, method))
        pending.add(key)

    if failures:
        for f in failures:
            print(f"ERROR: {f}")
        return 1

    # Insert in reverse order so earlier anchors stay valid.
    for fqc, method in reversed(added):
        wf_lines.insert(yml_anchor_idx + 1, f"          --tests '{fqc}.{method}'\n")
        sm_lines.insert(sm_anchor_idx + 1, f'    ("{fqc}", "{method}"),\n')

    if added:
        WF.write_text("".join(wf_lines))
        SM.write_text("".join(sm_lines))

    for fqc, method in added:
        print(f"ADDED {fqc}.{method}")
    for s in skipped:
        print(f"SKIPPED already registered: {s}")
    print(f"gate_add: added={len(added)} skipped={len(skipped)} failed={len(failures)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
