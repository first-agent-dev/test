#!/usr/bin/env bash
# The pinned android-emulator-runner parses its `script` input as independent shell lines.
# Keep all shell state and lifecycle handling in this separately invoked Bash process.
set -u

readonly LOGCAT_FILE="artifacts/instrumentation-logcat.txt"
readonly PHASE_RESULTS_ROOT='app/build/i02-acceptance-phases'
readonly MERGED_RESULTS_ROOT='app/build/outputs/androidTest-results/connected/i02-phased'
# Android selector profiles, TEST-IDs, and gating metadata live in .github/android-acceptance-manifest.json.
readonly SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
readonly REPOSITORY_ROOT="$(cd -- "$SCRIPT_DIR/../.." && pwd)"
readonly ATTEMPT_JOURNAL_CLI="$SCRIPT_DIR/android_attempt_journal.py"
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
if [[ ! -x "$REPOSITORY_ROOT/scripts/gradle.sh" ]]; then
  echo "SETUP_ERROR[gradle]: project Gradle launcher is missing or not executable"
  exit 2
fi
readonly GRADLE_EXECUTABLE="$REPOSITORY_ROOT/scripts/gradle.sh"
readonly VPN_FIXTURE_READY="artifacts/vpn-http-fixture.ready"
readonly VPN_FIXTURE_LOG="artifacts/vpn-http-fixture.log"
readonly GRADLE_LOG_FILE="artifacts/android-acceptance-gradle.log"
readonly TEST_PROFILE="${ANDROID_ACCEPTANCE_PROFILE:-full}"
readonly ATTEMPT_JOURNAL_PATH="$REPOSITORY_ROOT/artifacts/android-acceptance-attempts-$TEST_PROFILE.jsonl"
export ANDROID_ATTEMPT_JOURNAL="$ATTEMPT_JOURNAL_PATH"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'ANDROID_ATTEMPT_JOURNAL=%s\n' "$ATTEMPT_JOURNAL_PATH" >> "$GITHUB_ENV"
fi
case "$TEST_PROFILE" in
  full|q29-diagnostic) ;;
  *)
    printf '::error::Unsupported ANDROID_ACCEPTANCE_PROFILE=%s (allowed: full, q29-diagnostic)\n' "$TEST_PROFILE"
    exit 2
    ;;
esac
readonly MANIFEST_CLI="$REPOSITORY_ROOT/.github/scripts/android_test_manifest.py"
if ! profile_description=$("$GATE_PYTHON" "$MANIFEST_CLI" --profile "$TEST_PROFILE" --description); then
  printf '::error::Could not load Android acceptance profile `%s` from the execution manifest\n' "$TEST_PROFILE"
  exit 2
fi
if ! selector_output=$("$GATE_PYTHON" "$MANIFEST_CLI" --profile "$TEST_PROFILE" --format selectors); then
  printf '::error::Could not load Android selectors for profile `%s`\n' "$TEST_PROFILE"
  exit 2
fi
mapfile -t selected_selectors <<< "$selector_output"
if [[ "${#selected_selectors[@]}" -eq 0 || -z "${selected_selectors[0]:-}" ]]; then
  printf '::error::Android acceptance manifest profile `%s` has no selectors\n' "$TEST_PROFILE"
  exit 2
fi
printf '::notice title=Android test scope::%s\n' "$profile_description"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then
  printf -- '- **Test scope:** %s\n' "$profile_description" >> "$GITHUB_STEP_SUMMARY"
fi
if [[ "$TEST_PROFILE" != "full" ]]; then
  printf '::warning::This manually dispatched focused diagnostic profile `%s` is NON-GATING and is not Android acceptance.\n' "$TEST_PROFILE"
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

