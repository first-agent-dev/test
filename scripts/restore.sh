#!/usr/bin/env bash
# Safe worktree recovery plus local toolchain bootstrap.
# --env-only rebuilds /tmp tools without fetching or changing Git state.
# Never --hard, never force-push.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
WS="$(cd "$SCRIPT_DIR/.." && pwd)"

usage() {
  cat <<'USAGE'
Usage:
  ./scripts/restore.sh             Recover/synchronize from origin/<current-branch>, then rebuild local tools.
                                  Requires a published origin branch; aborts rather than guessing a base.
  ./scripts/restore.sh --env-only  Rebuild local tools only; do not run Git commands.
USAGE
}

MODE=restore
case "$#:${1-}" in
  0:) ;;
  1:--env-only) MODE=env-only ;;
  1:--help|1:-h) usage; exit 0 ;;
  *)
    echo "ERROR: unsupported restore arguments: $*" >&2
    usage >&2
    exit 2
    ;;
esac

cd "$WS"
if [ "$MODE" = "env-only" ]; then
  echo "== rebuilding local toolchain only (Git state will not be inspected or changed)"
  bash "$SCRIPT_DIR/_setup_local_jvm_env.sh"
  echo "ENV RESTORE DONE"
  exit 0
fi

BR="$(git rev-parse --abbrev-ref HEAD)"
if [ "$BR" = "HEAD" ]; then
  echo "ABORT: detached HEAD — checkout a branch first (never reset from HEAD)."
  exit 1
fi
echo "== restore: branch=$BR head=$(git rev-parse --short HEAD)"

git fetch origin -q
LOCAL=$(git rev-parse HEAD)
REMOTE_REF="refs/remotes/origin/$BR"
if ! git show-ref --verify --quiet "$REMOTE_REF"; then
  echo "ABORT: no origin/$BR branch exists; refusing to guess a base or reset."
  echo "Use ./scripts/restore.sh --env-only for toolchain setup, or publish/synchronize this branch first."
  exit 1
fi
REMOTE=$(git rev-parse "$REMOTE_REF")
if [ "$LOCAL" != "$REMOTE" ]; then
  AHEAD=$(git rev-list --count "origin/$BR..HEAD")
  if [ "$AHEAD" -gt 0 ]; then
    echo "ABORT: $AHEAD local commit(s) are not on origin — push them first (never reset them away)."
    exit 1
  fi
  BEHIND=$(git rev-list --count "HEAD..origin/$BR")
  RESCUE_BASE="refs/arena/rescue/$(date -u +%Y%m%d%H%M%S)-${LOCAL:0:12}"
  RESCUE_REF="$RESCUE_BASE"
  RESCUE_SUFFIX=1
  ZERO_OID="${LOCAL//?/0}"
  while git show-ref --verify --quiet "$RESCUE_REF"; do
    RESCUE_REF="${RESCUE_BASE}-${RESCUE_SUFFIX}"
    RESCUE_SUFFIX=$((RESCUE_SUFFIX + 1))
  done
  if ! git update-ref --create-reflog "$RESCUE_REF" "$LOCAL" "$ZERO_OID"; then
    echo "ABORT: could not create local recovery ref $RESCUE_REF; refusing to move HEAD." >&2
    exit 1
  fi
  echo "== local recovery ref (not a branch): $RESCUE_REF ($LOCAL)"
  echo "== behind $BEHIND commit(s): git reset --mixed origin/$BR"
  git reset --mixed "$REMOTE" >/dev/null
  # Worktree may be stale (reset-to-base) or already carry origin content.
  # Stash tracked diffs as insurance (a copy always survives), then materialize.
  if ! git diff --quiet || ! git diff --cached --quiet; then
    STASH_MESSAGE="restore.sh pre-materialize $(date -u +%Y%m%d%H%M%S)"
    if ! git stash push -q -m "$STASH_MESSAGE"; then
      echo "ABORT: could not stash tracked edits; refusing to checkout and discard them." >&2
      echo "Tracked edits remain in the worktree; HEAD may already be at origin/$BR." >&2
      exit 1
    fi
    git checkout -- .
    echo "== tracked edits preserved in: $(git stash list -1 --format='%gd')"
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

bash "$SCRIPT_DIR/_setup_local_jvm_env.sh"
echo "RESTORE DONE → next: scripts/test_local.sh | scripts/git_actions_ci.sh | scripts/mutate.py --help"
