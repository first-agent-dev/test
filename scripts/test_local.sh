#!/usr/bin/env bash
# Full local gate by default; explicit JVM-only modes are diagnostic subsets.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
WS="$(cd "$SCRIPT_DIR/.." && pwd)"
JVM_RUNNER="$SCRIPT_DIR/_local_jvm_run.py"

usage() {
  cat <<'USAGE'
Usage:
  ./scripts/test_local.sh
      Full local gate: Python unittest discovery + mypy + exact journal JVM subset.
  ./scripts/test_local.sh --jvm-journal
      Run only the same fixed journal subset used by the full local gate.
  ./scripts/test_local.sh --jvm-class TestClass [TestClass ...]
      Best-effort JVM diagnostic: compile a requested test class closure and run all @Test methods.
      This is not the full local gate and does not prove Android runtime/real OkHttp behavior.
USAGE
}

MODE=full
case "${1-}" in
  "") ;;
  --help|-h)
    if [ "$#" -ne 1 ]; then
      echo "ERROR: --help takes no additional arguments" >&2
      usage >&2
      exit 2
    fi
    usage
    exit 0
    ;;
  --jvm-journal)
    if [ "$#" -ne 1 ]; then
      echo "ERROR: --jvm-journal takes no additional arguments" >&2
      usage >&2
      exit 2
    fi
    MODE=jvm-journal
    ;;
  --jvm-class)
    if [ "$#" -lt 2 ]; then
      echo "ERROR: --jvm-class requires at least one test class" >&2
      usage >&2
      exit 2
    fi
    MODE=jvm-class
    shift
    for class_name in "$@"; do
      if [[ "$class_name" == -* ]]; then
        echo "ERROR: test class names must not be options: $class_name" >&2
        usage >&2
        exit 2
      fi
    done
    ;;
  *)
    echo "ERROR: unsupported test_local arguments: $*" >&2
    usage >&2
    exit 2
    ;;
esac

cd "$WS"

case "$MODE" in
  jvm-journal)
    echo "[JVM JOURNAL SUBSET] exact local subset (not the full local gate)"
    if python3 "$JVM_RUNNER" --journal; then
      echo "JVM JOURNAL SUBSET OK"
      exit 0
    else
      rc=$?
      echo "JVM JOURNAL SUBSET FAILED"
      exit "$rc"
    fi
    ;;
  jvm-class)
    echo "[JVM CLASS DIAGNOSTIC] heuristic closure; not the full local gate"
    if python3 "$JVM_RUNNER" --class "$@"; then
      echo "JVM CLASS DIAGNOSTIC OK (not LOCAL GATE OK)"
      exit 0
    else
      rc=$?
      echo "JVM CLASS DIAGNOSTIC FAILED"
      exit "$rc"
    fi
    ;;
esac

if [ ! -x /tmp/mypyenv/bin/python ]; then
  echo "TOOLCHAIN MISSING — run ./scripts/restore.sh --env-only (or ./scripts/restore.sh for worktree recovery)."
  exit 2
fi

echo "[1/3] python suites (unittest discover)"
PY_OUT=$(cd worklogs/android-dpi-tg-bypass/acceptance/tests \
  && PYTHONPATH=. python3 -m unittest discover 2>&1) || {
  echo "$PY_OUT" | tail -40; echo "PYTHON GATE FAILED (details above)"; exit 1; }
echo "$PY_OUT" | grep -E "^Ran |^OK|^FAILED" | tail -3

echo "[2/3] mypy (--config-file mypy.ini, как в CI)"
MY_OUT=$(/tmp/mypyenv/bin/python -m mypy --config-file mypy.ini 2>&1) || {
  echo "$MY_OUT"; echo "MYPY FAILED (details above)"; exit 1; }
echo "$MY_OUT" | tail -1

echo "[3/3] JVM journal tests (local subset)"
JVM_OUT=$(python3 "$JVM_RUNNER" --journal 2>&1) || { echo "$JVM_OUT"; echo "JVM SUBSET FAILED"; exit 1; }
echo "$JVM_OUT" | grep -E "^PASS|^FAIL|^TOTAL"

echo "LOCAL GATE OK"
