#!/usr/bin/env python3
"""Mutation testing on demand (Test-Writing Contract rule 5).

For every mutation: patch product → run --cmd → RED required → restore.
After all mutations: one final run must be GREEN (restore verified).

usage:
  python3 scripts/mutate.py --cmd './scripts/run_local_journal_tests.sh' \
      --mut 'path/to/File.kt|||exact old text|||replacement' [--mut ...]
Each --mut is split on '|||'; old text must occur exactly once in the file.
Exit 0 only if every mutation was KILLED and the final restore is green.
"""
import argparse
import pathlib
import subprocess
import sys


def run_cmd(cmd: str) -> bool:
    """True = tests green."""
    return subprocess.run(cmd, shell=True, cwd=pathlib.Path(__file__).resolve().parent.parent).returncode == 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--cmd", required=True, help="shell command that runs the tests")
    ap.add_argument("--mut", action="append", required=True, metavar="PATH|||OLD|||NEW")
    args = ap.parse_args()

    mutations = []
    for m in args.mut:
        parts = m.split("|||", 2)
        if len(parts) != 3:
            print(f"bad --mut (need PATH|||OLD|||NEW): {m[:80]}", file=sys.stderr)
            return 2
        path, old, new = parts
        p = pathlib.Path(path)
        if not p.is_file():
            print(f"mutation target not found: {path}", file=sys.stderr)
            return 2
        text = p.read_text(encoding="utf-8")
        if text.count(old) != 1:
            print(f"anchor in {path} occurs {text.count(old)}x (need exactly 1): {old[:80]!r}",
                  file=sys.stderr)
            return 2
        tracked = subprocess.run(["git", "ls-files", "--error-unmatch", path],
                                 cwd=pathlib.Path(__file__).resolve().parent.parent,
                                 capture_output=True)
        if tracked.returncode != 0:
            print(f"mutation target is NOT git-tracked: {path} — crash recovery impossible, "
                  "commit it first (or restore manually).", file=sys.stderr)
            return 2
        mutations.append((p, text, old, new))

    if not run_cmd(args.cmd):
        print("BASELINE RED: tests already fail before any mutation — fix first "
              "(a red baseline makes every mutation look 'killed').", file=sys.stderr)
        return 1
    print("baseline GREEN")

    survivors = []
    try:
        for i, (p, text, old, new) in enumerate(mutations, 1):
            p.write_text(text.replace(old, new, 1), encoding="utf-8")
            green = run_cmd(args.cmd)
            p.write_text(text, encoding="utf-8")
            if green:
                survivors.append(i)
                print(f"M{i}: SURVIVED (tests stayed green — weak test)")
            else:
                print(f"M{i}: RED as required")
    finally:
        for p, text, _, _ in mutations:
            p.write_text(text, encoding="utf-8")

    if not run_cmd(args.cmd):
        print("RESTORE FAILED: tests red after restore", file=sys.stderr)
        return 1
    print("RESTORE GREEN")
    return 1 if survivors else 0


if __name__ == "__main__":
    sys.exit(main())
