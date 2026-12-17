#!/usr/bin/env python3
"""Mutation testing on demand (Test-Writing Contract rule 5).

Generic usage:
  python3 scripts/mutate.py --cmd './scripts/test_local.sh --jvm-journal' \
      --mut 'path/to/File.kt|||exact old text|||replacement' [--mut ...]

Built-in preset:
  python3 scripts/mutate.py --preset journal-f4

For every mutation: patch product → run --cmd → RED required → restore.
After all mutations: one final run must be GREEN (restore verified).
Exit 0 only if every mutation was KILLED and the final restore is green.
"""
import argparse
import pathlib
import subprocess
import sys

WS = pathlib.Path(__file__).resolve().parent.parent
JOURNAL = "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetryJournal.kt"
JOURNAL_F4_MUTATIONS = [
    f"{JOURNAL}|||Lane.COALESCED -> scheduler.scheduleCoalesced(PERSIST_COALESCE_WINDOW_MS, persistTask)|||Lane.COALESCED -> scheduler.executePromptly(persistTask)",
    f"{JOURNAL}|||const val PERSIST_COALESCE_WINDOW_MS = 1_000L|||const val PERSIST_COALESCE_WINDOW_MS = 5_000L",
    f"{JOURNAL}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.PROMPT\n                }}|||event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {{\n                    persistScheduled = true\n                    Lane.COALESCED\n                }}",
]
JOURNAL_F4_CMD = "./scripts/test_local.sh --jvm-journal"


def run_cmd(cmd: str) -> bool:
    """True = tests green."""
    return subprocess.run(cmd, shell=True, cwd=WS).returncode == 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Mutation test a green test command or a built-in preset.")
    mode = ap.add_mutually_exclusive_group(required=True)
    mode.add_argument("--preset", choices=("journal-f4",), help="run the built-in F4 journal mutation set")
    mode.add_argument("--cmd", help="shell command that runs the tests (custom mutation mode)")
    ap.add_argument("--mut", action="append", metavar="PATH|||OLD|||NEW",
                    help="exact mutation (repeatable; required with --cmd)")
    args = ap.parse_args()

    if args.preset:
        if args.mut:
            ap.error("--mut cannot be combined with --preset; use --cmd for custom mutations")
        cmd = JOURNAL_F4_CMD
        requested_mutations = JOURNAL_F4_MUTATIONS
    else:
        if not args.mut:
            ap.error("custom mutation mode requires at least one --mut")
        cmd = args.cmd
        requested_mutations = args.mut

    mutations = []
    for mutation in requested_mutations:
        parts = mutation.split("|||", 2)
        if len(parts) != 3:
            print(f"bad --mut (need PATH|||OLD|||NEW): {mutation[:80]}", file=sys.stderr)
            return 2
        path, old, new = parts
        supplied_path = pathlib.Path(path)
        p = (supplied_path if supplied_path.is_absolute() else WS / supplied_path).resolve()
        try:
            repo_path = p.relative_to(WS)
        except ValueError:
            print(f"mutation target must be inside the repository: {path}", file=sys.stderr)
            return 2
        if not p.is_file():
            print(f"mutation target not found: {path}", file=sys.stderr)
            return 2
        text = p.read_text(encoding="utf-8")
        if text.count(old) != 1:
            print(f"anchor in {path} occurs {text.count(old)}x (need exactly 1): {old[:80]!r}",
                  file=sys.stderr)
            return 2
        tracked = subprocess.run(["git", "ls-files", "--error-unmatch", repo_path.as_posix()],
                                 cwd=WS, capture_output=True)
        if tracked.returncode != 0:
            print(f"mutation target is NOT git-tracked: {path} — crash recovery impossible, "
                  "commit it first (or restore manually).", file=sys.stderr)
            return 2
        mutations.append((p, text, old, new))

    if not run_cmd(cmd):
        print("BASELINE RED: tests already fail before any mutation — fix first "
              "(a red baseline makes every mutation look 'killed').", file=sys.stderr)
        return 1
    print("baseline GREEN")

    survivors = []
    try:
        for i, (p, text, old, new) in enumerate(mutations, 1):
            p.write_text(text.replace(old, new, 1), encoding="utf-8")
            green = run_cmd(cmd)
            p.write_text(text, encoding="utf-8")
            if green:
                survivors.append(i)
                print(f"M{i}: SURVIVED (tests stayed green — weak test)")
            else:
                print(f"M{i}: RED as required")
    finally:
        for p, text, _, _ in mutations:
            p.write_text(text, encoding="utf-8")

    if not run_cmd(cmd):
        print("RESTORE FAILED: tests red after restore", file=sys.stderr)
        return 1
    print("RESTORE GREEN")
    return 1 if survivors else 0


if __name__ == "__main__":
    sys.exit(main())
