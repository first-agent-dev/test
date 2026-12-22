#!/usr/bin/env python3
"""Internal JVM backends used by scripts/test_local.sh.

The fixed journal subset and heuristic class runner intentionally remain
separate execution paths: the former has a pinned compile closure and exact
selectors; the latter discovers a best-effort closure for requested classes.
Use the public wrapper, scripts/test_local.sh, rather than invoking this module.
"""
from __future__ import annotations

import argparse
import os
import pathlib
import re
import shutil
import subprocess
import sys

WS = pathlib.Path(__file__).resolve().parent.parent
TESTROOT = WS / "app/src/test"
MAIN = WS / "app/src/main"
FIXTURES = WS / "app/src/testFixtures"
KC = pathlib.Path("/tmp/ktdl/npmkc/package/bin/kotlinc-jvm")
STUBS = pathlib.Path("/tmp/f4stubs/classes")
BATCH_OUT = pathlib.Path("/tmp/f4stubs/batch")
JOURNAL_OUT = pathlib.Path("/tmp/f4stubs/out")
STDLIB = pathlib.Path("/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar")
JDK = pathlib.Path("/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime")
JAVA = JDK / "bin/java"
RUNNER = WS / "scripts/local_jvm/stubs/TestRunner.kt"
RUNNER_MAIN = "dev.firstagent.androidbypass.acceptance.TestRunnerKt"
sys.path.insert(0, str(WS / ".github" / "scripts"))
from summarize_jvm_test_results import discover_source_test_methods  # noqa: E402

UNRESOLVED = re.compile(r"unresolved reference '?([A-Za-z_][A-Za-z0-9_]*)'?")

JOURNAL_SOURCE_FILES = (
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/DpiTelemetryJournal.kt",
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/TelemetryEvent.kt",
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/UserStrategyListStore.kt",
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/StrategyPool.kt",
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/HevTelemetrySampler.kt",
    "app/src/main/kotlin/io/github/firstagentdev/byezapret/RxZeroWindowDetector.kt",
)
JOURNAL_TEST_FILES = (
    "app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/DpiTelemetryJournalTest.kt",
    "app/src/test/kotlin/dev/firstagent/androidbypass/acceptance/RxZeroWindowDetectorTest.kt",
)
JOURNAL_TEST_METHODS = (
    "dev.firstagent.androidbypass.acceptance.DpiTelemetryJournalTest#enforcesBoundedAsyncRetentionSelfContainedSummariesAndDegradedWrites",
    "dev.firstagent.androidbypass.acceptance.DpiTelemetryJournalTest#coalescesPersistsIntoTheWindowAndFlushesTerminalRowsPromptly",
    "dev.firstagent.androidbypass.acceptance.RxZeroWindowDetectorTest#requiresThreeIntervalsAndSeparatesIdleSilenceFromTxWithoutRx",
)
TELEMETRY_SINK = WS / "app/src/main/kotlin/io/github/firstagentdev/byezapret/TelemetrySink.kt"
TELEMETRY_INTERFACE = "internal interface TelemetryRuntimePort {"


def runtime_env() -> dict[str, str]:
    env = dict(os.environ)
    env["JAVA_HOME"] = str(JDK)
    env["PATH"] = f"{JDK / 'bin'}:{env.get('PATH', '')}"
    return env


def require_toolchain() -> bool:
    required = (KC, JAVA, STDLIB, STUBS / "org/junit/Assert.class")
    missing = [str(path) for path in required if not path.exists()]
    if missing:
        print(
            "TOOLCHAIN MISSING (" + ", ".join(missing) +"). "
            "Run ./scripts/restore.sh --env-only to rebuild it.",
            file=sys.stderr,
        )
        return False
    if not os.access(KC, os.X_OK) or not os.access(JAVA, os.X_OK):
        print("TOOLCHAIN MISSING — kotlinc/java is not executable; rerun env setup.", file=sys.stderr)
        return False
    return True


