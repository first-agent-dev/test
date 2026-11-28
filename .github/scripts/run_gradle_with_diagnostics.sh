#!/usr/bin/env bash
set -uo pipefail

readonly LOG_FILE="${GRADLE_DIAGNOSTICS_LOG:-${RUNNER_TEMP:-${TMPDIR:-/tmp}}/android-gradle-build.log}"
mkdir -p "$(dirname "$LOG_FILE")"

gradle "$@" --console=plain >"$LOG_FILE" 2>&1
gradle_status=$?
if [[ "$gradle_status" -ne 0 ]]; then
  python3 .github/scripts/summarize_gradle_failure.py "$LOG_FILE"
fi
exit "$gradle_status"
