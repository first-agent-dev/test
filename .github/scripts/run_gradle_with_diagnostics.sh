#!/usr/bin/env bash
set -uo pipefail

readonly LOG_FILE="${GRADLE_DIAGNOSTICS_LOG:-${RUNNER_TEMP:-${TMPDIR:-/tmp}}/android-gradle.log}"
mkdir -p "$(dirname "$LOG_FILE")"

# Bounded retries for transient network / dependency-download failures only.
# Permanent failures (compile, tests, lint, missing artifacts, TLS) fail fast on
# the first attempt so real breakage is never masked or delayed.
GRADLE_RETRY_ATTEMPTS="${GRADLE_RETRY_ATTEMPTS:-3}"
GRADLE_RETRY_BACKOFF_SECONDS="${GRADLE_RETRY_BACKOFF_SECONDS:-15}"

readonly TRANSIENT_PATTERN='Could not resolve|Could not download|Could not GET|Could not HEAD|Could not access|Could not transfer|Failed to transfer|Connection reset|Connection refused|Connection timed out|connect timed out|Read timed out|read timed out|Premature EOF|EOFException|UnknownHostException|No route to host|[Nn]etwork is unreachable|Temporary failure in name resolution|Remote host terminated the handshake|status code 5[0-9][0-9]|Server returned HTTP response code: 5[0-9][0-9]|Operation timed out|retries exhausted|unable to load'
readonly PERMANENT_PATTERN='Could not find |Failed to find|status code 404|401 Unauthorized|403 Forbidden|PKIX path|SSLHandshakeException|CertificateException|[Cc]ertificate.*expired|e: file://|error: |There were failing tests|tests completed, but|Lint found|Manifest merger failed|Unsupported class file'

gradle_status=0
attempt=1
while :; do
  gradle "$@" --console=plain >"$LOG_FILE" 2>&1
  gradle_status=$?
  if [[ "$gradle_status" -eq 0 ]]; then
    break
  fi
  if (( attempt >= GRADLE_RETRY_ATTEMPTS )); then
    break
  fi
  if ! grep -qE "$PERMANENT_PATTERN" "$LOG_FILE" && grep -qE "$TRANSIENT_PATTERN" "$LOG_FILE"; then
    backoff=$(( GRADLE_RETRY_BACKOFF_SECONDS * (1 << (attempt - 1)) ))
    printf 'run_gradle_with_diagnostics: attempt %s/%s failed (exit %s) with a transient network/dependency signature; retrying in %ss. Log: %s\n' \
      "$attempt" "$GRADLE_RETRY_ATTEMPTS" "$gradle_status" "$backoff" "$LOG_FILE"
    printf '::warning title=Gradle transient failure::attempt %s/%s failed (exit %s); retrying in %ss (dependency download flake)\n' \
      "$attempt" "$GRADLE_RETRY_ATTEMPTS" "$gradle_status" "$backoff"
    sleep "$backoff"
    attempt=$(( attempt + 1 ))
    continue
  fi
  break
done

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
