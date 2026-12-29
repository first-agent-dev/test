#!/usr/bin/env python3
"""Internal JVM backends used by scripts/test_local.sh.

Compiles the requested test classes with the main files they reach and runs them.
The full local gate always runs GATE_CLASSES.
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
STDLIB = pathlib.Path("/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar")
JDK = pathlib.Path("/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime")
JAVA = JDK / "bin/java"
RUNNER = WS / "scripts/local_jvm/stubs/TestRunner.kt"
RUNNER_MAIN = "dev.firstagent.androidbypass.acceptance.TestRunnerKt"
sys.path.insert(0, str(WS / ".github" / "scripts"))
from summarize_jvm_test_results import discover_source_test_methods  # noqa: E402

UNRESOLVED = re.compile(r"unresolved reference '?([A-Za-z_][A-Za-z0-9_]*)'?")

# The part of the JVM suite that runs in every full local gate: the relay with real sockets, its journal, the
# engine copies, the owner of all engine operations, the strategy check, and the list of allowed Android tests. CI runs the whole suite.
GATE_CLASSES = (
    "RelayTest", "ServiceHostsTest", "EnginePortsTest", "EngineOrchestratorTest", "TestLayerHygieneTest",
    "ConnectionJournalTest", "ConnectionSummaryTest", "StallDetectorTest", "TcpStateTest",
    "CheckRunTest", "CheckScheduleTest", "CheckTargetsTest", "LabEngineTest", "StrategyChecksTest", "NextShortlistTest",
    "ServiceHealthTest", "ProposalTest",
    "LabStatusTest", "LabReportTest", "LabCheckBodyTest", "LabDisclosureTest", "ControlEndpointsTest",
    "EngineReadinessTest",
    # SLICE-I07-19 (R-1): every Tg* witness and every closed-defect seam test runs in the local gate,
    # except classes driving a real OkHttp loopback runtime (see GATE_EXCLUDED) — the local stub
    # client cannot execute calls, and Maven Central is unreachable from the sandbox, so those
    # stay CI-backed with an explicit reason instead of pretending to run.
    "TgBridgeLoopbackTest", "TgConfigAndLinkTest", "TgControllerTest",
    "TgDialBudgetTest", "TgFrontingTest", "TgJournalTest", "TgLogCensorTest",
    "TgNetworkGenerationTrackerTest", "TgTransportFallbackTest", "TgWsPoolTest",
    # The TG witnesses of the rc5-rc9 defect batches: they run on the stub client (no real sockets),
    # so they belong in the local gate exactly like the ones above.
    "TgAdmissionTest", "TgConfigLoadTest", "TgDiagnosticsJournalTest", "TgInitTimeoutTest",
    "TgNetworkResetPolicyTest", "TgRejectShapeTest", "TgRouteCooldownTest", "TgSessionPoolTest",
    "TgSilentPostTest", "TgDomainProofTest", "TgObservabilityTest",
    # rc16: the busy-start decision and the honest-stop policy are pure - they belong here.
    "TgBusyStartTest", "TgRunLifecycleTest",
    # rc17: the rejected-pump cleanup witness runs on the stub client and a real loopback pair.
    "TgPumpRejectionTest",
    # SLICE-I07-23 (INV19): the storm policy and the session tarpit wiring run on the stub client.
    "TgStormPolicyTest", "TgRelaySessionStormTest", "TgCollisionPolicyTest",
    "LabCheckBindingTest", "LabSettingsTest", "DomainSetStoreTest", "PoolLadderPortTest",
    "StrategySnapshotTest", "FeedbackHistoryLogTest",
)

# SLICE-I07-19 (R-1): every other test class under app/src/test is excluded EXPLICITLY, with the reason.
# CI runs the whole suite; a pin (test_plan_consistency) fails if a class drifts out of gate+excluded.
GATE_EXCLUDED = {
    "AppContainerTest": "subset: app-wiring contract, CI-only",
    "ApplicationIdentityTest": "subset: identity contract, CI-only",
    "AttemptGateTest": "subset: pacing contract, CI-only",
    "ByedpiConfigurationTest": "subset: config codec, CI-only",
    "ByedpiHostlistTest": "subset: config codec, CI-only",
    "ByedpiCliImporterTest": "subset: config codec, CI-only",
    "ByeDpiSettingsPanelTest": "subset: UI contract, CI-only",
    "ContourShadePolicyTest": "subset: UI contract, CI-only",
    "ContourShadeSyncSecurityTest": "subset: UI contract, CI-only",
    "DpiFeedbackStoreTest": "subset: store contract, CI-only",
    "DpiStrategyLadderTest": "subset: ladder contract, CI-only",
    "EmptySelectionNoticeTest": "subset: UI contract, CI-only",
    "EngineRunContextTest": "subset: engine-lifecycle contract, CI-only",
    "EngineStatusProjectionTest": "subset: engine-lifecycle contract, CI-only",
    "EngineStopAckCorrelationTest": "subset: engine-lifecycle contract, CI-only",
    "EngineStopTransitionTest": "subset: engine-lifecycle contract, CI-only",
    "EngineVpnSurvivalTest": "subset: engine-lifecycle contract, CI-only",
    "HevTunnelAttributionTest": "subset: engine-lifecycle contract, CI-only",
    "HevVpnConfigTest": "subset: engine-lifecycle contract, CI-only",
    "LifecycleOutcomeStoreTest": "subset: store contract, CI-only",
    "MtprotoMsgSplitterTest": "subset: codec contract, CI-only",
    "MtprotoObf2Test": "subset: codec contract, CI-only",
    "NumberingTest": "subset: misc contract, CI-only",
    "PresetStoreTest": "subset: store contract, CI-only",
    "RunJournalTest": "subset: store contract, CI-only",
    "SessionStateStoreTest": "subset: store contract, CI-only",
    "SettingsErrorTextTest": "subset: misc contract, CI-only",
    "SettingsMergeUiTest": "subset: UI contract, CI-only",
    "ShadeActionRouterTest": "subset: UI contract, CI-only",
    "ShadeRenderGateTest": "subset: UI contract, CI-only",
    "ShadeSettleTest": "subset: UI contract, CI-only",
    "ShellObservationPolicyTest": "subset: misc contract, CI-only",
    "StrategyPoolUiTest": "subset: UI contract, CI-only",
    "UserStrategyListStoreTest": "subset: store contract, CI-only",
    "VoteGuardTest": "subset: misc contract, CI-only",
    "VpnLifecycleTransitionTest": "subset: engine-lifecycle contract, CI-only",
    "VpnStartGateTest": "subset: engine-lifecycle contract, CI-only",
    "WsRankingRemovedTest": "subset: misc contract, CI-only",
    "TgAttemptTelemetryTest": "real-OkHttp loopback runtime required (stub client cannot execute calls); CI-only",
    "TgH2ValidationTest": "real-OkHttp loopback runtime required (stub client cannot execute calls); CI-only",
    "TgRouteHealthIsolationTest": "real-OkHttp loopback runtime required (stub client cannot execute calls); CI-only",
    "TgSessionOutcomeTest": "real-OkHttp loopback runtime required (stub client cannot execute calls); CI-only",
}


def runtime_env() -> dict[str, str]:
    env = dict(os.environ)
    env["JAVA_HOME"] = str(JDK)
    env["PATH"] = f"{JDK / 'bin'}:{env.get('PATH', '')}"
    # The kotlinc launcher defaults to -Xmx512M; a closure compile is GC-heavy and
    # the widening rounds recompile the accumulated set, so give the compiler room.
    env.setdefault("JAVA_OPTS", "-Xmx2g")
    return env


# AOT cache for the short-lived kotlinc JVMs (JEP 483): every widening round pays the
# ~3 s compiler startup again. One record+create training per toolchain (keyed by the
# compiler jar's size/mtime) lets later rounds load pre-linked classes. Best-effort:
# any failure leaves compiles plain, and an AOT-signature failure invalidates the cache.
AOT_DIR = pathlib.Path("/tmp/ktdl-aot")
AOT_CACHE = AOT_DIR / "kotlinc.aot"
AOT_KEY = AOT_DIR / "kotlinc.key"


def _aot_key() -> str:
    lib = KC.parent.parent / "lib"
    try:
        parts = [f"{p.name}:{p.stat().st_size}:{p.stat().st_mtime_ns}" for p in sorted(lib.glob("*.jar"))]
        return "|".join(parts) + f" java:{JAVA.stat().st_mtime_ns}"
    except OSError:
        return ""


def _aot_ready() -> bool:
    key = _aot_key()
    try:
        return bool(key) and AOT_CACHE.exists() and AOT_KEY.read_text(encoding="utf-8") == key
    except OSError:
        return False


def _aot_train(command: list[str], env: dict[str, str]) -> None:
    try:
        AOT_DIR.mkdir(parents=True, exist_ok=True)
        record = str(AOT_DIR / "kotlinc.record")
        base = env.get("JAVA_OPTS", "")
        for suffix in (
            f"-XX:AOTMode=record -XX:AOTConfiguration={record}",
            f"-XX:AOTMode=create -XX:AOTConfiguration={record} -XX:AOTCacheOutput={AOT_CACHE}",
        ):
            run_env = dict(env)
            run_env["JAVA_OPTS"] = (base + " " + suffix).strip()
            subprocess.run(command, capture_output=True, text=True, env=run_env, timeout=900)
        if AOT_CACHE.exists():
            AOT_KEY.write_text(_aot_key(), encoding="utf-8")
    except Exception:
        pass  # plain compiles remain correct; the cache is only an accelerator


def _aot_invalidate() -> None:
    AOT_CACHE.unlink(missing_ok=True)
    AOT_KEY.unlink(missing_ok=True)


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


TOPLEVEL_FUN_OR_VAL = r"(?:internal |private |public )?(?:fun|val|var)\s+{sym}\b"


def find_toplevel_declaration(sym: str) -> pathlib.Path | None:
    """A top-level `fun`/`val`/`var` named [sym] in the main sources.

    The closure used to resolve a lowercase symbol only through a FILE named after it, so a
    top-level function like `userStrategyId` or `strategyHashOf` was never pulled in and every
    test touching it stalled — the class compiled and passed in CI but not locally.
    """
    pattern = re.compile("^" + TOPLEVEL_FUN_OR_VAL.format(sym=re.escape(sym)), re.M)
    for f in sorted(MAIN.rglob("*.kt")):
        try:
            txt = f.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        if pattern.search(txt):
            return f
    return None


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

def compile_closure(test_files: list[pathlib.Path]) -> tuple[bool, str, set[pathlib.Path]]:
    """Compile the given test files with the main files their symbols reach.

    Returns (ok, last compiler stderr, main files pulled in). The caller decides what a
    stalled closure means — running tests and the closure gate read it differently.
    """
    env = runtime_env()
    shutil.rmtree(BATCH_OUT, ignore_errors=True)  # stale classes from a previous closure must not leak into the run
    BATCH_OUT.mkdir(parents=True, exist_ok=True)


    main_files: set[pathlib.Path] = set()
    included: set[pathlib.Path] = set(test_files)
    skipped: set[str] = set()
    last_err = ""

    aot = _aot_ready()
    if not aot:
        probe = [str(KC), "-nowarn", "-cp", str(STUBS), "-d", str(BATCH_OUT)]
        probe.extend(str(f) for f in sorted(included))
        probe.append(str(RUNNER))
        _aot_train(probe, env)
        aot = _aot_ready()
    for _ in range(30):
        command = [str(KC), "-nowarn", "-cp", str(STUBS), "-d", str(BATCH_OUT)]
        command.extend(str(f) for f in sorted(main_files | included))
        command.append(str(RUNNER))
        round_env = env
        if aot:
            round_env = dict(env)
            round_env["JAVA_OPTS"] = (env.get("JAVA_OPTS", "") + f" -XX:AOTCache={AOT_CACHE}").strip()
        try:
            result = subprocess.run(command, capture_output=True, text=True, env=round_env)
        except OSError as exc:
            print(f"JVM compiler failed to start: {exc}", file=sys.stderr)
            return False, f"JVM compiler failed to start: {exc}", main_files
        if result.returncode == 0:
            last_err = ""
            break
        if aot and ("aot" in result.stderr.lower() or "archive" in result.stderr.lower()):
            print("  ! AOT cache rejected by the compiler JVM; invalidated, retrying plain", file=sys.stderr)
            _aot_invalidate()
            aot = False
            continue
        last_err = result.stderr
        added = 0
        for sym in sorted(set(UNRESOLVED.findall(result.stderr))):
            if sym in skipped:
                continue
            definition: pathlib.Path | None
            if not sym[:1].isupper():
                hits = list(MAIN.rglob(f"{sym}.kt"))
                if not hits:
                    found = find_toplevel_declaration(sym)
                    hits = [found] if found else []
                if not hits:
                    skipped.add(sym)
                    continue
                definition = hits[0]
            else:
                definition = find_definition(sym)
            if definition and definition not in main_files and definition not in included:
                main_files.add(definition)
                added += 1
                print(f"  + {definition.relative_to(WS)} (for {sym})", file=sys.stderr)
        if added == 0:
            return False, last_err, main_files
    return (not last_err), last_err, main_files


# --- Closure gate ---------------------------------------------------------------------------
#
# A test file that imports something this repository no longer defines is invisible to
# --jvm-class unless somebody happens to ask for that very class, and invisible to the local gate
# unless the class is in GATE_CLASSES. It surfaces only in CI, as a Kotlin compile error that voids
# the whole JVM run. That is exactly how deleting a production class once left its test behind and
# turned a green change into a red build (E508).
#
# Every symbol a test uses from the product must be imported — tests live in
# `dev.firstagent.androidbypass.acceptance`, the product in `io.github.firstagentdev.byezapret` —
# so "a test imports a name the product no longer has" is decidable from the sources alone, in
# milliseconds, without compiling anything. That is what this gate checks.
#
# Names that only the Android/OkHttp side defines (R, BuildConfig, framework classes) are generated
# or external and are reported as CI-only, never failed: SKILL.md §7 — "Android-framework or
# real-OkHttp classes are CI-only".

PRODUCT_IMPORT = re.compile(r"^import\s+io\.github\.firstagentdev\.byezapret\.([A-Za-z_][A-Za-z0-9_]*)", re.M)
DECLARATION = "(?:class|object|interface|enum\\s+class|fun|val|var)\\s+{sym}\\b"
GENERATED_OR_EXTERNAL = {"BuildConfig", "R"}


MODIFIERS = {
    "public", "internal", "private", "protected", "data", "sealed", "abstract", "open", "value",
    "annotation", "enum", "inner", "inline", "const", "lateinit", "override", "operator", "infix",
    "suspend", "tailrec", "external", "expect", "actual",
}
TYPE_KEYWORDS = {"class", "interface", "object"}
IDENT = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")


def declared_name(line: str) -> str | None:
    """The name a top-level Kotlin declaration introduces, or None.

    Handles the forms this codebase actually uses: `data class X`, `fun interface X`,
    `const val X`, plain `fun X(`, and extension functions such as
    `internal fun Throwable?.isDnsResolutionFailure(` — where the receiver type sits between the
    keyword and the name, which a single regular expression kept getting wrong.
    `fun` itself is deliberately NOT a modifier here: consuming it would leave the plain
    `fun x(` form with no keyword at all. `fun interface X` is read by the function branch, which
    takes the last identifier of the line when there is no parameter list.
    """
    stripped = line.strip()
    if not stripped or line[:1].isspace() or stripped.startswith(("//", "*", "/*", "@")):
        return None
    words = stripped.split()
    index = 0
    while index < len(words) and words[index] in MODIFIERS:
        index += 1
    if index >= len(words):
        return None
    keyword = words[index]
    if keyword in TYPE_KEYWORDS:
        rest = words[index + 1] if index + 1 < len(words) else ""
        found = IDENT.match(rest)
        return found.group(0) if found else None
    if keyword == "fun":
        head = stripped[: stripped.find("(")] if "(" in stripped else stripped
        head = head.split("=")[0]
        names = IDENT.findall(head)
        return names[-1] if len(names) > 1 else None
    if keyword in ("val", "var"):
        rest = words[index + 1] if index + 1 < len(words) else ""
        names = IDENT.findall(rest.split("=")[0])
        return names[-1] if names else None
    return None


def product_symbols() -> set[str]:
    """Every name declared in the production sources."""
    symbols: set[str] = set()
    for f in MAIN.rglob("*.kt"):
        try:
            lines = f.read_text(encoding="utf-8", errors="ignore").splitlines()
        except OSError:
            continue
        for line in lines:
            name = declared_name(line)
            if name:
                symbols.add(name)
    return symbols


def closure_gate() -> int:
    if not require_toolchain():
        return 2
    declared = product_symbols()
    broken: list[tuple[str, list[str]]] = []
    external_only: list[tuple[str, list[str]]] = []
    checked = 0
    for test_file in sorted(TESTROOT.rglob("*Test.kt")):
        try:
            txt = test_file.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        checked += 1
        imported = sorted(set(PRODUCT_IMPORT.findall(txt)))
        missing = [name for name in imported if name not in declared]
        if not missing:
            continue
        unexplained = [n for n in missing if n not in GENERATED_OR_EXTERNAL]
        if unexplained:
            broken.append((test_file.stem, unexplained))
        else:
            external_only.append((test_file.stem, missing))
    print(f"closure gate: {checked} test files checked, {len(external_only)} import generated/external names, {len(broken)} are BROKEN")
    for name, syms in external_only:
        print(f"  CI-ONLY  {name}: {', '.join(syms)} (generated by Gradle, compiled in CI)")
    for name, syms in broken:
        print(f"  BROKEN   {name}: imports {', '.join(syms)} — no production source declares it")
    if broken:
        print("CLOSURE GATE FAILED — a test imports something the product no longer has")
        return 1
    print("CLOSURE GATE OK (CI still compiles and runs the Android-side classes)")
    return 0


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

    ok, last_err, main_files = compile_closure(test_files)
    if not ok:
        print("closure stalled; remaining errors:", file=sys.stderr)
        print("\n".join(e for e in last_err.splitlines() if "error:" in e)[:4000], file=sys.stderr)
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
    modes.add_argument("--gate", action="store_true", help="run the classes of the full local gate")
    modes.add_argument("--class", dest="classes", nargs="+", metavar="TEST_CLASS",
                       help="run all discovered @Test methods from one or more classes")
    modes.add_argument("--closure-gate", action="store_true",
                       help="compile every test class' closure; fail only on names this repo does not define")
    args = parser.parse_args(argv)
    if args.closure_gate:
        return closure_gate()
    return run_classes(list(GATE_CLASSES) if args.gate else args.classes)


if __name__ == "__main__":
    sys.exit(main())
