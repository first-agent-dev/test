#!/usr/bin/env bash
# The pinned android-emulator-runner parses its `script` input as independent shell lines.
# Keep all shell state and lifecycle handling in this separately invoked Bash process.
set -u

readonly LOGCAT_FILE="artifacts/instrumentation-logcat.txt"
readonly FULL_TEST_SELECTORS=(
  'dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName'
  'dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest'
  'dev.firstagent.androidbypass.acceptance.DpiProxyAcceptanceTest#startProxyWithImportedPresetAndCompleteRealSocksRequest'
  'dev.firstagent.androidbypass.acceptance.DpiConfigAcceptanceTest#rejectMalformedCliLineAndKeepLastGood'
  'dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importBoundedCommunityLineAndShowTypedGroups'
  'dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#importPresetAndNativeDryValidateWithoutStartingListener'
  'dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke'
  'dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries'
  'dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#blockNextCandidateUntilRecoveryCompletes'
)
readonly Q29_DIAGNOSTIC_SELECTORS=(
  'dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats'
)

readonly SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
readonly ADB_EXECUTABLE="${ANDROID_ADB:-adb}"
readonly GATE_PYTHON="${GATE_PYTHON:-$(command -v python3 || command -v python)}"
readonly REPOSITORY_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
if command -v gradle >/dev/null 2>&1; then
  readonly GRADLE_EXECUTABLE="$(command -v gradle)"
elif [[ -x "$REPOSITORY_ROOT/gradlew" ]]; then
  readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/gradlew"
else
  echo "::error::Gradle not found and repository wrapper is not executable"
  exit 127
fi
readonly VPN_FIXTURE_READY="artifacts/vpn-http-fixture.ready"
readonly VPN_FIXTURE_LOG="artifacts/vpn-http-fixture.log"
readonly GRADLE_LOG_FILE="artifacts/android-acceptance-gradle.log"
readonly TEST_PROFILE="${ANDROID_ACCEPTANCE_PROFILE:-full}"
case "$TEST_PROFILE" in
  full)
    selected_selectors=("${FULL_TEST_SELECTORS[@]}")
    profile_description="FULL acceptance gate: all 18 required selectors."
    ;;
  q29-diagnostic)
    selected_selectors=("${Q29_DIAGNOSTIC_SELECTORS[@]}")
    profile_description="NON-GATING Q29 diagnostic subset: 3 selectors; not Android acceptance."
    ;;
  *)
    printf '::error::Unsupported ANDROID_ACCEPTANCE_PROFILE=%s (allowed: full, q29-diagnostic)\n' "$TEST_PROFILE"
    exit 2
    ;;
esac
printf '::notice title=Android test scope::%s\n' "$profile_description"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf -- '- **Test scope:** %s\n' "$profile_description" >> "$GITHUB_STEP_SUMMARY"
fi
if [[ "$TEST_PROFILE" == "q29-diagnostic" ]]; then
  printf '::warning::This manually dispatched focused diagnostic is NON-GATING and is not Android acceptance.\n'
fi

