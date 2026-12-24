#!/usr/bin/env bash
# `traces.before`: makes `traces.dir` a checkout (a git worktree) of the trace branch of the branch checked out.
# A branch with no trace branch yet starts from the base branch's.
set -euo pipefail

BASE=${SIMUL_TRACES_BASE:-main}
DIR=${SIMUL_TRACES_DIR:-build/simul/traces}
BRANCH=${GITHUB_HEAD_REF:-$(git branch --show-current)}
[ -n "$BRANCH" ] || BRANCH=$BASE
ours="simul-traces/$BRANCH"

pushed=$(git rev-parse -q --verify "refs/remotes/origin/$ours^{commit}" || true)
for branch in "$BASE" "$BRANCH"; do
  git fetch -q --no-tags origin "+refs/heads/simul-traces/$branch:refs/remotes/origin/simul-traces/$branch" 2>/dev/null || true
done
on_origin() { git rev-parse -q --verify "refs/remotes/origin/$1^{commit}" >/dev/null; }

if [ "$(git -C "$DIR" rev-parse --show-prefix 2>/dev/null || echo outside)" != "" ]; then
  git worktree prune
  if on_origin "$ours"; then from="origin/$ours"
  elif on_origin "simul-traces/$BASE"; then from="origin/simul-traces/$BASE"
  elif git rev-parse -q --verify "refs/heads/$ours" >/dev/null; then from="$ours"
  else from=$(git commit-tree "$(git hash-object -t tree /dev/null)" -m "Traces" </dev/null)
  fi
  rm -rf "$DIR"
  git worktree add -q -B "$ours" "$DIR" "$from"
  echo "$DIR is $ours"
  exit 0
fi

# On a feature's trace branch a recording is committed as soon as it is over, so a trace changed and not committed
# there is one a replay wrote its coordinates into: it is put back, or the directory would never follow origin again.
# On the base branch a recording stays uncommitted (see traces-push.sh), and is left.
here=$(git -C "$DIR" branch --show-current)
[ "$here" = "simul-traces/$BASE" ] || git -C "$DIR" checkout -q -- .
unsaved=$(git -C "$DIR" status --porcelain --untracked-files=no)

if [ "$here" != "$ours" ]; then
  [ -z "$unsaved" ] || { echo "$DIR holds recordings that were not kept, of $here: left as it is"; exit 0; }
  if on_origin "$ours"; then git -C "$DIR" checkout -q -B "$ours" "origin/$ours"
  elif git rev-parse -q --verify "refs/heads/$ours" >/dev/null; then git -C "$DIR" checkout -q "$ours"
  else git -C "$DIR" checkout -q -B "$ours" "origin/simul-traces/$BASE"
  fi
  echo "$DIR is $ours"
  exit 0
fi

on_origin "$ours" || exit 0
head=$(git -C "$DIR" rev-parse HEAD)
[ "$head" != "$(git rev-parse "origin/$ours")" ] || exit 0
[ -z "$unsaved" ] || { echo "$DIR holds recordings that were not kept: origin's traces are not taken"; exit 0; }
# What is here and was never pushed (a push that failed) is kept: only a checkout that had what origin had, or
# nothing of its own yet, moves to what origin has now.
if [ "$head" = "$pushed" ] || git merge-base --is-ancestor "$head" "origin/simul-traces/$BASE" 2>/dev/null; then
  git -C "$DIR" reset -q --hard "origin/$ours"
  echo "$DIR is $ours, as origin has it"
else
  echo "$DIR holds a commit that was not pushed: origin's traces are not taken"
fi
