#!/bin/sh
#
# corpus-selftest.sh: the failure paths of scripts/corpus.sh, offline (ING-78). Each case
# builds a local upstream repository with a tag and an entry that claims `unsupported` at the
# build step, then breaks an earlier step. corpus.sh must exit 1 and name that step: a broken
# fetch or adapt never passes as "unsupported, as claimed".
#
#   1. adapt.patch does not apply                -> step adapt failed
#   2. git archive fails after writing its output (a git shim on PATH)
#                                                -> step adapt failed
#   3. EXPECT_STEP names adapt, and the patch does not apply
#                                                -> step setup failed
#   4. the tag points to another commit          -> step fetch failed
#
# No ingot is run: every case stops before lock. Needs git and tar.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
trap 'rm -rf "$tmp"; exit 130' INT TERM
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
export GIT_AUTHOR_NAME=selftest GIT_AUTHOR_EMAIL=selftest@example.com
export GIT_COMMITTER_NAME=selftest GIT_COMMITTER_EMAIL=selftest@example.com
unset GITHUB_ACTIONS

fail() { echo "corpus-selftest: $*" >&2; exit 1; }

# A local upstream with one source file, tagged rel-1.0.0.
up="$tmp/upstream"
mkdir -p "$up/src/main/java/lib"
echo 'package lib; public class Lib {}' > "$up/src/main/java/lib/Lib.java"
git init -q "$up"
git -C "$up" add -A
git -C "$up" commit -q -m upstream
git -C "$up" tag rel-1.0.0
commit=$(git -C "$up" rev-parse HEAD)

# entry <name> <expect step> [commit]: an entry claiming unsupported, with an error that the
# log of a broken step would also hold, so only the step decides.
entry() {
    e="$tmp/entries/$1"
    mkdir -p "$e/consumer"
    cat > "$e/entry.env" <<EOF
UPSTREAM=$up
TAG=rel-1.0.0
COMMIT=${3:-$commit}
SUBDIR=
VERSION=1.0.0
OUTCOME=unsupported
SMOKE=never
EXPECT_STEP=$2
EXPECT_ERROR=e
EOF
    printf '[package]\nname = "lib"\n' > "$e/ingot.toml"
    printf '[package]\nname = "smoke"\n' > "$e/consumer/ingot.toml"
    echo "$e"
}

# expect <case> <step> <command...>: corpus.sh must exit 1 and name the step.
expect() {
    what=$1 step=$2
    shift 2
    if "$@" > "$tmp/out" 2>&1; then
        cat "$tmp/out" >&2
        fail "$what: corpus.sh passed"
    fi
    grep -q "step $step failed" "$tmp/out" || { cat "$tmp/out" >&2; fail "$what: no \"step $step failed\""; }
    if grep -q "as claimed" "$tmp/out"; then
        cat "$tmp/out" >&2
        fail "$what: reported as claimed"
    fi
    echo "corpus-selftest: $what: step $step failed, as expected"
}

export INGOT=true

e=$(entry bad-patch build)
printf 'diff --git a/missing.txt b/missing.txt\n--- a/missing.txt\n+++ b/missing.txt\n@@ -1 +1 @@\n-a\n+b\n' > "$e/adapt.patch"
expect "a patch that does not apply" adapt sh "$root/scripts/corpus.sh" "$e"

e=$(entry bad-archive build)
mkdir -p "$tmp/shim"
real_git=$(command -v git)
cat > "$tmp/shim/git" <<EOF
#!/bin/sh
# A git archive that writes the whole tree and still fails, as one cut off half way would.
for a in "\$@"; do
    if [ "\$a" = archive ]; then "$real_git" "\$@"; echo "shim: archive failed" >&2; exit 1; fi
done
exec "$real_git" "\$@"
EOF
chmod +x "$tmp/shim/git"
expect "a failing git archive" adapt env PATH="$tmp/shim:$PATH" sh "$root/scripts/corpus.sh" "$e"

e=$(entry expects-adapt adapt)
cp "$tmp/entries/bad-patch/adapt.patch" "$e/adapt.patch"
expect "EXPECT_STEP=adapt" setup sh "$root/scripts/corpus.sh" "$e"

e=$(entry moved-tag build 0000000000000000000000000000000000000000)
expect "a tag on another commit" fetch sh "$root/scripts/corpus.sh" "$e"

echo "corpus-selftest: all cases passed"
