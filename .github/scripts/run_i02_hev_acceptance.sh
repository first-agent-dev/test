#!/usr/bin/env bash
# STEP-I02-2.0 runtime HEV mutations are recorded complete in ledger E194.
# Do not spend four extra connected-test sessions before the active VPN gate;
# preserve the unchanged VPN mutation sequence and strict full selector gate.
set -euo pipefail

gate_python="${GATE_PYTHON:-}"
if [[ -z "$gate_python" ]]; then
    for candidate in "$(command -v python3 2>/dev/null || true)" "$(command -v python 2>/dev/null || true)"; do
        [[ -n "$candidate" ]] || continue
        if "$candidate" -c 'import sys' >/dev/null 2>&1; then gate_python="$candidate"; break; fi
    done
elif ! "$gate_python" -c 'import sys' >/dev/null 2>&1; then
    printf 'SETUP_ERROR[python]: selected executable failed its import probe: %s\\n' "$gate_python"
    exit 2
fi
if [[ -z "$gate_python" ]]; then
    printf 'SETUP_ERROR[python]: no executable Python interpreter found on PATH\\n'
    exit 2
fi
readonly gate_python
if [[ "${ANDROID_LOG_BUNDLE_MANAGED:-}" != "1" ]]; then
    exec "$gate_python" .github/scripts/run_test_with_logs.py -- bash "$0" "$@"
fi
readonly adb_executable="${ANDROID_ADB:-adb}"
readonly sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk_root" || ! -d "$sdk_root" ]]; then
    printf '::error title=Android SDK setup::Gradle cannot run: SDK path is missing or not a directory (ANDROID_HOME=%s, ANDROID_SDK_ROOT=%s)\n' "${ANDROID_HOME:-<unset>}" "${ANDROID_SDK_ROOT:-<unset>}"
    exit 2
fi
echo "Android SDK visible to full gate: $sdk_root"

readonly emulator_serial="${ANDROID_SERIAL:-emulator-5554}"
if ! timeout --signal=TERM --kill-after=10s 120s "$adb_executable" -s "$emulator_serial" wait-for-device; then
    echo "::error title=Android target-device preflight::Selected device ${emulator_serial} is unavailable"
    exit 1
fi
if ! "$gate_python" .github/scripts/android_target_state.py --adb "$adb_executable" --serial "$emulator_serial" --require-only-online-device; then
    exit 1
fi

# sys.boot_completed is necessary but not sufficient on API 37: Android can
# still be dispatching boot-completed receivers when the UI test launches.
# Wait for the framework broadcast queues to drain without weakening tests.
echo "Waiting up to 120s for Android boot broadcasts to become idle on ${emulator_serial}"
timeout --signal=TERM --kill-after=10s 120s \
    "$adb_executable" -s "${emulator_serial}" shell am wait-for-broadcast-idle

echo "Android boot broadcast queues are idle; starting VPN mutation gate"
"$gate_python" .github/scripts/run_vpn_acceptance_mutations.py --no-publish-logs --adb "$adb_executable"
"$gate_python" .github/scripts/run_candidate_data_mutations.py --adb "$adb_executable"
"$gate_python" .github/scripts/run_candidate_recovery_mutations.py --adb "$adb_executable"
exec bash .github/scripts/run_android_acceptance.sh