def _filtered_telemetry_sink() -> pathlib.Path | None:
    """Write the journal subset's TelemetrySink without its Android-heavy port."""
    try:
        source = TELEMETRY_SINK.read_text(encoding="utf-8")
    except OSError as exc:
        print(f"FILTER FAILED: cannot read {TELEMETRY_SINK}: {exc}", file=sys.stderr)
        return None

    lines = source.splitlines(keepends=True)
    starts = [i for i, line in enumerate(lines) if line.rstrip("\r\n") == TELEMETRY_INTERFACE]
    if len(starts) != 1:
        print(
            f"FILTER FAILED: expected one '{TELEMETRY_INTERFACE}' block, found {len(starts)}",
            file=sys.stderr,
        )
        return None

    filtered: list[str] = []
    skipping = False
    ended = False
    for line in lines:
        content = line.rstrip("\r\n")
        if not skipping and content == TELEMETRY_INTERFACE:
            skipping = True
            continue
        if skipping:
            if content == "}":
                skipping = False
                ended = True
            continue
        filtered.append(line)

    result = "".join(filtered)
    if skipping or not ended:
        print("FILTER FAILED: TelemetryRuntimePort block did not close as expected", file=sys.stderr)
        return None
    if "TelemetryRuntimePort" in result or "EngineAttribution" in result:
        print("FILTER FAILED: heavy refs survived", file=sys.stderr)
        return None

    JOURNAL_OUT.mkdir(parents=True, exist_ok=True)
    output = JOURNAL_OUT / "TelemetrySink.filtered.kt"
    try:
        output.write_text(result, encoding="utf-8")
    except OSError as exc:
        print(f"FILTER FAILED: cannot write {output}: {exc}", file=sys.stderr)
        return None
    return output


def run_journal_subset() -> int:
    if not require_toolchain():
        return 2
    filtered_sink = _filtered_telemetry_sink()
    if filtered_sink is None:
        return 1

    classes = JOURNAL_OUT / "classes"
    shutil.rmtree(classes, ignore_errors=True)
    classes.mkdir(parents=True, exist_ok=True)
    sources = [WS / name for name in JOURNAL_SOURCE_FILES]
    tests = [WS / name for name in JOURNAL_TEST_FILES]
    command = [str(KC), "-nowarn", "-cp", str(STUBS), "-d", str(classes)]
    command.extend(str(path) for path in sources[:2])
    command.append(str(filtered_sink))
    command.extend(str(path) for path in sources[2:])
    command.extend(str(path) for path in tests)
    command.append(str(RUNNER))

    try:
        compiled = subprocess.run(command, env=runtime_env())
    except OSError as exc:
        print(f"JVM subset compiler failed to start: {exc}", file=sys.stderr)
        return 1
    if compiled.returncode != 0:
        return compiled.returncode

    classpath = os.pathsep.join((str(classes), str(STUBS), str(STDLIB)))
    command = [str(JAVA), "-cp", classpath, RUNNER_MAIN, *JOURNAL_TEST_METHODS]
    try:
        return subprocess.run(command, env=runtime_env()).returncode
    except OSError as exc:
        print(f"JVM subset runner failed to start: {exc}", file=sys.stderr)
        return 1


def find_definition(sym: str) -> pathlib.Path | None:
    pat = re.compile(rf"(?:class|object|interface|enum\s+class|fun|val|var)\s+{re.escape(sym)}\b")
    top = re.compile(rf"^(?:internal |private |public )*(?:class|object|interface|enum\s+class|fun|val|var)\s+{re.escape(sym)}\b")
    hits = []
    for root in (MAIN, TESTROOT, FIXTURES):
        for f in root.rglob("*.kt"):
            try:
                txt = f.read_text(encoding="utf-8", errors="ignore")
            except OSError:
                continue
            if pat.search(txt):
                stem = 0 if f.stem == sym else 1
                android = 1 if "import android." in txt else 0
                toplevel = 0 if top.search(txt) else 1
                hits.append((stem, android, toplevel, f))
    if not hits:
        return None
    hits.sort(key=lambda h: h[:3])
    return hits[0][3]


