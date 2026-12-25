#!/usr/bin/env bash
# Refuse to publish a release whose versionCode is not strictly greater than every
# versionCode already published.
#
# Android will not install an APK whose versionCode is lower than, or equal to, the one
# already on the device. A reused code therefore makes the release undistributable to
# everyone who has the previous build - and nothing in this workflow used to notice.
# That is not hypothetical: v0.6.3-rc1 shipped versionCode 17 while this branch still
# carried 16, so the default "old + 1" bump would have produced 17 a second time. The
# bump was caught by hand; this script is so the next one is not.
#
# Fail-closed on purpose. If a published tag's versionCode cannot be read, the release
# stops: "could not verify" must never be reported as "verified". That matches the rest of
# android-release.yml, which already refuses ambiguous release state rather than guessing.
#
# Inputs (env, all optional except RELEASE_TAG):
#   RELEASE_TAG         tag being released; its own already-published release is skipped
#   VERSION_CODE_FILE   default app/build.gradle.kts
#   PUBLISHED_TAGS      newline-separated tags already published; default: gh api
#   SOURCE_AT_TAG_DIR   test hook - directory holding "<tag>.gradle.kts" per published tag,
#                       used instead of `git show <tag>:<file>` so the gate can test this
#                       script without a network or a git history
set -euo pipefail

VERSION_CODE_FILE="${VERSION_CODE_FILE:-app/build.gradle.kts}"
RELEASE_TAG="${RELEASE_TAG:-}"
SOURCE_AT_TAG_DIR="${SOURCE_AT_TAG_DIR:-}"

read_version_code() {
  awk '/^[[:space:]]*versionCode[[:space:]]*=/ {
         line = $0
         sub(/^[^=]*=[[:space:]]*/, "", line)
         gsub(/[^0-9]/, "", line)
         print line
         exit
       }'
}

version_code_at_tag() {
  local tag="$1"
  if [ -n "$SOURCE_AT_TAG_DIR" ]; then
    # No `return 0` here on purpose: an unreadable source must propagate its failure,
    # otherwise a missing published tag would read as "declares no versionCode" and the
    # two very different faults would be indistinguishable.
    cat "$SOURCE_AT_TAG_DIR/$tag.gradle.kts"
    return
  fi
  # actions/checkout is shallow here, so the published tag has to be fetched by name.
  git fetch --quiet --no-recurse-submodules --depth=1 origin "refs/tags/$tag:refs/tags/$tag" >&2
  git show "$tag:$VERSION_CODE_FILE"
}

published_release_tags() {
  if [ -n "${PUBLISHED_TAGS+set}" ]; then
    printf '%s\n' "${PUBLISHED_TAGS}"
    return 0
  fi
  gh api "repos/${GITHUB_REPOSITORY}/releases" --paginate \
    --jq '.[] | select(.draft == false) | .tag_name'
}

if [ -z "$RELEASE_TAG" ]; then
  echo "::error::RELEASE_TAG is required so this build can be excluded from its own comparison."
  exit 1
fi

version_code="$(read_version_code < "$VERSION_CODE_FILE")"
if ! [[ "$version_code" =~ ^[0-9]+$ ]]; then
  echo "::error::Cannot read a numeric versionCode from ${VERSION_CODE_FILE}."
  exit 1
fi

highest=0
highest_tag=""
compared=0

while IFS= read -r published_tag; do
  [ -n "$published_tag" ] || continue
  # Re-running the workflow for a tag that is already published is an idempotent update,
  # not a new build competing with itself.
  [ "$published_tag" = "$RELEASE_TAG" ] && continue
  if ! other_source="$(version_code_at_tag "$published_tag" 2>/dev/null)"; then
    echo "::error::Cannot read ${VERSION_CODE_FILE} at published tag ${published_tag}, so its versionCode cannot be compared. Refusing to publish without that comparison."
    exit 1
  fi
  other="$(printf '%s\n' "$other_source" | read_version_code)"
  if ! [[ "$other" =~ ^[0-9]+$ ]]; then
    echo "::error::Published tag ${published_tag} declares no numeric versionCode. Refusing to publish without that comparison."
    exit 1
  fi
  compared=$((compared + 1))
  if [ "$other" -gt "$highest" ]; then
    highest="$other"
    highest_tag="$published_tag"
  fi
done < <(published_release_tags)

if [ "$version_code" -le "$highest" ]; then
  echo "::error::versionCode ${version_code} does not exceed ${highest} already published by ${highest_tag}. Android would refuse to upgrade to this APK, or treat both builds as one version. Bump versionCode above ${highest} in ${VERSION_CODE_FILE}."
  exit 1
fi

echo "versionCode ${version_code} exceeds ${highest}${highest_tag:+ (published by ${highest_tag})}; ${compared} published release(s) compared."
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### versionCode"
    echo "This build: \`${version_code}\`. Highest already published: \`${highest}\`${highest_tag:+ (\`${highest_tag}\`)}."
    echo "Android only installs an upgrade whose versionCode is strictly greater."
  } >> "$GITHUB_STEP_SUMMARY"
fi
