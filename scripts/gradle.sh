#!/usr/bin/env bash
# Project Gradle entrypoint: reuse the sandbox JDK and permit an explicitly
# pre-provisioned Gradle distribution when the wrapper download host is blocked.
# Project-scoped override names avoid CI actions' generic GRADLE_BIN/GRADLE_HOME.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WRAPPER_PROPERTIES="$ROOT/gradle/wrapper/gradle-wrapper.properties"

if [[ -z "${JAVA_HOME:-}" ]]; then
  local_jdk=/tmp/jdkdl/jdk4py_ex/jdk4py/java-runtime
  if [[ -x "$local_jdk/bin/java" ]]; then
    export JAVA_HOME="$local_jdk"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi
if [[ -n "${JAVA_HOME:-}" && ! -x "$JAVA_HOME/bin/java" ]]; then
  printf 'Gradle launcher: JAVA_HOME does not contain bin/java: %s\n' "$JAVA_HOME" >&2
  exit 2
fi
if [[ -z "${JAVA_HOME:-}" ]] && ! command -v java >/dev/null 2>&1; then
  printf 'Gradle launcher: Java is unavailable. Run ./scripts/restore.sh --env-only or set JAVA_HOME.\n' >&2
  exit 2
fi

wrapper_url=$(sed -n 's/^distributionUrl=//p' "$WRAPPER_PROPERTIES" | head -n 1 | sed 's#\\:#:#g')
expected_version=$(printf '%s\n' "$wrapper_url" | sed -n 's#.*gradle-\([0-9][0-9A-Za-z.-]*\)-bin\.zip.*#\1#p')
if [[ -z "$expected_version" ]]; then
  printf 'Gradle launcher: cannot parse pinned distribution version from %s\n' "$WRAPPER_PROPERTIES" >&2
  exit 2
fi

provided_gradle="${ANDROID_GRADLE_BIN:-}"
if [[ -z "$provided_gradle" && -n "${ANDROID_GRADLE_HOME:-}" ]]; then
  provided_gradle="$ANDROID_GRADLE_HOME/bin/gradle"
fi
if [[ -n "$provided_gradle" ]]; then
  if [[ "$provided_gradle" == */* ]]; then
    if [[ ! -x "$provided_gradle" ]]; then
      printf 'Gradle launcher: ANDROID_GRADLE_BIN is not executable: %s\n' "$provided_gradle" >&2
      exit 2
    fi
    gradle_executable="$provided_gradle"
  else
    gradle_executable=$(command -v -- "$provided_gradle" || true)
    if [[ -z "$gradle_executable" ]]; then
      printf 'Gradle launcher: ANDROID_GRADLE_BIN was not found on PATH: %s\n' "$provided_gradle" >&2
      exit 2
    fi
  fi

  version_output=$("$gradle_executable" --version 2>&1) || {
    printf 'Gradle launcher: could not query ANDROID_GRADLE_BIN version (%s).\n%s\n' "$gradle_executable" "$version_output" >&2
    exit 2
  }
  if ! grep -Fxq "Gradle $expected_version" <<< "$version_output"; then
    printf 'Gradle launcher: expected Gradle %s to match the wrapper, but ANDROID_GRADLE_BIN reported:\n%s\n' \
      "$expected_version" "$version_output" >&2
    exit 2
  fi
  exec "$gradle_executable" "$@"
fi

case "${GRADLE_GITHUB_FALLBACK:-0}" in
  1|true|TRUE|yes|YES)
    fallback_python="${GATE_PYTHON:-$(command -v python3 || command -v python || true)}"
    if [[ -z "$fallback_python" ]]; then
      printf 'Gradle launcher: GitHub fallback requested but Python is unavailable; using the checked-in wrapper.\n' >&2
    elif fallback_gradle=$("$fallback_python" "$ROOT/scripts/gradle_github_fallback.py" "$WRAPPER_PROPERTIES"); then
      fallback_version_output=$("$fallback_gradle" --version 2>&1) || fallback_version_output=''
      if grep -Fxq "Gradle $expected_version" <<< "$fallback_version_output"; then
        printf 'Gradle launcher: using checksum-verified GitHub distribution %s\n' "$fallback_gradle" >&2
        exec "$fallback_gradle" "$@"
      fi
      printf 'Gradle launcher: cached GitHub distribution did not report pinned version %s; trying the wrapper.\n' \
        "$expected_version" >&2
    else
      printf 'Gradle launcher: GitHub fallback failed; trying the checked-in wrapper distribution URL.\n' >&2
    fi
    ;;
esac

exec "$ROOT/gradlew" "$@"
