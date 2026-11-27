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
  'dev.firstagent.androidbypass.acceptance.DpiPresetAcceptanceTest#rejectIpSetAndUnknownFlagsWithoutChangingActivePreset'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted'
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

selector_csv=$(IFS=,; printf '%s' "${TEST_SELECTORS[*]}")
selector_argument="-Pandroid.testInstrumentationRunnerArguments.class=$selector_csv"
if gradle --no-daemon :app:connectedDebugAndroidTest "$selector_argument"; then
  gradle_status=0
else
  gradle_status=$?
fi
exit "$gradle_status"
