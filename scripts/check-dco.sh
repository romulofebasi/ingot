#!/bin/sh
# Developer Certificate of Origin check (CONTRIBUTING.md#developer-certificate-of-origin).
# Usage: scripts/check-dco.sh <base> <head>
# Every non-merge commit in base..head must carry "Signed-off-by: <author name> <author email>".
# Commits by GitHub bots (dependabot, github-actions) are exempt: they cannot sign off.
set -eu
base=$1
head=$2
failed=0
for c in $(git rev-list --no-merges "$base..$head"); do
    name=$(git log -1 --format='%an' "$c")
    email=$(git log -1 --format='%ae' "$c")
    case "$email" in
        *'[bot]@users.noreply.github.com') continue ;;
    esac
    if git log -1 --format='%(trailers:key=Signed-off-by,valueonly)' "$c" | grep -Fqx "$name <$email>"; then
        continue
    fi
    printf '%s %s: missing "Signed-off-by: %s <%s>"\n' "$(git log -1 --format='%h' "$c")" \
        "$(git log -1 --format='%s' "$c")" "$name" "$email" >&2
    failed=1
done
if [ "$failed" -ne 0 ]; then
    echo 'Sign off with "git commit -s" (or "git rebase --signoff <base>" for existing commits).' >&2
    echo 'See CONTRIBUTING.md#developer-certificate-of-origin.' >&2
    exit 1
fi
echo 'DCO: every commit is signed off.'
