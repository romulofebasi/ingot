#!/bin/sh
#
# corpus.sh <entry>...: build entries of the compatibility corpus (ING-78) from git with an
# ingot CLI, and check that each outcome matches the one docs/eligibility.md claims.
#
# An entry is a directory corpus/<name>/ with:
#
#   entry.env     the upstream repository, the tag, the commit it must point to, the package
#                 subdirectory, the version, the claimed outcome and what the smoke prints
#   ingot.toml    the manifest added to the library, at the package root
#   adapt.patch   optional: the adaptation, a plain diff applied with `git apply`
#   consumer/     a tiny consumer: ingot.toml (@GIT@ is replaced with the local repository)
#                 and src/main/java/smoke/Main.java, which makes one call into the library
#
# Ingot reads a package's ingot.toml from its own git tree and never runs the library's build,
# so a library without one cannot be consumed as it is published. Each entry stands in for
# the commit a maintainer would add upstream, or a consumer would add in a fork: the upstream
# tree at the pinned commit, then one commit with ingot.toml and the adaptation, tagged
# v<version> (or <subdir>/v<version>) in a throwaway local repository. The upstream tree is
# never edited beyond that commit.
#
# Steps, each named in a failure: fetch (the upstream commit, checked against the tag), adapt
# (the local repository and its tag), lock (`ingot lock` in the consumer), build (`ingot
# build`) and smoke (`ingot run`, whose last line must be SMOKE). An entry whose OUTCOME is
# `unsupported` passes when it fails at EXPECT_STEP (lock, build or smoke) with EXPECT_ERROR
# in the output, and fails when it builds: then the matrix is out of date. A failure of fetch
# or adapt, or of any command the script runs, always fails the entry.
#
# Each entry runs in its own `sh` process with `set -eu`, so a failing command stops it even
# though the caller tests its status; an EXIT trap names the step that was running.
# scripts/corpus-selftest.sh checks these failure paths offline.
#
#   INGOT       the ingot command (default: ingot-cli/build/install/ingot/bin/ingot)
#   INGOT_HOME  kept when set, so CI can cache Maven artifacts; a fresh one otherwise
#
# Needs git and tar, network access to the upstream git hosts and Maven Central, and a JDK 25
# or newer. Not part of `check`; the Compatibility corpus workflow runs it weekly, on demand
# and on pull requests that touch the corpus or the resolution and build paths.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
self="$root/scripts/corpus.sh"
ingot=${INGOT:-$root/ingot-cli/build/install/ingot/bin/ingot}

# retry <command...>: up to 3 attempts, 15 and 30 seconds apart, for rate limits.
retry() {
    attempt=1
    until "$@"; do
        [ "$attempt" -ge 3 ] && return 1
        echo "corpus: attempt $attempt failed; retrying in $((attempt * 15))s" >&2
        sleep $((attempt * 15))
        attempt=$((attempt + 1))
    done
}

# report <step> <message>: the failure of an entry, with a GitHub annotation in CI.
report() {
    [ -f "$log" ] && cat "$log" >&2
    echo "corpus: $name: step $1 failed: $2" >&2
    if [ -n "${GITHUB_ACTIONS:-}" ]; then
        echo "::error title=corpus $name, step $1::$name ($UPSTREAM $TAG): $2"
    fi
}

# broken <step> <message>: fetch and adapt never match a claim; the entry fails.
broken() {
    reported=1
    report "$1" "$2"
    exit 1
}

# failed <step> <message>: lock, build or smoke failed. That is the claim of an unsupported
# entry when the step and the error are the expected ones; anything else fails the entry.
failed() {
    reported=1
    if [ "$OUTCOME" = unsupported ] && [ "$1" = "$EXPECT_STEP" ] && grep -q -- "$EXPECT_ERROR" "$log"; then
        [ -n "${CORPUS_VERBOSE:-}" ] && cat "$log" >&2
        echo "corpus: $name: unsupported, as claimed: step $1 failed with \"$EXPECT_ERROR\""
        exit 0
    fi
    report "$1" "$2"
    exit 1
}

