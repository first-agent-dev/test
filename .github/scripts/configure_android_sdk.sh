#!/usr/bin/env bash
# Resolve the Android SDK for a hosted job: pick the SDK root, fail loudly when
# sdkmanager is missing, accept the licences, then export ANDROID_HOME /
# ANDROID_SDK_ROOT and put cmdline-tools and platform-tools on PATH for the steps
# that follow.
#
# One copy instead of three. android-ci.yml carried two identical inline blocks and
# android-release.yml a third that had silently drifted: it had lost both diagnostics
# lines that explain a missing sdkmanager, and nothing would have caught that.
#
# GITHUB_ENV / GITHUB_PATH are optional, so the script also runs outside Actions -
# which is what makes it testable in the local gate.
set -euo pipefail

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
echo "Android SDK root: $SDK_ROOT"
if [[ ! -x "$SDKMANAGER" ]]; then
  echo "::error::sdkmanager not found or not executable: $SDKMANAGER"
  ls -la "$SDK_ROOT/cmdline-tools" || true
  exit 1
fi

if [[ -n "${GITHUB_ENV:-}" ]]; then
  echo "ANDROID_HOME=$SDK_ROOT" >> "$GITHUB_ENV"
  echo "ANDROID_SDK_ROOT=$SDK_ROOT" >> "$GITHUB_ENV"
fi
if [[ -n "${GITHUB_PATH:-}" ]]; then
  echo "$SDK_ROOT/cmdline-tools/latest/bin" >> "$GITHUB_PATH"
  echo "$SDK_ROOT/platform-tools" >> "$GITHUB_PATH"
fi

"$SDKMANAGER" --version

# `yes` dies on SIGPIPE once sdkmanager stops reading, so the pipeline status is
# deliberately discarded and sdkmanager's own status is taken from PIPESTATUS.
set +e
yes | "$SDKMANAGER" --licenses
sdkmanager_status=${PIPESTATUS[1]}
set -e
if [[ "$sdkmanager_status" -ne 0 ]]; then
  echo "::error::sdkmanager --licenses failed with exit code $sdkmanager_status"
  exit "$sdkmanager_status"
fi
