#!/bin/sh
# STD-11: task identity and description are separate path segments.
# STD-13: the documented exceptions are bot branch families and the exact names
# listed in the repository's .github/grandfathered-branches file (GITFLOW.md).
set -eu
fail() {
    printf '%s\n' 'Invalid branch name. Expected type/TASK-ID/description (lowercase kebab-case description), main or release/vMAJOR.' >&2
    exit 1
}
[ "$#" -eq 1 ] || fail
branch=$1
# Reject whitespace/control characters before line-based matching.
case "$branch" in ''|*[!A-Za-z0-9/._-]*) fail;; esac
if printf '%s\n' "$branch" | LC_ALL=C grep -Eq '^(main|release/v(0|[1-9][0-9]*)|(feat|fix|docs|chore|ci|refactor|test|build|perf|style|revert)/[A-Z][A-Z0-9]*-[1-9][0-9]*/[a-z0-9]+(-[a-z0-9]+)*)$'; then
    exit 0
fi
# Branches created by Dependabot, Renovate and the GitHub merge queue.
case "$branch" in *..*) fail;; esac
if printf '%s\n' "$branch" | LC_ALL=C grep -Eq '^(dependabot|renovate|gh-readonly-queue)(/[A-Za-z0-9._-]+)+$'; then
    exit 0
fi
# Exact names that existed before the repository adopted STD-11, one per line.
root=$(git rev-parse --show-toplevel 2>/dev/null) || fail
list="$root/.github/grandfathered-branches"
if [ -f "$list" ] && LC_ALL=C grep -Fxq -e "$branch" "$list"; then
    exit 0
fi
fail
