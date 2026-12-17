#!/usr/bin/env bash
# Standard full CI for the current HEAD: push if needed → wait for the run →
# print conclusion, API annotations, and durable repository log-bundle URLs;
# raw job logs still live in blob storage outside the sandbox egress allowlist.
set -euo pipefail
cd "$(dirname "$0")/.."
BR="$(git rev-parse --abbrev-ref HEAD)"
HEAD_SHA=$(git rev-parse HEAD)
REPO=$(gh repo view --json nameWithOwner --jq .nameWithOwner)

git fetch origin -q
if [ "$(git rev-parse "origin/$BR")" != "$HEAD_SHA" ]; then
  echo "== pushing $BR ($HEAD_SHA)"
  git push origin "$BR" || {
    echo "PUSH REJECTED — if origin only has log-publisher '[skip ci]' commits, use the"
    echo "SKILL §5 FAST PATH block; otherwise diagnose (auth/hook) before retrying."
    exit 1
  }
fi

RID=""
for _ in $(seq 1 30); do
  RID=$(gh run list --branch "$BR" --workflow android-ci.yml --limit 5 \
    --json databaseId,headSha \
    --jq "[.[] | select(.headSha==\"$HEAD_SHA\")][0].databaseId // empty")
  [ -n "$RID" ] && break
  sleep 2
done
if [ -z "$RID" ]; then
  LAST_JSON=$(gh run list --branch "$BR" --workflow android-ci.yml --limit 1 \
    --json databaseId,headSha,conclusion)
  LAST_SHA=$(echo "$LAST_JSON" | jq -r '.[0].headSha // empty')
  # Classify: if commits since the last run touch on.push.paths, the run is just
  # slow to appear (retry) — only a genuinely out-of-filter push is NOT TRIGGERED.
  GATED=0
  if [ -n "$LAST_SHA" ] && [ "$LAST_SHA" != "$HEAD_SHA" ]; then
    while IFS= read -r f; do
      case "$f" in
        worklogs/android-dpi-tg-bypass/acceptance/run-logs/*) ;;
        app/*|gradle/*|gradlew|gradlew.bat|build.gradle.kts|settings.gradle.kts|gradle.properties|worklogs/*|.github/workflows/*|.github/scripts/*|.github/actions/*) GATED=1; break;;
      esac
    done < <(git diff --name-only "$LAST_SHA..$HEAD_SHA" 2>/dev/null || true)
  else
    GATED=1  # first run ever — assume gated, keep waiting
  fi
  if [ "$GATED" = "1" ]; then
    # second, longer acquisition window (GitHub can lag >60s creating runs)
    for _ in $(seq 1 45); do
      RID=$(gh run list --branch "$BR" --workflow android-ci.yml --limit 5 \
        --json databaseId,headSha --jq "[.[] | select(.headSha==\"$HEAD_SHA\")][0].databaseId // empty")
      [ -n "$RID" ] && break
      sleep 2
    done
  fi
fi
if [ -z "$RID" ]; then
  LAST=$(echo "$LAST_JSON" | jq -r '.[0] | "\(.databaseId) \(.headSha[0:7]) \(.conclusion)"')
  echo "CI: NOT TRIGGERED (commits since last run touch no on.push.paths; no gate impact)"
  echo "last android-ci on branch: $LAST"
  echo "gate evidence for gated paths → run scripts/test_local.sh or push a gated file"
  exit 0
fi

echo "== watching android-ci run $RID"
gh run watch "$RID" --exit-status --interval 20 >/dev/null 2>&1 || true
CONC=$(gh api "repos/$REPO/actions/runs/$RID" --jq .conclusion)
echo "== CI $CONC | run $RID | sha ${HEAD_SHA:0:7} | branch $BR"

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
