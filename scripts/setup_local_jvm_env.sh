#!/usr/bin/env bash
# Пересоздание локального JVM-тулчейна (kotlinc + JDK + стабы) после отката /tmp.
# Идемпотентен: повторный запуск только досылает недостающее. Воркспейс = SSOT для стабов.
set -euo pipefail
WS="$(cd "$(dirname "$0")/.." && pwd)"
STUBS_SRC="$WS/scripts/local_jvm/stubs"
KC_DIR=/tmp/ktdl
JDK_DIR=/tmp/jdkdl
STUBS=/tmp/f4stubs

# 1) Kotlin compiler 2.5.0 (npm, официальный пакет JetBrains)
if [ ! -x "$KC_DIR/npmkc/package/bin/kotlinc-jvm" ]; then
  mkdir -p "$KC_DIR/npmkc"
  [ -f "$KC_DIR/kc.tgz" ] || curl -fsSL https://registry.npmjs.org/kotlin-compiler/-/kotlin-compiler-2.5.0.tgz -o "$KC_DIR/kc.tgz"
  tar -xzf "$KC_DIR/kc.tgz" -C "$KC_DIR/npmkc"
fi

# 2) JDK (pypi jdk4py, JRE-рантайм — javac не нужен, стабы на Kotlin)
if [ ! -x "$JDK_DIR/jdk4py_ex/jdk4py/java-runtime/bin/java" ]; then
  mkdir -p "$JDK_DIR"
  [ -n "$(ls "$JDK_DIR"/*.whl 2>/dev/null)" ] || pip download "jdk4py==25.0.5.1" -d "$JDK_DIR" --no-deps -q
  python3 -c "import zipfile,glob; zipfile.ZipFile(glob.glob('$JDK_DIR/*.whl')[0]).extractall('$JDK_DIR/jdk4py_ex')"
  find "$JDK_DIR/jdk4py_ex" -type f \( -name java -o -name keytool -o -name '*.so' \) -exec chmod +x {} +
fi
export JAVA_HOME="$JDK_DIR/jdk4py_ex/jdk4py/java-runtime"
export PATH="$JAVA_HOME/bin:$PATH"

# 3) Стабы (org.json функциональный, SharedPreferences, org.junit) → /tmp/f4stubs/classes
mkdir -p "$STUBS/classes" "$STUBS/out"
if [ ! -f "$STUBS/classes/org/json/JSONObject.class" ] || [ -n "$(find "$STUBS_SRC" -name '*.kt' -newer "$STUBS/classes/org/json/JSONObject.class" 2>/dev/null)" ]; then
  rm -rf "$STUBS/classes" && mkdir -p "$STUBS/classes"
  "$KC_DIR/npmkc/package/bin/kotlinc-jvm" -nowarn -d "$STUBS/classes" \
    $(find "$STUBS_SRC" -name '*.kt' | sort)
fi

# 4) mypy venv (пин как в CI: mypy==2.5.0)
if ! /tmp/mypyenv/bin/python -c "import mypy" 2>/dev/null; then
  python3 -m venv /tmp/mypyenv
  /tmp/mypyenv/bin/pip install --quiet mypy==2.5.0
fi

"$JAVA_HOME/bin/java" -version 2>&1 | head -1
if ! "$KC_DIR/npmkc/package/bin/kotlinc-jvm" -version >/dev/null 2>&1; then
  echo "kotlinc probe FAILED — removing broken extraction; re-run setup to re-download."
  rm -rf "$KC_DIR/npmkc"
  exit 1
fi
echo "TOOLCHAIN OK: kotlinc=$KC_DIR/npmkc/package/bin/kotlinc-jvm stubs=$STUBS/classes"