mkdir -p "$(dirname "$LOGCAT_FILE")"
rm -f "$VPN_FIXTURE_READY"
"$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" logcat -b main -b system -b crash -v brief > "$LOGCAT_FILE" 2>&1 &
logcat_pid=$!
"$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/vpn_http_fixture.py" --ready-file "$VPN_FIXTURE_READY" > "$VPN_FIXTURE_LOG" 2>&1 &
vpn_fixture_pid=$!
cleanup() {
  local status=$?
  kill "$vpn_fixture_pid" "$logcat_pid" 2>/dev/null || true
  wait "$vpn_fixture_pid" 2>/dev/null || true
  wait "$logcat_pid" 2>/dev/null || true
  rm -f "$VPN_FIXTURE_READY"
  return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

fixture_ready=false
for _ in {1..50}; do
  if [[ -s "$VPN_FIXTURE_READY" ]]; then
    fixture_ready=true
    break
  fi
  if ! kill -0 "$vpn_fixture_pid" 2>/dev/null; then
    cat "$VPN_FIXTURE_LOG"
    echo "::error::VPN HTTP fixture exited before becoming ready"
    exit 1
  fi
  sleep 0.1
done
if [[ "$fixture_ready" != true ]]; then
  cat "$VPN_FIXTURE_LOG"
  echo "::error::VPN HTTP fixture did not become ready within 5 seconds"
  exit 1
fi

if ! fixture_response=$(curl --fail --silent --show-error --max-time 2 "http://127.0.0.1:18080/vpn-check"); then
  echo "::error::VPN HTTP fixture failed its local host-side GET preflight"
  exit 1
fi
if [[ "$fixture_response" != "vpn-fixture-ok" ]]; then
  printf '::error::VPN HTTP fixture returned an unexpected body: %s\n' "$fixture_response"
  exit 1
fi

capture_emulator_fixture_network_diagnostics() {
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local route tcp_status tcp_output
  route=$(timeout --signal=TERM --kill-after=2s 10s "$ADB_EXECUTABLE" -s "$serial" shell ip route get 10.0.2.2 2>&1 || true)
  set +e
  tcp_output=$(timeout --signal=TERM --kill-after=2s 10s "$ADB_EXECUTABLE" -s "$serial" shell 'toybox nc -w 3 10.0.2.2 18080' </dev/null 2>&1)
  tcp_status=$?
  set -e
  printf 'Emulator shell route to fixture host: %s\n' "${route:-<no route output>}"
  printf 'Emulator shell TCP connect to 10.0.2.2:18080: exit=%s output=%s\n' "$tcp_status" "${tcp_output:-<no output>}"
  local summary
  summary=$(printf 'route=%s; tcp-exit=%s; tcp-output=%s' "${route:-none}" "$tcp_status" "${tcp_output:-none}" | tr '\n' ' ' | sed 's/%/%25/g; s/\r/%0D/g')
  printf '::notice title=Emulator fixture network diagnostic::%s\n' "$summary"
}

capture_resource_pressure_diagnostics() {
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local output="artifacts/emulator-resource-pressure.txt"
  mkdir -p "$(dirname "$output")"
  {
    printf '%s\n' 'Bounded emulator ANR and CPU/memory/I/O pressure snapshot after instrumentation'
    printf '\n%s\n' '--- dumpsys activity lastanr ---'
    timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE" -s "$serial" shell dumpsys activity lastanr 2>&1 | tail -n 100 || true
    printf '\n%s\n' '--- /proc/pressure/cpu ---'
    timeout --signal=TERM --kill-after=2s 5s "$ADB_EXECUTABLE" -s "$serial" shell cat /proc/pressure/cpu 2>&1 | head -n 20 || true
    printf '\n%s\n' '--- /proc/pressure/memory ---'
    timeout --signal=TERM --kill-after=2s 5s "$ADB_EXECUTABLE" -s "$serial" shell cat /proc/pressure/memory 2>&1 | head -n 20 || true
    printf '\n%s\n' '--- /proc/pressure/io ---'
    timeout --signal=TERM --kill-after=2s 5s "$ADB_EXECUTABLE" -s "$serial" shell cat /proc/pressure/io 2>&1 | head -n 20 || true
    printf '\n%s\n' '--- dumpsys cpuinfo ---'
    timeout --signal=TERM --kill-after=2s 10s "$ADB_EXECUTABLE" -s "$serial" shell dumpsys cpuinfo 2>&1 | head -n 80 || true
    printf '\n%s\n' '--- top snapshot ---'
    timeout --signal=TERM --kill-after=2s 10s "$ADB_EXECUTABLE" -s "$serial" shell top -b -n 1 2>&1 | head -n 80 || true
  } | tee "$output"
}

capture_window_focus_diagnostics() {
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local output="artifacts/window-focus-diagnostics.txt"
  mkdir -p "$(dirname "$output")"
  {
    printf '%s\n' 'Android activity/window focus snapshot before emulator teardown'
    printf '\n%s\n' '--- dumpsys window (focus/window state) ---'
    timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE" -s "$serial" shell dumpsys window 2>&1 \
      | grep -Ei -C 2 'mCurrentFocus|mFocusedApp|focusedWindow|focus.*window|window.*focus|isInteractive|screenState' \
      | tail -n 100 || true
    printf '\n%s\n' '--- dumpsys activity activities (resumed/top activity) ---'
    timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE" -s "$serial" shell dumpsys activity activities 2>&1 \
      | grep -Ei -C 2 'mResumedActivity|topResumedActivity|ResumedActivity|Resumed:' \
      | tail -n 80 || true
    printf '\n%s\n' '--- dumpsys input (focused input window) ---'
    timeout --signal=TERM --kill-after=2s 15s "$ADB_EXECUTABLE" -s "$serial" shell dumpsys input 2>&1 \
      | grep -Ei -C 2 'FocusedWindow|focused window|focusedApplication|mFocused' \
      | tail -n 80 || true
  } | tee "$output"
}

selector_csv=$(IFS=,; printf '%s' "${selected_selectors[*]}")
selector_argument="-Pandroid.testInstrumentationRunnerArguments.class=$selector_csv"
test_started_at=$SECONDS
if timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE" --no-daemon :app:connectedDebugAndroidTest "$selector_argument" > "$GRADLE_LOG_FILE" 2>&1; then
  cat "$GRADLE_LOG_FILE"
  gradle_status=0
else
  gradle_status=$?
  cat "$GRADLE_LOG_FILE"
  "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/summarize_gradle_failure.py" "$GRADLE_LOG_FILE"
fi
command_seconds=$((SECONDS - test_started_at))
printf 'connectedDebugAndroidTest command wall time: %ss\n' "$command_seconds"
if [[ "$TEST_PROFILE" == "q29-diagnostic" || "$gradle_status" -ne 0 ]]; then
  capture_resource_pressure_diagnostics
fi
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf -- '- `connectedDebugAndroidTest` wall time: %ss\n' "$command_seconds" >> "$GITHUB_STEP_SUMMARY"
fi
if [[ "$gradle_status" -ne 0 ]]; then
  printf '%s\n' 'VPN HTTP fixture request log (host preflight plus any emulator requests):'
  cat "$VPN_FIXTURE_LOG" 2>/dev/null || true
  fixture_log_summary=$(tail -n 10 "$VPN_FIXTURE_LOG" 2>/dev/null | tr '\n' ' ' | sed 's/%/%25/g; s/\r/%0D/g')
  printf '::notice title=VPN HTTP fixture request log::%s\n' "$fixture_log_summary"
  capture_emulator_fixture_network_diagnostics
  capture_window_focus_diagnostics
fi
exit "$gradle_status"
