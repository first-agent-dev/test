#!/usr/bin/env bash
# Standard full CI for the current HEAD: push if needed → wait for the run →
# print conclusion + failure annotations (the only readable detail channel —
# job logs live in blob storage outside the sandbox egress allowlist).
set -euo pipefail
cd "$(dirname "$0")/.."
BR="$(git rev-parse --abbrev-ref HEAD)"
HEAD_SHA=$(git rev-parse HEAD)
REPO=$(gh repo view --json nameWithOwner --jq .nameWithOwner)

git fetch origin -q
if [ "$(git rev-parse "origin/$BR")" != "$HEAD_SHA" ]; then
  echo "== pushing $BR ($HEAD_SHA)"
  git push origin "$BR"
fi

RID=""
for _ in $(seq 1 30); do
  RID=$(gh run list --branch "$BR" --workflow android-ci.yml --limit 5 \
    --json databaseId,headSha \
    --jq "[.[] | select(.headSha==\"$HEAD_SHA\")][0].databaseId // empty")
  [ -n "$RID" ] && break
  sleep 2
done
[ -n "$RID" ] || { echo "ERROR: android-ci run for $HEAD_SHA not found"; exit 1; }

echo "== watching android-ci run $RID"
gh run watch "$RID" --exit-status --interval 20 >/dev/null 2>&1 || true
CONC=$(gh api "repos/$REPO/actions/runs/$RID" --jq .conclusion)
echo "== CI $CONC | run $RID | sha ${HEAD_SHA:0:7} | branch $BR"

if [ "$CONC" != "success" ]; then
  gh api "repos/$REPO/actions/runs/$RID/jobs" \
    --jq '.jobs[] | select(.conclusion=="failure") | .id' | while read -r JID; do
    echo "-- failed-job $JID annotations:"
    gh api "repos/$REPO/check-runs/$JID/annotations" --paginate \
      --jq '.[] | select(.annotation_level=="failure") | "   \(.message)"'
  done
  exit 1
fi
echo "CI GATE GREEN"
