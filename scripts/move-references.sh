#!/bin/sh
# Rewrite references to the repository after a transfer, in every tracked text file except
# CHANGELOG.md (generated; old links redirect) and this script, which rewrites nothing in itself. Review the diff and commit it in a pull request.
#
# Usage: scripts/move-references.sh <old owner/repo> <new owner/repo>
# Example: scripts/move-references.sh romulofebasi/ingot febasi-labs/ingot
set -eu
old=${1:?usage: scripts/move-references.sh <old owner/repo> <new owner/repo>}
new=${2:?usage: scripts/move-references.sh <old owner/repo> <new owner/repo>}
cd "$(git rev-parse --show-toplevel)"
# Match the slug only as a whole path segment pair, so "owner/ingot-other" is left alone and "owner/ingot.git" is moved.
pattern="$old"'([^A-Za-z0-9_-]|$)'
git grep -lI -e "$old" -- . ':!CHANGELOG.md' ':!scripts/move-references.sh' | while IFS= read -r f; do
    sed -E "s#$pattern#$new\\1#g" "$f" > "$f.tmp" && cat "$f.tmp" > "$f" && rm "$f.tmp"
    printf 'updated  %s\n' "$f"
done
left=$(git grep -lE -e "$pattern" -- . ':!CHANGELOG.md' ':!scripts/move-references.sh' | wc -l | tr -d ' ')
echo "files still mentioning $old: $left"
