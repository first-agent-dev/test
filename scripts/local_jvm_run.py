#!/usr/bin/env python3
"""Прогон указанных JVM-классов: замыкание зависимостей по ошибкам kotlinc -> компиляция -> все @Test.

Использование: python3 scripts/local_jvm_run.py TestClass1 [TestClass2 ...]
Предусловие: scripts/setup_local_jvm_env.sh (тулчейн + стабы в /tmp).
Правила замыкания: тянем только типовые символы (заглавные) с предпочтением
файла-стема и не-android файлов; android-файлы добавляются только как
последний вариант (иначе closure расползается на весь UI-граф).
"""
import os
import pathlib
import re
import subprocess
import sys

WS = pathlib.Path(__file__).resolve().parent.parent
TESTROOT = WS / "app/src/test"
MAIN = WS / "app/src/main"
KC = "/tmp/ktdl/npmkc/package/bin/kotlinc-jvm"
STUBS = "/tmp/f4stubs/classes"
OUT = "/tmp/f4stubs/batch"
STDLIB = "/tmp/ktdl/npmkc/package/lib/kotlin-stdlib.jar"
JDK = "/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime"
RUNNER = WS / "scripts/local_jvm/stubs/TestRunner.kt"

UNRESOLVED = re.compile(r"unresolved reference '?([A-Za-z_][A-Za-z0-9_]*)'?")


def find_definition(sym: str) -> pathlib.Path | None:
    pat = re.compile(rf"(?:class|object|interface|enum\s+class|fun|val|var)\s+{re.escape(sym)}\b")
    top = re.compile(rf"^(?:internal |private |public )*(?:class|object|interface|enum\s+class|fun|val|var)\s+{re.escape(sym)}\b")
    hits = []
    for root in (MAIN, TESTROOT):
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
    lines = f.read_text(encoding="utf-8").splitlines()
    out = []
    for i, ln in enumerate(lines):
        if "@Test" in ln:
            for j in range(i + 1, min(i + 6, len(lines))):
                m = re.search(r"fun\s+(\w+)\s*\(", lines[j])
                if m:
                    out.append(f"{pkg}.{f.stem}#{m.group(1)}")
                    break
    return out


def main() -> int:
    if not pathlib.Path(f"{STUBS}/org/junit/Assert.class").exists():
        print("stubs missing — run scripts/setup_local_jvm_env.sh first", file=sys.stderr)
        return 2
    classes = sys.argv[1:]
    if not classes:
        print("usage: local_jvm_run.py TestClass...", file=sys.stderr)
        return 2

    env = dict(os.environ, JAVA_HOME=JDK, PATH=f"{JDK}/bin:" + os.environ["PATH"])
    test_files = []
    for c in classes:
        hits = list(TESTROOT.rglob(f"{c}.kt"))
        if len(hits) != 1:
            print(f"expected exactly one {c}.kt, got {len(hits)}", file=sys.stderr)
            return 2
        test_files.append(hits[0])

    # seed: чисто-jvm файлы доменов, к которым относятся тесты (без UI/сервисов)
    prefixes = ("Tg", "Mtproto", "Byedpi", "Hev", "Preset", "DomainSet", "SessionState", "Strategy")
    for f in sorted(MAIN.rglob("*.kt")):
        if f.stem.startswith(prefixes) and "import android." not in f.read_text(encoding="utf-8", errors="ignore"):
            # не тянем файлы, которые тесты не держат напрямую, — seed только домен
            if f.stem.startswith(("Tg", "Mtproto", "Byedpi", "Hev", "Preset")):
                pass

    import shutil
    shutil.rmtree(OUT, ignore_errors=True)  # stale classes from a previous closure must not leak into the run
    pathlib.Path(OUT).mkdir(parents=True, exist_ok=True)

    main_files: set[pathlib.Path] = set()
    included: set[pathlib.Path] = set(test_files)
    skipped: set[str] = set()
    last_err = ""
    for _ in range(30):
        cmd = [KC, "-nowarn", "-cp", STUBS, "-d", OUT] + [str(f) for f in sorted(main_files | included)] + [str(RUNNER)]
        r = subprocess.run(cmd, capture_output=True, text=True, env=env)
        if r.returncode == 0:
            last_err = ""
            break
        last_err = r.stderr
        added = 0
        for sym in sorted(set(UNRESOLVED.findall(r.stderr))):
            if sym in skipped:
                continue
            if not (sym[:1].isupper() or any(p.stem == sym for p in (MAIN / "x").glob("nothing"))):
                # lowercase: только если есть файл-стем
                stem_hit = list(MAIN.rglob(f"{sym}.kt"))
                if not stem_hit:
                    skipped.add(sym)
                    continue
            f = find_definition(sym)
            if f and f not in main_files and f not in included:
                main_files.add(f)
                added += 1
                print(f"  + {f.relative_to(WS)} (for {sym})", file=sys.stderr)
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
    for f in test_files:
        pkg = re.search(r"^package\s+([\w.]+)", f.read_text(encoding="utf-8"), re.M).group(1)
        found = test_methods(f, pkg)
        if not found:
            print(f"FAIL: no @Test methods discovered in {f.name} — refusing a silent zero-run",
                  file=sys.stderr)
            return 1
        methods += found
    print(f"compiled: {len(main_files)} main + {len(test_files)} test files; running {len(methods)} @Test methods")

    cp = f"{OUT}:{STUBS}:{STDLIB}"
    r = subprocess.run([f"{JDK}/bin/java", "-cp", cp,
                        "dev.firstagent.androidbypass.acceptance.TestRunnerKt", *methods],
                       env=env, text=True)
    return r.returncode


if __name__ == "__main__":
    sys.exit(main())
