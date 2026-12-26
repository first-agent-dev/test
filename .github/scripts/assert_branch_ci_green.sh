#!/usr/bin/env bash
# Refuse to publish a release whose source commit has no green Android CI run.
#
# Why this exists (register §17, CZ-26): android-ci.yml has compiled the app on every push
# to a work branch since long before this release. Batch 1 introduced a non-exhaustive `when`
# over a sealed type in MainActivity.kt - an error Kotlin 2.x reports at compile time and the
# local JVM gate cannot see, because MainActivity is not part of any gate test closure. Every
# Android CI run on the branch then failed with that exact error, on six consecutive commits,
# and nobody read the verdict. The release tag was the first reader, and there the failure
# stops distribution.
#
# So the missing mechanism was not a compile gate - it already existed and was red. The missing
# mechanism is a consumer: distribution must fail closed unless the gate for exactly this commit
# said success. That is what this script is.
#
# Fail-closed on purpose, like assert_release_version_code.sh: "could not verify" must never be
# reported as "verified". A flaky CI infrastructure failure therefore also stops the release;
# the remedy is to re-run the CI job for the commit, not to override quietly.
#
# Inputs (env):
#   RELEASE_TAG     tag being released; the guarded commit is `git rev-list -n 1 <tag>`.
#                   Required unless SOURCE_SHA is set.
#   SOURCE_SHA      commit to guard (overrides RELEASE_TAG resolution)
#   REPO            owner/name; default GITHUB_REPOSITORY
#   CI_CHECK_NAME   check-run name that must have succeeded; default
#                   "JVM tests, lint, debug APK" (the android-ci.yml job that compiles the app)
#   ALLOW_RED_CI    "1" = explicit override, logged as a warning; anything else = guard active
#   CHECKS_JSON     test hook - file holding the `gh api .../commits/<sha>/check-runs` payload;
#                   used instead of the network so this script is testable without a token
set -euo pipefail

REPO="${REPO:-${GITHUB_REPOSITORY:-}}"
CI_CHECK_NAME="${CI_CHECK_NAME:-JVM tests, lint, debug APK}"
ALLOW_RED_CI="${ALLOW_RED_CI:-}"
CHECKS_JSON="${CHECKS_JSON:-}"
SOURCE_SHA="${SOURCE_SHA:-}"
RELEASE_TAG="${RELEASE_TAG:-}"

fail() {
  echo "::error::$1"
  exit 1
}

if [[ -z "$SOURCE_SHA" ]]; then
  [[ -n "$RELEASE_TAG" ]] || fail "Neither SOURCE_SHA nor RELEASE_TAG is set; cannot tell which commit to guard."
  SOURCE_SHA="$(git rev-list -n 1 "$RELEASE_TAG" 2>/dev/null || true)"
  [[ -n "$SOURCE_SHA" ]] || fail "Tag $RELEASE_TAG does not resolve to a commit in this checkout."
fi

if [[ -n "$CHECKS_JSON" ]]; then
  [[ -r "$CHECKS_JSON" ]] || fail "CHECKS_JSON=$CHECKS_JSON is not readable; refusing to guess the CI verdict."
  payload="$(cat "$CHECKS_JSON")"
else
  [[ -n "$REPO" ]] || fail "REPO is not set; cannot query the CI verdict for $SOURCE_SHA."
  command -v gh >/dev/null 2>&1 || fail "gh is not available; refusing to guess the CI verdict."
  if ! payload="$(gh api "repos/${REPO}/commits/${SOURCE_SHA}/check-runs?per_page=100" 2>&1)"; then
    fail "Could not read check-runs for ${SOURCE_SHA}: ${payload}"
  fi
fi

if ! command -v jq >/dev/null 2>&1; then
  fail "jq is not available; refusing to guess the CI verdict."
fi
if ! jq -e 'type == "object" and has("check_runs") and (.check_runs | type == "array")' >/dev/null 2>&1 <<<"$payload"; then
  fail "check-runs payload for ${SOURCE_SHA} is not the expected object with a check_runs array."
fi

matching="$(jq -c --arg name "$CI_CHECK_NAME" '[.check_runs[] | select(.name == $name)]' <<<"$payload")"
count="$(jq 'length' <<<"$matching")"

successes="$(jq '[.[] | select(.conclusion == "success")] | length' <<<"$matching")"
pending="$(jq '[.[] | select(.status != "completed")] | length' <<<"$matching")"
conclusions="$(jq -r '[.[] | (.conclusion // .status // "pending")] | join(", ")' <<<"$matching")"

if [[ "$successes" -gt 0 ]]; then
  echo "Android CI \"${CI_CHECK_NAME}\" succeeded for ${SOURCE_SHA} (${successes} successful run(s) of ${count})."
  exit 0
fi

if [[ -n "$ALLOW_RED_CI" && "$ALLOW_RED_CI" != "0" && "$ALLOW_RED_CI" != "false" ]]; then
  echo "::warning::Overriding a red/missing Android CI verdict for ${SOURCE_SHA} (runs: ${count}, conclusions: ${conclusions:-none}). Someone will have to own the consequence."
  exit 0
fi

if [[ "$count" -eq 0 ]]; then
  fail "No Android CI run named \"${CI_CHECK_NAME}\" exists for ${SOURCE_SHA}. Push the commit (android-ci.yml triggers on push to work branches) and wait for it, then re-run this workflow."
fi
if [[ "$pending" -gt 0 ]]; then
  fail "Android CI for ${SOURCE_SHA} is still running (${conclusions}). Wait for it to finish, then re-run this workflow - nothing has been published yet."
fi
fail "Android CI for ${SOURCE_SHA} did not succeed (conclusions: ${conclusions}). Fix or re-run the CI job, then re-run this workflow; the release stays unpublished."