prepare_app_notifications() {
  local serial="$1"
  local apk="${ANDROID_ACCEPTANCE_APP_APK:-$REPOSITORY_ROOT/app/build/outputs/apk/debug/app-debug.apk}"
  local output

  if [[ ! -f "$apk" ]]; then
    printf '::error title=Android notification pre-grant::Prebuilt app APK is missing: %s\n' "$apk"
    return 1
  fi
  if ! output=$(timeout --signal=TERM --kill-after=5s 60s "$ADB_EXECUTABLE" -s "$serial" install -r "$apk" 2>&1); then
    printf '::error title=Android notification pre-grant::Could not install app APK before selector: %s\n' "${output:-<no adb output>}"
    return 1
  fi
  printf 'Android app install before selector: %s\n' "${output:-Success}"

  if ! output=$(timeout --signal=TERM --kill-after=5s 30s "$ADB_EXECUTABLE" -s "$serial" shell pm grant io.github.firstagentdev.byezapret android.permission.POST_NOTIFICATIONS 2>&1); then
    printf '::error title=Android notification pre-grant::Could not grant POST_NOTIFICATIONS before selector: %s\n' "${output:-<no adb output>}"
    return 1
  fi
  printf 'Android POST_NOTIFICATIONS grant before selector: %s\n' "${output:-Success}"
}

append_attempt_event() {
  local journal_path="$1"
  local event_type="$2"
  local phase="$3"
  shift 3
  "$GATE_PYTHON" "$ATTEMPT_JOURNAL_CLI" "$journal_path" "$event_type" \
    --profile "$TEST_PROFILE" --phase "$phase" "$@"
}

