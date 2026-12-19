#!/usr/bin/env bash
# await_device_evidence.sh — device evidence handshake, agent side.
#
# Polls the remote branch until the user-published device run appears, then
# validates provenance and prints the verdict. Any agent runs exactly this one
# command and acts on the exit code; no improvisation is required.
#
#   ./scripts/await_device_evidence.sh <RUN_ID> --expect-sha <FULL_SHA> \
#       [--timeout 5400] [--interval 20] [--branch <name>]
#
# RUN_ID shape: device-YYYYMMDDTHHMMSSZ (the producer .ps1 prints it).
# Evidence path (repository standard, log territory — realign-guard compatible):
#   worklogs/android-dpi-tg-bypass/acceptance/run-logs/<RUN_ID>/acceptance-result.json
#
# Exit codes (handshake verdict contract):
#   0 PASS   1 FAIL(product)   2 STALE   3 TIMEOUT   4 SCHEMA-ERROR   5 INCONCLUSIVE
#   64 usage error   65 git/checkout error
#
# On success/failure/INCONCLUSIVE the log line "EVIDENCE READY <path>" is printed
# BEFORE the verdict, so a background watcher (`get_process_output wait_for log`)
# wakes up as soon as evidence lands, whatever its verdict.

set -euo pipefail

usage() { sed -n '2,20p' "$0" >&2; exit 64; }

[ $# -ge 1 ] || usage
RUN_ID="$1"; shift
EXPECT_SHA=""
TIMEOUT=5400
INTERVAL=20
BRANCH=""
while [ $# -gt 0 ]; do
  case "$1" in
    --expect-sha) EXPECT_SHA="${2:-}"; shift 2 ;;
    --timeout)    TIMEOUT="${2:-}"; shift 2 ;;
    --interval)   INTERVAL="${2:-}"; shift 2 ;;
    --branch)     BRANCH="${2:-}"; shift 2 ;;
    *) usage ;;
  esac
done

case "$RUN_ID" in
  device-20*) ;;
  *) echo "STOP: RUN_ID must look like device-YYYYMMDDTHHMMSSZ, got '$RUN_ID'" >&2; exit 64 ;;
esac
[ -n "$EXPECT_SHA" ] || { echo "STOP: --expect-sha is required (provenance)" >&2; exit 64; }
echo "$EXPECT_SHA" | grep -Eq '^[0-9a-fA-F]{40}$' || {
  echo "STOP: --expect-sha must be the full 40-char SHA" >&2; exit 64; }

REPO_ROOT="$(git rev-parse --show-toplevel 2>/dev/null)" || {
  echo "STOP: not inside a git checkout" >&2; exit 65; }
cd "$REPO_ROOT"

if [ -z "$BRANCH" ]; then
  BRANCH=$(git rev-parse --abbrev-ref --symbolic-full-name @{u} 2>/dev/null \
    | sed 's|^origin/||' || true)
  [ -n "$BRANCH" ] || BRANCH=$(git branch --show-current)
fi
[ -n "$BRANCH" ] || { echo "STOP: cannot determine branch; pass --branch" >&2; exit 65; }

REMOTE_REF="refs/remotes/origin/$BRANCH"
REL_PATH="worklogs/android-dpi-tg-bypass/acceptance/run-logs/$RUN_ID/acceptance-result.json"
VALIDATOR="$REPO_ROOT/scripts/validate_device_evidence.py"

echo "==> Awaiting device evidence: run_id=$RUN_ID expect_sha=${EXPECT_SHA:0:12}"
echo "==> Branch: $BRANCH | poll every ${INTERVAL}s | deadline ${TIMEOUT}s"
echo "==> Producer command for the user (PowerShell):"
echo "    .\\.github\\scripts\\run_acceptance.ps1 -RunId $RUN_ID -ExpectSha $EXPECT_SHA"

DEADLINE=$(( $(date +%s) + TIMEOUT ))
while :; do
  if git fetch origin "refs/heads/$BRANCH:$REMOTE_REF" >/dev/null 2>&1; then
    if git cat-file -e "$REMOTE_REF:$REL_PATH" 2>/dev/null; then
      WORK_DIR=$(mktemp -d "${TMPDIR:-/tmp}/device-evidence-$RUN_ID.XXXXXX")
      git show "$REMOTE_REF:$REL_PATH" > "$WORK_DIR/acceptance-result.json"
      echo "EVIDENCE READY $REL_PATH"
      set +e
      python3 "$VALIDATOR" "$WORK_DIR/acceptance-result.json" \
        --expect-sha "$EXPECT_SHA" --run-id "$RUN_ID"
      code=$?
      set -e
      rm -rf "$WORK_DIR"
      exit "$code"
    fi
  else
    echo "note: git fetch origin failed (transient); retrying" >&2
  fi
  if [ "$(date +%s)" -ge "$DEADLINE" ]; then
    echo "EVIDENCE TIMEOUT after ${TIMEOUT}s — device gate stays OPEN; ask the user to run the producer command (or paste acceptance-result.json)." >&2
    exit 3
  fi
  sleep "$INTERVAL"
done
