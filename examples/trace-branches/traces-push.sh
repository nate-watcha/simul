#!/usr/bin/env bash
# `traces.after`: keeps what was recorded into `traces.dir`, the checkout of this branch's trace branch.
# A feature's trace branch is the base's plus ONE commit, written over by every recording: nothing piles up.
# The base branch's own traces are pushed only where SIMUL_TRACES_PUSH_BASE=true, as a commit on top.
set -euo pipefail

BASE=${SIMUL_TRACES_BASE:-main}
DIR=${SIMUL_TRACES_DIR:-build/simul/traces}
cd "$DIR"
ours=$(git branch --show-current)
branch=${ours#simul-traces/}

git add -A
if git diff --cached --quiet; then exit 0; fi

if [ "$branch" = "$BASE" ]; then
  [ "${SIMUL_TRACES_PUSH_BASE:-}" = "true" ] || { echo "on $BASE: kept here"; git reset -q; exit 0; }
  git commit -q -m "Traces of $BASE"
  git push -q origin "$ours"
  git update-ref "refs/remotes/origin/$ours" HEAD
  echo "pushed to $ours"
  exit 0
fi

has_its_commit=$(git rev-list --count "refs/remotes/origin/simul-traces/$BASE..HEAD" 2>/dev/null || git rev-list --count HEAD)
if [ "$has_its_commit" -gt 0 ]; then git commit -q --amend -m "Traces of $branch"; else git commit -q -m "Traces of $branch"; fi
git push -q --force origin "$ours"
git update-ref "refs/remotes/origin/$ours" HEAD
echo "pushed to $ours"
