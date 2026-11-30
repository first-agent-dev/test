#!/usr/bin/env bash
set -uo pipefail

readonly LOG_FILE="${GRADLE_DIAGNOSTICS_LOG:-${RUNNER_TEMP:-${TMPDIR:-/tmp}}/android-gradle-build.log}"
mkdir -p "$(dirname "$LOG_FILE")"

gradle "$@" --console=plain >"$LOG_FILE" 2>&1
gradle_status=$?
if [[ "$gradle_status" -ne 0 ]]; then
  diagnostic_python="${GATE_PYTHON:-}"
  if [[ -z "$diagnostic_python" ]]; then
    for candidate in "$(command -v python3 2>/dev/null || true)" "$(command -v python 2>/dev/null || true)"; do
      [[ -n "$candidate" ]] || continue
      if "$candidate" -c 'import sys' >/dev/null 2>&1; then diagnostic_python="$candidate"; break; fi
    done
  elif ! "$diagnostic_python" -c 'import sys' >/dev/null 2>&1; then
    diagnostic_python=""
  fi
  if [[ -n "$diagnostic_python" ]]; then
    "$diagnostic_python" .github/scripts/summarize_gradle_failure.py "$LOG_FILE" || true
  else
    printf 'Gradle failed with exit %s; Python diagnostics unavailable (no interpreter passed execution probe). Log: %s\\n' "$gradle_status" "$LOG_FILE" >&2
  fi
fi
exit "$gradle_status"
