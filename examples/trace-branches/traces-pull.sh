#!/usr/bin/env bash
# `traces.before`: the traces of the base branch, then the ones of the branch checked out over them.
set -euo pipefail

BASE=${SIMUL_TRACES_BASE:-main}
BRANCH=${GITHUB_HEAD_REF:-$(git branch --show-current)}
cd "$(git rev-parse --show-toplevel)"

taken=()
for branch in "$BASE" "$BRANCH"; do
  [ -n "$branch" ] || continue
  [ "$branch" != "$BASE" ] || [ ${#taken[@]} -eq 0 ] || continue
  tracking="refs/remotes/origin/simul-traces/$branch"
  git fetch -q --no-tags origin "+refs/heads/simul-traces/$branch:$tracking" 2>/dev/null || continue
  git archive "$tracking" | tar -x
  taken+=("simul-traces/$branch")
done
[ ${#taken[@]} -eq 0 ] || echo "taken from ${taken[*]}"
