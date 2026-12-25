#!/usr/bin/env bash
# Standard full CI for the current HEAD: push if needed → wait for the run →
# print conclusion, API annotations, and durable repository log-bundle URLs;
# raw job logs still live in blob storage outside the sandbox egress allowlist.
set -euo pipefail
cd "$(dirname "$0")/.."
BR="$(git rev-parse --abbrev-ref HEAD)"
if [ "$BR" = "HEAD" ]; then
  echo "ERROR: detached HEAD — checkout the current session branch before running CI." >&2
  exit 2
fi
HEAD_SHA=$(git rev-parse HEAD)

# Never report a hosted PASS for a worktree that contains edits absent from HEAD.
if ! git diff --quiet || ! git diff --cached --quiet; then
  echo "ERROR: tracked worktree/index changes are not in $HEAD_SHA; commit them before hosted CI." >&2
  git status --short
  exit 2
fi
UNTRACKED=$(git ls-files --others --exclude-standard)
UNTRACKED_RELEVANT=0
while IFS= read -r path; do
  [ -n "$path" ] || continue
  case "$path" in
    worklogs/android-dpi-tg-bypass/acceptance/run-logs/*) ;;
    *) UNTRACKED_RELEVANT=1; break ;;
  esac
done <<< "$UNTRACKED"
if [ "$UNTRACKED_RELEVANT" = "1" ]; then
  echo "ERROR: untracked non-run-log files are not in $HEAD_SHA; commit or resolve them before hosted CI." >&2
  git status --short
  exit 2
fi

REPO=$(gh repo view --json nameWithOwner --jq .nameWithOwner)
git fetch origin -q
REMOTE_REF="refs/remotes/origin/$BR"
if ! git show-ref --verify --quiet "$REMOTE_REF"; then
  echo "== first push: creating origin/$BR at $HEAD_SHA"
  git push origin "$BR" || {
    echo "PUSH FAILED — diagnose authentication, branch protection, or hooks before retrying."
    exit 1
  }
else
  REMOTE_SHA=$(git rev-parse "$REMOTE_REF")
  if [ "$REMOTE_SHA" != "$HEAD_SHA" ]; then
    echo "== pushing $BR ($HEAD_SHA)"
    git push origin "$BR" || {
      echo "PUSH REJECTED — if origin only has log-publisher '[skip ci]' commits, use the"
      echo "SKILL §5 FAST PATH block; otherwise diagnose (auth/hook) before retrying."
      exit 1
    }
  fi
fi

RID=""
RUN_LIMIT=100
for _ in $(seq 1 30); do
  # Only the automatic gate run counts here: a manual dispatch carries its own run-name.
  RID=$(gh run list --branch "$BR" --workflow android-ci.yml --limit "$RUN_LIMIT" \
    --json databaseId,headSha,displayTitle \
    --jq "[.[] | select(.headSha==\"$HEAD_SHA\" and .displayTitle==\"Android CI\")][0].databaseId // empty")
  [ -n "$RID" ] && break
  sleep 2
done
if [ -z "$RID" ]; then
  LAST_JSON=$(gh run list --branch "$BR" --workflow android-ci.yml --limit "$RUN_LIMIT" \
    --json databaseId,headSha,conclusion,displayTitle)
  LAST_SHA=$(echo "$LAST_JSON" | jq -r '[.[] | select(.displayTitle=="Android CI")][0].headSha // empty')
  # Compare only against the latest full run. Keep this classifier aligned with
  # on.push.paths in android-ci.yml: anything outside those paths cannot change a
  # gate verdict, so its absence of a run is not a missing gate.
  GATED=0
  if [ -n "$LAST_SHA" ] && [ "$LAST_SHA" != "$HEAD_SHA" ]; then
    if ! CHANGED_FILES=$(git diff --name-only "$LAST_SHA..$HEAD_SHA"); then
      echo "ERROR: cannot compare $LAST_SHA with $HEAD_SHA; refusing to classify CI as unnecessary." >&2
      exit 1
    fi
    while IFS= read -r f; do
      case "$f" in
        worklogs/android-dpi-tg-bypass/acceptance/run-logs/*) ;;
        app/*|gradle/*|gradlew|gradlew.bat|build.gradle.kts|settings.gradle.kts|gradle.properties|mypy.ini|scripts/*|worklogs/android-dpi-tg-bypass/acceptance/tests/*|.github/workflows/*|.github/scripts/*|.github/actions/*) GATED=1; break;;
      esac
    done <<< "$CHANGED_FILES"
  else
    GATED=1  # no prior full run, or its SHA is current but no matching run was found
  fi
  if [ "$GATED" = "1" ]; then
    # second, longer acquisition window (GitHub can lag >60s creating runs)
    for _ in $(seq 1 45); do
      RID=$(gh run list --branch "$BR" --workflow android-ci.yml --limit "$RUN_LIMIT" \
        --json databaseId,headSha,displayTitle \
        --jq "[.[] | select(.headSha==\"$HEAD_SHA\" and .displayTitle==\"Android CI\")][0].databaseId // empty")
      [ -n "$RID" ] && break
      sleep 2
    done
  fi
fi
if [ -z "$RID" ]; then
  LAST=$(echo "$LAST_JSON" | jq -r '[.[] | select(.displayTitle=="Android CI")][0] // {} | if .databaseId then ([.databaseId, .headSha[0:7], (.conclusion // "in_progress")] | map(tostring) | join(" ")) else "none" end')
  if [ "$GATED" = "1" ]; then
    echo "CI: MISSING (gate-relevant changes or no prior full run, but no full Android CI run was observed)"
    echo "last full android-ci on branch: $LAST"
    echo "This is not a passing CI result; inspect GitHub Actions and workflow triggers."
    exit 1
  fi
  echo "CI: NOT TRIGGERED (changes since last full run touch no on.push.paths; no gate impact)"
  echo "last full android-ci on branch: $LAST"
  echo "gate evidence for gated paths → run scripts/test_local.sh or push a gated file"
  exit 0
fi

echo "== watching android-ci run $RID"
gh run watch "$RID" --exit-status --interval 20 >/dev/null 2>&1 || true
CONC=$(gh api "repos/$REPO/actions/runs/$RID" --jq .conclusion)
echo "== CI $CONC | run $RID | sha ${HEAD_SHA:0:7} | branch $BR"

if [ "$CONC" = "cancelled" ]; then
  # A cancelled run is not a code failure: a newer push of the same event, or a
  # newer dispatch, took the concurrency slot. Saying "failed" here sends the
  # agent hunting annotations that do not exist.
  echo "== CI CANCELLED | run $RID | sha ${HEAD_SHA:0:7} | branch $BR"
  echo "This run did not finish, so it is not a passing gate. Re-run it: the"
  echo "concurrency group is per event type, so only a newer run of the same event cancels it."
  exit 1
fi
if [ "$CONC" != "success" ]; then
  gh api "repos/$REPO/actions/runs/$RID/jobs" \
    --jq '.jobs[] | select(.conclusion=="failure") | .id' | while read -r JID; do
    echo "-- failed-job $JID annotations:"
    gh api "repos/$REPO/check-runs/$JID/annotations" --paginate \
      --jq '.[] | select(.annotation_level=="failure" or .annotation_level=="warning") | "   [\(.annotation_level)] \(.message)"'
  done
  BUNDLE_ROOT="worklogs/android-dpi-tg-bypass/acceptance/run-logs"
  BUNDLE_URLS=$(gh api "repos/$REPO/contents/$BUNDLE_ROOT" -f "ref=$BR" \
    --jq ".[] | select(.name | startswith(\"ci${RID}-attempt-\")) | .html_url" 2>/dev/null || true)
  if [ -n "$BUNDLE_URLS" ]; then
    echo "-- durable repository failure bundles for run $RID:"
    while IFS= read -r URL; do echo "   $URL"; done <<< "$BUNDLE_URLS"
  else
    echo "-- no durable repository bundle found (PR/open-PR/push unavailable); use the run's Android workflow artifacts if available."
  fi
  exit 1
fi
echo "CI GATE GREEN"
