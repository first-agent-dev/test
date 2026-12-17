#!/usr/bin/env bash
# One-shot recovery after a ref-reset incident and/or /tmp wipe (SKILL §5 Recovery).
# Never --hard, never force-push. Sequence: fetch → rescue anchor → reset --mixed
# → materialize origin content (tracked edits stashed as insurance) → local env.
set -euo pipefail
cd "$(dirname "$0")/.."
BR="$(git rev-parse --abbrev-ref HEAD)"
if [ "$BR" = "HEAD" ]; then
  echo "ABORT: detached HEAD — checkout a branch first (never reset from HEAD)."
  exit 1
fi
echo "== restore: branch=$BR head=$(git rev-parse --short HEAD)"

git fetch origin -q
LOCAL=$(git rev-parse HEAD)
REMOTE=$(git rev-parse "origin/$BR")
if [ "$LOCAL" != "$REMOTE" ]; then
  AHEAD=$(git rev-list --count "origin/$BR..HEAD")
  if [ "$AHEAD" -gt 0 ]; then
    echo "ABORT: $AHEAD local commit(s) are not on origin — push them first (never reset them away)."
    exit 1
  fi
  BEHIND=$(git rev-list --count "HEAD..origin/$BR")
  git branch rescue "$(date +%Y%m%d%H%M%S)-$LOCAL" 2>/dev/null || true
  echo "== behind $BEHIND commit(s): git reset --mixed origin/$BR"
  git reset --mixed "$REMOTE" >/dev/null
  # Worktree may be stale (reset-to-base) or already carry origin content.
  # Stash tracked diffs as insurance (a copy always survives), then materialize.
  if ! git diff --quiet || ! git diff --cached --quiet; then
    git stash push -q -m "restore.sh pre-materialize $(date -u +%Y%m%d%H%M%S)" || true
    git checkout -- .
    echo "== tracked edits (if any) preserved in: $(git stash list -1 --format='%gd')"
  fi
fi

echo "== git status:"
# sed consumes all input (no SIGPIPE): incident-scale untracked lists must not kill the script
git status -sb | sed -n '1,15p' || true
UNTRACKED_SUP=$(git status --porcelain | grep '^??' | grep -v 'run-logs\|artifacts/\|logs_\|scripts/' | wc -l || true)
if [ "$UNTRACKED_SUP" -gt 0 ]; then
  echo "== NOTE: $UNTRACKED_SUP untracked file(s) — remove ONLY with SKILL §5 step-4 proof"
  echo "   (git show origin/<br>:<path> | diff - <path>); >10 candidates → STOP, index is corrupt."
fi

./scripts/setup_local_jvm_env.sh
echo "RESTORE DONE → next: scripts/test_local.sh | scripts/ci.sh | scripts/mutate.py --help"
