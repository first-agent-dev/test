#!/usr/bin/env bash
# The pinned android-emulator-runner parses its `script` input as independent shell lines.
# Keep all shell state and lifecycle handling in this separately invoked Bash process.
set -u

readonly LOGCAT_FILE="artifacts/instrumentation-logcat.txt"
readonly TEST_SELECTORS=(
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
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnExcludeTelegramAndRelayAndRevoke'
)

mkdir -p "$(dirname "$LOGCAT_FILE")"
adb -s "${ANDROID_SERIAL:-emulator-5554}" logcat -b main -b system -b crash -v brief > "$LOGCAT_FILE" 2>&1 &
logcat_pid=$!
stop_logcat() {
  kill "$logcat_pid" 2>/dev/null || true
  wait "$logcat_pid" 2>/dev/null || true
}
trap stop_logcat EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

capture_window_focus_diagnostics() {
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  printf '%s\n' 'Android activity/window focus snapshot before emulator teardown'
  printf '\n%s\n' '--- dumpsys window (focus/window state) ---'
  timeout --signal=TERM --kill-after=2s 15s adb -s "$serial" shell dumpsys window 2>&1 \
    | grep -Ei -C 2 'mCurrentFocus|mFocusedApp|focusedWindow|focus.*window|window.*focus|isInteractive|screenState' \
    | tail -n 100 || true
  printf '\n%s\n' '--- dumpsys activity activities (resumed/top activity) ---'
  timeout --signal=TERM --kill-after=2s 15s adb -s "$serial" shell dumpsys activity activities 2>&1 \
    | grep -Ei -C 2 'mResumedActivity|topResumedActivity|ResumedActivity|Resumed:' \
    | tail -n 80 || true
  printf '\n%s\n' '--- dumpsys input (focused input window) ---'
  timeout --signal=TERM --kill-after=2s 15s adb -s "$serial" shell dumpsys input 2>&1 \
    | grep -Ei -C 2 'FocusedWindow|focused window|focusedApplication|mFocused' \
    | tail -n 80 || true
}

selector_csv=$(IFS=,; printf '%s' "${TEST_SELECTORS[*]}")
selector_argument="-Pandroid.testInstrumentationRunnerArguments.class=$selector_csv"
test_started_at=$SECONDS
if timeout --signal=TERM --kill-after=30s 25m gradle --no-daemon :app:connectedDebugAndroidTest "$selector_argument"; then
  gradle_status=0
else
  gradle_status=$?
fi
command_seconds=$((SECONDS - test_started_at))
printf 'connectedDebugAndroidTest command wall time: %ss\n' "$command_seconds"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf -- '- `connectedDebugAndroidTest` wall time: %ss\n' "$command_seconds" >> "$GITHUB_STEP_SUMMARY"
fi
if [[ "$gradle_status" -ne 0 ]]; then
  capture_window_focus_diagnostics
fi
exit "$gradle_status"
