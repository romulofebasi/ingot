#!/bin/sh
# STD-13: after adoption, .github/grandfathered-branches may only lose entries.
# A pull request reads the list from its own tree, so an added line would let it
# approve its own branch name. CI compares with origin/$GITHUB_BASE_REF; a local
# run compares with the merge-base of the default branch, or skips when there is none.
set -eu
root=$(git rev-parse --show-toplevel)
cd "$root"
list=.github/grandfathered-branches
entries() { grep -Ev '^[[:space:]]*(#|$)' | LC_ALL=C sort -u; }

if [ -n "${GITHUB_BASE_REF:-}" ]; then
    ref="refs/remotes/origin/$GITHUB_BASE_REF"
    git rev-parse -q --verify "$ref^{commit}" >/dev/null 2>&1 ||
        git fetch -q --no-tags origin "+refs/heads/$GITHUB_BASE_REF:$ref" >/dev/null 2>&1 || true
    if ! base=$(git rev-parse -q --verify "$ref^{commit}" 2>/dev/null); then
        printf '%s\n' "Cannot resolve the pull request base origin/$GITHUB_BASE_REF to check $list." >&2
        exit 1
    fi
else
    default=$(git symbolic-ref -q --short refs/remotes/origin/HEAD 2>/dev/null || true)
    if [ -z "$default" ] && git rev-parse -q --verify refs/remotes/origin/main >/dev/null 2>&1; then
        default=origin/main
    fi
    if [ -z "$default" ] || ! base=$(git merge-base HEAD "$default" 2>/dev/null); then
        printf '%s\n' "[grandfathered-branches] no default-branch base found; shrink-only check skipped locally (CI enforces it)." >&2
        exit 0
    fi
fi

# Before adoption the base has neither the list nor the checker: the adoption PR creates the list.
if ! git cat-file -e "$base:$list" 2>/dev/null && ! git cat-file -e "$base:scripts/check-branch-name.sh" 2>/dev/null; then
    exit 0
fi
[ -f "$list" ] || exit 0

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
{ git show "$base:$list" 2>/dev/null || true; } | entries >"$tmp/old"
entries <"$list" >"$tmp/new"
LC_ALL=C comm -13 "$tmp/old" "$tmp/new" >"$tmp/added"
if [ -s "$tmp/added" ]; then
    printf '%s\n' "$list may only shrink after adoption. Added entries:" >&2
    sed 's/^/  /' "$tmp/added" >&2
    exit 1
fi
