#!/usr/bin/env bash
# Avoid re-running sdkmanager's repository sync/download path when the hosted runner image
# already contains the pinned compile/native packages. Install only genuinely missing IDs.
set -euo pipefail

readonly SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
readonly SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
readonly REQUIRED_PACKAGES=(
  "platforms;android-37.0|platforms/android-37.0"
  "build-tools;37.0.0|build-tools/37.0.0"
  "platform-tools|platform-tools/adb"
  "ndk;27.2.12479018|ndk/27.2.12479018/source.properties"
  "cmake;3.22.1|cmake/3.22.1/bin/cmake"
)

if [[ ! -x "$SDKMANAGER" ]]; then
  echo "::error::sdkmanager not found or not executable: $SDKMANAGER"
  exit 1
fi

missing=()
for entry in "${REQUIRED_PACKAGES[@]}"; do
  package_id="${entry%%|*}"
  marker_path="${entry#*|}"
  if [[ ! -e "$SDK_ROOT/$marker_path" ]]; then
    echo "Missing Android SDK package: $package_id"
    missing+=("$package_id")
  fi
done

if (( ${#missing[@]} == 0 )); then
  echo "All pinned Android SDK packages are already installed; skipping sdkmanager install."
  exit 0
fi

printf 'Installing %d missing Android SDK package(s): %s\n' "${#missing[@]}" "${missing[*]}"
"$SDKMANAGER" --install "${missing[@]}"