def test_methods(f: pathlib.Path, pkg: str) -> list[str]:
    selectors, errors = discover_source_test_methods(TESTROOT)
    if errors:
        for error in errors:
            print(f"FAIL: JVM test source inventory: {error}", file=sys.stderr)
        return []
    class_name = f"{pkg}.{f.stem}"
    methods = sorted(method for source_class, method in selectors if source_class == class_name)
    if not methods:
        return []
    # Kotlin source spelling keeps backticks; JVM reflection uses the enclosed
    # method name itself (including spaces, without the quote characters).
    method_names = [method[1:-1] if method.startswith("`") and method.endswith("`") else method for method in methods]
    return [f"{class_name}#{method}" for method in method_names]

def run_classes(classes: list[str]) -> int:
    if not require_toolchain():
        return 2
    env = runtime_env()
    test_files = []
    for class_name in classes:
        hits = list(TESTROOT.rglob(f"{class_name}.kt"))
        if len(hits) != 1:
            print(f"expected exactly one {class_name}.kt, got {len(hits)}", file=sys.stderr)
            return 2
        test_files.append(hits[0])

    shutil.rmtree(BATCH_OUT, ignore_errors=True)  # stale classes from a previous closure must not leak into the run
    BATCH_OUT.mkdir(parents=True, exist_ok=True)

    main_files: set[pathlib.Path] = set()
    included: set[pathlib.Path] = set(test_files)
    skipped: set[str] = set()
    last_err = ""
    for _ in range(30):
        command = [str(KC), "-nowarn", "-cp", str(STUBS), "-d", str(BATCH_OUT)]
        command.extend(str(f) for f in sorted(main_files | included))
        command.append(str(RUNNER))
        try:
            result = subprocess.run(command, capture_output=True, text=True, env=env)
        except OSError as exc:
            print(f"JVM compiler failed to start: {exc}", file=sys.stderr)
            return 1
        if result.returncode == 0:
            last_err = ""
            break
        last_err = result.stderr
        added = 0
        for sym in sorted(set(UNRESOLVED.findall(result.stderr))):
            if sym in skipped:
                continue
            if not sym[:1].isupper():
                stem_hit = list(MAIN.rglob(f"{sym}.kt"))
                if not stem_hit:
                    skipped.add(sym)
                    continue
            definition = find_definition(sym)
            if definition and definition not in main_files and definition not in included:
                main_files.add(definition)
                added += 1
                print(f"  + {definition.relative_to(WS)} (for {sym})", file=sys.stderr)
        if added == 0:
            print("closure stalled; remaining errors:", file=sys.stderr)
            print("\n".join(e for e in last_err.splitlines() if "error:" in e)[:4000], file=sys.stderr)
            if skipped:
                print(f"skipped lowercase syms: {sorted(skipped)}", file=sys.stderr)
            return 1
    if last_err:
        print("closure iteration limit", file=sys.stderr)
        return 1

    methods: list[str] = []
    for test_file in test_files:
        package_match = re.search(r"^package\s+([\w.]+)", test_file.read_text(encoding="utf-8"), re.M)
        if package_match is None:
            print(f"FAIL: no package declaration in {test_file.name}", file=sys.stderr)
            return 1
        found = test_methods(test_file, package_match.group(1))
        if not found:
            print(f"FAIL: no @Test methods discovered in {test_file.name} — refusing a silent zero-run",
                  file=sys.stderr)
            return 1
        methods.extend(found)

    print(f"compiled: {len(main_files)} main + {len(test_files)} test files; running {len(methods)} @Test methods")
    classpath = os.pathsep.join((str(BATCH_OUT), str(STUBS), str(STDLIB)))
    command = [str(JAVA), "-cp", classpath, RUNNER_MAIN, *methods]
    try:
        return subprocess.run(command, env=env, text=True).returncode
    except OSError as exc:
        print(f"JVM class runner failed to start: {exc}", file=sys.stderr)
        return 1


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Internal JVM test backends; invoke through scripts/test_local.sh."
    )
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument("--journal", action="store_true", help="run the exact local journal subset")
    modes.add_argument("--class", dest="classes", nargs="+", metavar="TEST_CLASS",
                       help="run all discovered @Test methods from one or more classes")
    args = parser.parse_args(argv)
    if args.journal:
        return run_journal_subset()
    return run_classes(args.classes)


if __name__ == "__main__":
    sys.exit(main())
