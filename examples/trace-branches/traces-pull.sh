#!/usr/bin/env bash
# `traces.before`: makes `traces.dir` a checkout (a git worktree) of the trace branch of the branch checked out.
# A branch with no trace branch yet starts from the base branch's.
set -euo pipefail

BASE=${SIMUL_TRACES_BASE:-main}
DIR=${SIMUL_TRACES_DIR:-build/simul/traces}
BRANCH=${GITHUB_HEAD_REF:-$(git branch --show-current)}
[ -n "$BRANCH" ] || BRANCH=$BASE
ours="simul-traces/$BRANCH"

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

unsaved=$(git -C "$DIR" status --porcelain)
if [ "$(git -C "$DIR" branch --show-current)" != "$ours" ]; then
  [ -z "$unsaved" ] || { echo "$DIR holds traces that were not kept, of $(git -C "$DIR" branch --show-current): left as it is"; exit 0; }
  if on_origin "$ours"; then git -C "$DIR" checkout -q -B "$ours" "origin/$ours"
  elif git rev-parse -q --verify "refs/heads/$ours" >/dev/null; then git -C "$DIR" checkout -q "$ours"
  else git -C "$DIR" checkout -q -B "$ours" "origin/simul-traces/$BASE"
  fi
  echo "$DIR is $ours"
elif [ -z "$unsaved" ] && on_origin "$ours" && [ "$(git -C "$DIR" rev-parse HEAD)" != "$(git rev-parse "origin/$ours")" ]; then
  git -C "$DIR" reset -q --hard "origin/$ours"
  echo "$DIR is $ours, as origin has it"
fi
