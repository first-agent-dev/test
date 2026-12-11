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
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#immediateRestartAfterStopWaitsForOneShotProcessExit'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#invalidNativeArgumentsNeverReportAccepted'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#readyCallbackCannotOverwriteNewerStopState'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#repeatedStopAfterTerminalGetsFreshAcknowledgement'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke'
  'dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#composeDomainsAndRejectUnsupportedEntries'
  'dev.firstagent.androidbypass.acceptance.DpiDataAcceptanceTest#manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restorePriorStateOnEveryTerminalPath'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#blockNextCandidateUntilRecoveryCompletes'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#endActiveCandidateImmediatelyOnTerminalEngineCallback'
  'dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#corruptRecoveryJournalHoldsErrorWithoutMutatingState'
)
readonly PROCESS_DEATH_PREP_SELECTOR='dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#prepareInterruptedCandidateForProcessDeath'
readonly PROCESS_DEATH_VERIFY_SELECTOR='dev.firstagent.androidbypass.acceptance.DpiRecoveryAcceptanceTest#restoreInterruptedCandidateAfterProcessDeath'
readonly PHASE_RESULTS_ROOT='app/build/i02-acceptance-phases'
readonly MERGED_RESULTS_ROOT='app/build/outputs/androidTest-results/connected/i02-phased'
readonly Q29_DIAGNOSTIC_SELECTORS=(
  'dev.firstagent.androidbypass.acceptance.AppLaunchAcceptanceTest#mainActivityLaunchesAndShowsProductName'
  'dev.firstagent.androidbypass.acceptance.DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort'
  'dev.firstagent.androidbypass.acceptance.DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats'
)

readonly SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
readonly REPOSITORY_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
readonly ADB_EXECUTABLE="${ANDROID_ADB:-adb}"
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
readonly GATE_PYTHON="$gate_python"
if [[ "${ANDROID_LOG_BUNDLE_MANAGED:-}" != "1" ]]; then
  exec "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/run_test_with_logs.py" -- bash "$0" "$@"
fi
if [[ ! -x "$REPOSITORY_ROOT/gradlew" ]]; then
  echo "SETUP_ERROR[gradle]: repository Gradle wrapper is missing or not executable"
  exit 2
fi
readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/gradlew"
readonly VPN_FIXTURE_READY="artifacts/vpn-http-fixture.ready"
readonly VPN_FIXTURE_LOG="artifacts/vpn-http-fixture.log"
readonly GRADLE_LOG_FILE="artifacts/android-acceptance-gradle.log"
readonly TEST_PROFILE="${ANDROID_ACCEPTANCE_PROFILE:-full}"
case "$TEST_PROFILE" in
  full)
    selected_selectors=()
    for selector in "${FULL_TEST_SELECTORS[@]}"; do
      if [[ "$selector" != "$PROCESS_DEATH_PREP_SELECTOR" && "$selector" != "$PROCESS_DEATH_VERIFY_SELECTOR" ]]; then
        selected_selectors+=("$selector")
      fi
    done
    profile_description="FULL acceptance gate: 23 standard selectors plus two host-orchestrated process-recovery selectors."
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

serial="${ANDROID_SERIAL:-emulator-5554}"
if ! timeout --signal=TERM --kill-after=10s 120s "$ADB_EXECUTABLE" -s "$serial" wait-for-device; then
  printf '::error title=Android target-device preflight::Selected device %s did not become available\n' "$serial"
  exit 1
fi
if ! "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/android_target_state.py" --adb "$ADB_EXECUTABLE" --serial "$serial" --require-only-online-device; then
  exit 1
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

