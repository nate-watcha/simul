#!/usr/bin/env bash
# `traces.after <trace>...`: the traces just recorded, as one commit on the trace branch of the branch checked out.
# The base branch's own traces are pushed only where SIMUL_TRACES_PUSH_BASE=true (the nightly).
set -euo pipefail

BASE=${SIMUL_TRACES_BASE:-main}
BRANCH=${GITHUB_HEAD_REF:-$(git branch --show-current)}
[ -n "$BRANCH" ] || { echo "no branch is checked out: kept here"; exit 0; }
if [ "$BRANCH" = "$BASE" ] && [ "${SIMUL_TRACES_PUSH_BASE:-}" != "true" ]; then
  echo "on $BASE: kept here"
  exit 0
fi

tracking="refs/remotes/origin/simul-traces/$BRANCH"
git fetch -q --no-tags origin "+refs/heads/simul-traces/$BRANCH:$tracking" 2>/dev/null || true
parent=$(git rev-parse -q --verify "$tracking^{commit}" || true)

GIT_INDEX_FILE=$(mktemp -u)
export GIT_INDEX_FILE
trap 'rm -f "$GIT_INDEX_FILE"' EXIT
[ -z "$parent" ] || git read-tree "$parent"
for trace in "$@"; do
  git update-index --add --cacheinfo "100644,$(git hash-object -w -- "$trace"),$trace"
done
tree=$(git write-tree)
if [ -n "$parent" ] && [ "$tree" = "$(git rev-parse "$parent^{tree}")" ]; then exit 0; fi

commit=$(git commit-tree "$tree" ${parent:+-p "$parent"} -m "Traces of $BRANCH: $# recorded")
git push -q origin "$commit:refs/heads/simul-traces/$BRANCH"
echo "$# pushed to simul-traces/$BRANCH"