# One entry, in this process: `corpus.sh --entry <dir> <work dir>`.
entry() {
    dir=$(cd "$1" && pwd)
    work=$2
    name=$(basename "$dir")
    log="$work/log"
    step=setup
    reported=0
    UPSTREAM= TAG= COMMIT= SUBDIR= VERSION= OUTCOME= SMOKE= EXPECT_STEP= EXPECT_ERROR=
    # A command that fails outside an explicit check still names its step.
    trap 'code=$?; if [ "$code" -ne 0 ] && [ "$reported" = 0 ]; then report "$step" "a command exited with $code"; fi' EXIT
    mkdir -p "$work"
    : > "$log"
    # shellcheck disable=SC1091
    . "$dir/entry.env"
    case "$OUTCOME" in
        works|adapted) ;;
        unsupported)
            case "$EXPECT_STEP" in
                lock|build|smoke) ;;
                *) broken setup "EXPECT_STEP must be lock, build or smoke, not \"$EXPECT_STEP\"" ;;
            esac
            [ -n "$EXPECT_ERROR" ] || broken setup "an unsupported entry needs EXPECT_ERROR" ;;
        *) broken setup "OUTCOME must be works, adapted or unsupported, not \"$OUTCOME\"" ;;
    esac
    echo "corpus: $name: $UPSTREAM $TAG ($COMMIT), claimed $OUTCOME"

    # fetch: only the pinned commit, and only if the tag still points to it.
    step=fetch
    retry git ls-remote "$UPSTREAM" "refs/tags/$TAG" "refs/tags/$TAG^{}" > "$work/refs" 2>>"$log" \
        || broken fetch "cannot list the tags of $UPSTREAM"
    peeled=$(awk '{ c = $1 } END { print c }' "$work/refs")
    [ "$peeled" = "$COMMIT" ] || broken fetch "tag $TAG points to ${peeled:-nothing}, not $COMMIT"
    git init -q "$work/upstream" >>"$log" 2>&1 || broken fetch "git init failed"
    retry git -C "$work/upstream" fetch -q --depth 1 "$UPSTREAM" "$COMMIT" >>"$log" 2>&1 \
        || broken fetch "cannot fetch $COMMIT"

    # adapt: the upstream tree, then one commit with ingot.toml and the adaptation, tagged.
    step=adapt
    repo="$work/repo"
    git init -q "$repo" >>"$log" 2>&1 || broken adapt "git init failed"
    # Through a file, not a pipe: a failing git archive must not hide behind tar's status.
    git -C "$work/upstream" archive -o "$work/upstream.tar" "$COMMIT" >>"$log" 2>&1 \
        || broken adapt "git archive of $COMMIT failed"
    tar -xf "$work/upstream.tar" -C "$repo" >>"$log" 2>&1 || broken adapt "cannot extract the upstream tree"
    rm -f "$work/upstream.tar"
    git -C "$repo" add -A >>"$log" 2>&1 || broken adapt "git add failed"
    git -C "$repo" commit -q -m "upstream $TAG ($COMMIT)" >>"$log" 2>&1 || broken adapt "cannot commit the upstream tree"
    pkg=$repo${SUBDIR:+/$SUBDIR}
    [ -d "$pkg" ] || broken adapt "the upstream tree has no directory $SUBDIR"
    # Never through a link the upstream tree may hold at that name.
    rm -f "$pkg/ingot.toml"
    cp "$dir/ingot.toml" "$pkg/ingot.toml" || broken adapt "cannot write $SUBDIR/ingot.toml"
    if [ -f "$dir/adapt.patch" ]; then
        git -C "$repo" apply "$dir/adapt.patch" >>"$log" 2>&1 || broken adapt "adapt.patch does not apply"
    fi
    git -C "$repo" add -A >>"$log" 2>&1 || broken adapt "git add failed"
    git -C "$repo" commit -q -m "ingot.toml and the adaptation of corpus/$name" >>"$log" 2>&1 \
        || broken adapt "cannot commit the adaptation"
    git -C "$repo" tag "${SUBDIR:+$SUBDIR/}v$VERSION" >>"$log" 2>&1 || broken adapt "cannot tag v$VERSION"

    # The consumer: one call into the library.
    app="$work/consumer"
    cp -R "$dir/consumer" "$app" || broken adapt "cannot copy the consumer"
    sed "s|@GIT@|$repo|" "$dir/consumer/ingot.toml" > "$app/ingot.toml" || broken adapt "cannot write the consumer manifest"

    step=lock
    retry "$ingot" -C "$app" lock >>"$log" 2>&1 || failed lock "ingot lock failed"
    step=build
    "$ingot" -C "$app" build >>"$log" 2>&1 || failed build "ingot build failed"
    step=smoke
    if ! "$ingot" -C "$app" run >"$work/out" 2>>"$log"; then
        cat "$work/out" >>"$log"
        failed smoke "ingot run failed"
    fi
    cat "$work/out" >>"$log"
    last=$(tail -n 1 "$work/out")
    [ "$last" = "$SMOKE" ] || failed smoke "ingot run printed \"$last\", not \"$SMOKE\""

    if [ "$OUTCOME" = unsupported ]; then
        broken smoke "claimed unsupported, but it builds and runs: update docs/eligibility.md"
    fi
    [ -n "${CORPUS_VERBOSE:-}" ] && cat "$log" >&2
    echo "corpus: $name: $OUTCOME, smoke printed \"$last\""
}

if [ "${1:-}" = --entry ]; then
    entry "$2" "$3"
    exit 0
fi

[ $# -gt 0 ] || { echo "usage: corpus.sh <corpus entry dir>..." >&2; exit 2; }
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
trap 'rm -rf "$tmp"; exit 130' INT TERM
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
export GIT_TERMINAL_PROMPT=0
export GIT_AUTHOR_NAME=corpus GIT_AUTHOR_EMAIL=corpus@example.com
export GIT_COMMITTER_NAME=corpus GIT_COMMITTER_EMAIL=corpus@example.com
export GIT_AUTHOR_DATE=2026-01-01T00:00:00Z GIT_COMMITTER_DATE=2026-01-01T00:00:00Z
unset GH_TOKEN GITHUB_TOKEN GIT_ASKPASS SSH_ASKPASS
[ -n "${INGOT_HOME:-}" ] || export INGOT_HOME="$tmp/home"
mkdir -p "$INGOT_HOME"
export INGOT="$ingot"

"$ingot" --version
status=0
n=0
for e in "$@"; do
    n=$((n + 1))
    # A process of its own: there `set -e` holds, which a function called as `f || x` loses.
    sh "$self" --entry "$e" "$tmp/$n" || status=1
done
exit $status
