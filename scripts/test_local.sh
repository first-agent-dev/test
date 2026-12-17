#!/usr/bin/env bash
# Local gate in one command: python suites (discover) + mypy + JVM subset tests.
# Prints a single verdict line for the final analysis.
set -euo pipefail
cd "$(dirname "$0")/.."

if [ ! -x /tmp/mypyenv/bin/python ]; then
  echo "TOOLCHAIN MISSING — run ./scripts/restore.sh first (it rebuilds /tmp env)."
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
JVM_OUT=$(./scripts/run_local_journal_tests.sh 2>&1) || { echo "$JVM_OUT"; echo "JVM SUBSET FAILED"; exit 1; }
echo "$JVM_OUT" | grep -E "^PASS|^FAIL|^TOTAL"

echo "LOCAL GATE OK"