run_process_death_instrumentation_phase() {
  local phase="$1"
  local selector="$2"
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local phase_dir="$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/$phase"
  local phase_log="$REPOSITORY_ROOT/artifacts/android-acceptance-$phase.log"
  local phase_status

  mkdir -p "$phase_dir" "$(dirname "$phase_log")"
  rm -f "$phase_dir"/TEST-*.xml "$phase_dir/instrumentation-output.txt"
  printf '\n===== Direct Android instrumentation phase: %s =====\n' "$phase" | tee -a "$GRADLE_LOG_FILE"
  printf 'Exact selector: %s\n' "$selector" | tee -a "$GRADLE_LOG_FILE"
  if "$GATE_PYTHON" "$SCRIPT_DIR/run_adb_instrumentation.py" --adb "$ADB_EXECUTABLE" --serial "$serial" --selector "$selector" --phase-dir "$phase_dir"; then
    phase_status=0
  else
    phase_status=$?
    printf '::error title=Direct Android instrumentation phase failed::%s exited %s\n' "$phase" "$phase_status"
  fi
  if [[ -f "$phase_dir/instrumentation-output.txt" ]]; then
    cat "$phase_dir/instrumentation-output.txt" | tee "$phase_log" >> "$GRADLE_LOG_FILE"
  fi
  local -a reports=()
  mapfile -t reports < <(find "$phase_dir" -maxdepth 1 -type f -name 'TEST-*.xml' -print 2>/dev/null | sort)
  if [[ "${#reports[@]}" -eq 0 ]]; then
    printf '::error title=Android instrumentation phase results::%s produced no JUnit XML\n' "$phase"
    return 1
  fi
  return "$phase_status"
}

run_gradle_phase() {
  local phase="$1"
  shift
  local selectors=("$@")
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local phase_dir="$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/$phase"
  local phase_log="$REPOSITORY_ROOT/artifacts/android-acceptance-gradle-$phase.log"
  local phase_capture="$phase_dir/gradle-output.log"
  local selector_csv selector_argument phase_status

  mkdir -p "$phase_dir" "$(dirname "$phase_log")"
  rm -f "$phase_dir"/TEST-*.xml
  rm -f "$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected"/TEST-*.xml
  find "$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected" -type f -name 'TEST-*.xml' -delete 2>/dev/null || true
  selector_csv=$(IFS=,; printf '%s' "${selectors[*]}")
  selector_argument="-Pandroid.testInstrumentationRunnerArguments.class=$selector_csv"

  printf '\n===== Android instrumentation phase: %s =====\n' "$phase" | tee -a "$GRADLE_LOG_FILE"
  printf 'Exact selectors (%s): %s\n' "${#selectors[@]}" "$selector_csv" | tee -a "$GRADLE_LOG_FILE"
  if timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE" --no-daemon :app:connectedDebugAndroidTest "$selector_argument" > "$phase_capture" 2>&1; then
    phase_status=0
  else
    phase_status=$?
    "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/summarize_gradle_failure.py" "$phase_capture" || true
  fi
  cat "$phase_capture" | tee "$phase_log" >> "$GRADLE_LOG_FILE"
  if [[ "$phase_status" -ne 0 ]]; then
    printf '::error title=Android instrumentation phase failed::%s exited %s\n' "$phase" "$phase_status"
  fi

  local -a reports=()
  mapfile -t reports < <(find "$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected" -type f -name 'TEST-*.xml' -print 2>/dev/null | sort)
  if [[ "${#reports[@]}" -eq 0 ]]; then
    printf '::error title=Android instrumentation phase results::%s produced no JUnit XML\n' "$phase"
    return 1
  fi
  local report
  for report in "${reports[@]}"; do
    cp -- "$report" "$phase_dir/$(basename "$report")"
  done
  return "$phase_status"
}

capture_failure_diagnostics() {
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  capture_resource_pressure_diagnostics
  printf '%s\n' 'VPN HTTP fixture request log (host preflight plus any emulator requests):'
  cat "$VPN_FIXTURE_LOG" 2>/dev/null || true
  local fixture_log_summary
  fixture_log_summary=$(tail -n 10 "$VPN_FIXTURE_LOG" 2>/dev/null | tr '\n' ' ' | sed 's/%/%25/g; s/\r/%0D/g')
  printf '::notice title=VPN HTTP fixture request log::%s\n' "$fixture_log_summary"
  capture_emulator_fixture_network_diagnostics
  capture_window_focus_diagnostics
}

: > "$GRADLE_LOG_FILE"
rm -rf "$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT" "$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT"
mkdir -p "$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT"
readonly CONNECTED_RESULTS_ROOT="$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected"
mkdir -p "$CONNECTED_RESULTS_ROOT"

test_started_at=$SECONDS
overall_status=0
if [[ "$TEST_PROFILE" == "q29-diagnostic" ]]; then
  if run_gradle_phase q29-diagnostic "${selected_selectors[@]}"; then
    :
  else
    overall_status=$?
  fi