run_gradle_phase() {
  local phase="$1"
  shift
  local selectors=("$@")
  local serial="${ANDROID_SERIAL:-emulator-5554}"
  local phase_dir="$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/$phase"
  local phase_log="$REPOSITORY_ROOT/artifacts/android-acceptance-gradle-$phase.log"
  local phase_capture="$phase_dir/gradle-output.log"
  local attempt_journal="$REPOSITORY_ROOT/artifacts/android-acceptance-attempts-$phase.jsonl"
  local phase_status=0

  mkdir -p "$phase_dir" "$(dirname "$phase_log")"
  rm -f "$phase_dir"/TEST-*.xml "$attempt_journal"

  printf '\n===== Android instrumentation phase: %s =====\n' "$phase" | tee -a "$GRADLE_LOG_FILE"
  printf 'Exact selectors (%s): one connectedDebugAndroidTest invocation per selector\n' "${#selectors[@]}" | tee -a "$GRADLE_LOG_FILE"
  : > "$phase_capture"
  local -a expected_event_args=()
  local selector
  for selector in "${selectors[@]}"; do
    expected_event_args+=(--expected-selector "$selector")
  done
  if ! append_attempt_event "$attempt_journal" run_started "$phase" "${expected_event_args[@]}"; then
    printf '::error title=Android attempt journal::Could not write run_started before selector execution\n'
    return 2
  fi
  local selector_status selector_index=0
  for selector in "${selectors[@]}"; do
    selector_index=$((selector_index + 1))
    # E487: AndroidJUnitRunner collapses several Class#method entries passed in a
    # single class= argument and executes only the last entry (GA run 50728863761
    # sent a 7-selector CSV and collected 1 of 7 — exactly the CSV's last entry).
    # Each manifest selector therefore gets its own single-selector invocation:
    # the exact mechanics run_vpn_acceptance_mutations.py has proven on emulator.
    find "$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected" -type f -name 'TEST-*.xml' -delete 2>/dev/null || true
    # E489: AGP may uninstall the target APK after each connectedDebugAndroidTest
    # invocation. Reinstall the prebuilt APK, then grant POST_NOTIFICATIONS before
    # EVERY selector. A grant against an uninstalled package exits nonzero; never
    # swallow it and let MainActivity open GrantPermissionsActivity over Espresso.
    if ! prepare_app_notifications "$serial"; then
      printf 'Selector setup failed; not launching %s without the notification grant.\n' "$selector" | tee -a "$phase_capture"
      if ! append_attempt_event "$attempt_journal" selector_setup_failed "$phase" \
        --selector "$selector" --selector-index "$selector_index" --detail 'notification pre-grant setup failed'; then
        printf '::error title=Android attempt journal::Could not record selector setup failure\n'
        phase_status=2
        break
      fi
      if [[ "$phase_status" -eq 0 ]]; then phase_status=1; fi
      continue
    fi
    printf -- '--- selector %d/%d: %s\n' "$selector_index" "${#selectors[@]}" "$selector" | tee -a "$GRADLE_LOG_FILE"
    printf 'Exact selector (%d/%d): %s\n' "$selector_index" "${#selectors[@]}" "$selector" >> "$phase_capture"
    if ! append_attempt_event "$attempt_journal" selector_started "$phase" --selector "$selector" --selector-index "$selector_index"; then
      printf '::error title=Android attempt journal::Could not record selector launch before Gradle\n'
      phase_status=2
      break
    fi
    if timeout --signal=TERM --kill-after=30s 25m "$GRADLE_EXECUTABLE" --no-daemon :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$selector" >> "$phase_capture" 2>&1; then
      selector_status=0
    else
      selector_status=$?
      if [[ "$phase_status" -eq 0 ]]; then
        phase_status=$selector_status
      fi
      "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/summarize_gradle_failure.py" "$phase_capture" || true
    fi
    local -a reports=()
    mapfile -t reports < <(find "$REPOSITORY_ROOT/app/build/outputs/androidTest-results/connected" -type f -name 'TEST-*.xml' -print 2>/dev/null | sort)
    if [[ "${#reports[@]}" -eq 0 ]]; then
      printf '::error title=Android instrumentation phase results::%s selector %s produced no JUnit XML\n' "$phase" "$selector"
      if [[ "$phase_status" -eq 0 ]]; then
        phase_status=1
      fi
    else
      local report
      for report in "${reports[@]}"; do
        cp -- "$report" "$phase_dir/TEST-sel${selector_index}-$(basename "$report")"
      done
    fi
    local -a xml_event_args=()
    for report in "${reports[@]}"; do
      xml_event_args+=(--xml-file "$(basename "$report")")
    done
    if ! append_attempt_event "$attempt_journal" selector_finished "$phase" \
      --selector "$selector" --selector-index "$selector_index" --exit-code "$selector_status" "${xml_event_args[@]}"; then
      printf '::error title=Android attempt journal::Could not record selector completion\n'
      phase_status=2
      break
    fi
  done
  if ! append_attempt_event "$attempt_journal" run_finished "$phase" --exit-code "$phase_status"; then
    printf '::error title=Android attempt journal::Could not record run completion\n'
    phase_status=2
  fi
  cat "$phase_capture" | tee "$phase_log" >> "$GRADLE_LOG_FILE"
  if [[ "$phase_status" -ne 0 ]]; then
    printf '::error title=Android instrumentation phase failed::%s exited %s\n' "$phase" "$phase_status"
  fi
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
if [[ "$TEST_PROFILE" != "full" ]]; then
  if run_gradle_phase "$TEST_PROFILE" "${selected_selectors[@]}"; then
    :
  else
    overall_status=$?
  fi
  phase_results="$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/$TEST_PROFILE"
  summary_root="$phase_results"
else
  if run_gradle_phase full "${selected_selectors[@]}"; then
    :
  else
    overall_status=$?
  fi

  phase_results="$REPOSITORY_ROOT/$PHASE_RESULTS_ROOT/full"
  summary_root="$phase_results"
  phase_reports=("$phase_results"/TEST-*.xml)
  report_args=()
  for report in "${phase_reports[@]}"; do
    [[ -f "$report" ]] && report_args+=("$report")
  done
  if [[ "${#report_args[@]}" -gt 0 ]]; then
    merged_report="$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT/TEST-i02-phased.xml"
    if "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/merge_android_test_results.py" --output "$merged_report" "${report_args[@]}"; then
      summary_root="$REPOSITORY_ROOT/$MERGED_RESULTS_ROOT"
    else
      if [[ "$overall_status" -eq 0 ]]; then overall_status=1; fi
    fi
  fi
fi

export ANDROID_TEST_RESULTS_ROOT="$summary_root"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'ANDROID_TEST_RESULTS_ROOT=%s\n' "$summary_root" >> "$GITHUB_ENV"
fi
if ! "$GATE_PYTHON" "$REPOSITORY_ROOT/.github/scripts/summarize_android_test_results.py" \
  "$summary_root" "$REPOSITORY_ROOT/artifacts"; then
  if [[ "$overall_status" -eq 0 ]]; then overall_status=1; fi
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