else
  if run_gradle_phase full "${selected_selectors[@]}"; then
    :
  else
    overall_status=$?
  fi

  prep_status=0
  app_apk="${ANDROID_ACCEPTANCE_APP_APK:-$REPOSITORY_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
  test_apk="${ANDROID_ACCEPTANCE_TEST_APK:-$REPOSITORY_ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}"
  if [[ ! -f "$app_apk" || ! -f "$test_apk" ]]; then
    printf '::error title=Process-death recovery handoff::Debug app or instrumentation APK is missing; cannot run persistent-data handoff\n'
    prep_status=1
  elif ! "$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" install -r "$app_apk" || ! "$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" install -r "$test_apk"; then
    printf '::error title=Process-death recovery handoff::Could not install debug APKs for host-owned instrumentation phases\n'
    prep_status=1
  elif run_process_death_instrumentation_phase recovery-prepare "$PROCESS_DEATH_PREP_SELECTOR"; then
    printf '%s\n' 'PASS: candidate is journaled and active; direct instrumentation leaves app data installed for the process-death handoff.'
  else
    prep_status=$?
  fi
  if [[ "$prep_status" -ne 0 && "$overall_status" -eq 0 ]]; then
    overall_status=$prep_status
  fi

  if [[ "$prep_status" -eq 0 ]]; then
    if "$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" shell am force-stop io.github.firstagentdev.byezapret; then
      printf '%s\n' 'PASS: host force-stopped the target app after the preparation instrumentation process exited.'
      if "$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" shell pm path io.github.firstagentdev.byezapret >/dev/null && run_process_death_instrumentation_phase recovery-verify "$PROCESS_DEATH_VERIFY_SELECTOR"; then
        :
      else
        verify_status=$?
        if [[ "$overall_status" -eq 0 ]]; then
          overall_status=${verify_status:-1}
        fi
      fi
    else
      printf '::error title=Process-death recovery handoff::adb force-stop failed; verifier will not run\n'
      if [[ "$overall_status" -eq 0 ]]; then
        overall_status=1
      fi
    fi
  else
    printf '::error title=Process-death recovery handoff::prepare selector failed; verifier is not run\n'
    "$ADB_EXECUTABLE" -s "${ANDROID_SERIAL:-emulator-5554}" shell am force-stop io.github.firstagentdev.byezapret >/dev/null 2>&1 || true
  fi

  phase_reports=("$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/full"/TEST-*.xml "$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/recovery-prepare"/TEST-*.xml "$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/recovery-verify"/TEST-*.xml)
  report_args=()
  for report in "${phase_reports[@]}"; do
    [[ -f "$report" ]] && report_args+=("$report")
  done
  if [[ "${#report_args[@]}" -eq 0 ]]; then
    printf '::error title=Android instrumentation results::No phase JUnit XML was captured\n'
    if [[ "$overall_status" -eq 0 ]]; then
      overall_status=1
    fi
  else
    merged_report="$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT/TEST-i02-phased.xml"
    if ! "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/merge_android_test_results.py" --output "$merged_report" "${report_args[@]}"; then
      if [[ "$overall_status" -eq 0 ]]; then
        overall_status=1
      fi
    else
      export ANDROID_TEST_RESULTS_ROOT="$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT"
      if [[ -n "${GITHUB_ENV:-}" ]]; then
        printf 'ANDROID_TEST_RESULTS_ROOT=%s\n' "$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT" >> "$GITHUB_ENV"
      fi
      if ! "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/summarize_android_test_results.py" "$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT"; then
        if [[ "$overall_status" -eq 0 ]]; then
          overall_status=1
        fi
      fi
    fi
  fi
fi

command_seconds=$((SECONDS - test_started_at))
printf 'Android instrumentation phases wall time: %ss\n' "$command_seconds"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf -- '- Android instrumentation phases wall time: %ss\n' "$command_seconds" >> "$GITHUB_STEP_SUMMARY"
fi
if [[ "$TEST_PROFILE" == "q29-diagnostic" || "$overall_status" -ne 0 ]]; then
  capture_failure_diagnostics
fi
exit "$overall_status"
