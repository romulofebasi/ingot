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
# `unsupported` passes when it fails at EXPECT_STEP with EXPECT_ERROR in the output, and fails
# when it builds: then the matrix is out of date.
#
#   INGOT       the ingot command (default: ingot-cli/build/install/ingot/bin/ingot)
#   INGOT_HOME  kept when set, so CI can cache Maven artifacts; a fresh one otherwise
#
# Needs git, curl-free network access to GitHub and Maven Central, and a JDK 25 or newer.
# Not part of `check`; the Compatibility corpus workflow runs it weekly and on demand.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
ingot=${INGOT:-$root/ingot-cli/build/install/ingot/bin/ingot}

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
export GIT_TERMINAL_PROMPT=0
export GIT_AUTHOR_NAME=corpus GIT_AUTHOR_EMAIL=corpus@example.com
export GIT_COMMITTER_NAME=corpus GIT_COMMITTER_EMAIL=corpus@example.com
export GIT_AUTHOR_DATE=2026-01-01T00:00:00Z GIT_COMMITTER_DATE=2026-01-01T00:00:00Z
unset GH_TOKEN GITHUB_TOKEN GIT_ASKPASS SSH_ASKPASS
[ -n "${INGOT_HOME:-}" ] || export INGOT_HOME="$tmp/home"
mkdir -p "$INGOT_HOME"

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

# One entry. Prints "corpus: <name>: <outcome>" and returns 0 when the outcome matches the
# claim, or prints "corpus: <name>: step <step> failed" (a GitHub annotation in CI) and
# returns 1.
run_entry() { # run_entry <entry dir>
    dir=$(cd "$1" && pwd)
    name=$(basename "$dir")
    UPSTREAM= TAG= COMMIT= SUBDIR= VERSION= OUTCOME= SMOKE= EXPECT_STEP= EXPECT_ERROR=
    # shellcheck disable=SC1091
    . "$dir/entry.env"
    work="$tmp/$name"
    mkdir -p "$work"
    log="$work/log"
    : > "$log"

    failed() { # failed <step> <message>
        [ -n "${CORPUS_VERBOSE:-}" ] && cat "$log" >&2
        if [ "$OUTCOME" = unsupported ] && [ "$1" = "$EXPECT_STEP" ] && grep -q -- "$EXPECT_ERROR" "$log"; then
            echo "corpus: $name: unsupported, as claimed: step $1 failed with \"$EXPECT_ERROR\""
            return 0
        fi
        cat "$log" >&2
        echo "corpus: $name: step $1 failed: $2" >&2
        [ -n "${GITHUB_ACTIONS:-}" ] && echo "::error title=corpus $name, step $1::$name ($UPSTREAM $TAG): $2"
        return 1
    }

    echo "corpus: $name: $UPSTREAM $TAG ($COMMIT), claimed $OUTCOME"

    # fetch: only the pinned commit, and only if the tag still points to it.
    peeled=$(retry git ls-remote "$UPSTREAM" "refs/tags/$TAG" "refs/tags/$TAG^{}" 2>>"$log" | awk '{ c = $1 } END { print c }')
    [ "$peeled" = "$COMMIT" ] || { failed fetch "tag $TAG points to ${peeled:-nothing}, not $COMMIT"; return; }
    git init -q "$work/upstream"
    retry git -C "$work/upstream" fetch -q --depth 1 "$UPSTREAM" "$COMMIT" >>"$log" 2>&1 \
        || { failed fetch "cannot fetch $COMMIT"; return; }

    # adapt: the upstream tree, then one commit with ingot.toml and the adaptation, tagged.
    repo="$work/repo"
    git init -q "$repo"
    git -C "$work/upstream" archive "$COMMIT" | tar -x -C "$repo"
    git -C "$repo" add -A
    git -C "$repo" commit -q -m "upstream $TAG ($COMMIT)"
    pkg=$repo${SUBDIR:+/$SUBDIR}
    cp "$dir/ingot.toml" "$pkg/ingot.toml"
    if [ -f "$dir/adapt.patch" ]; then
        git -C "$repo" apply "$dir/adapt.patch" >>"$log" 2>&1 || { failed adapt "adapt.patch does not apply"; return; }
    fi
    git -C "$repo" add -A
    git -C "$repo" commit -q -m "ingot.toml and the adaptation of corpus/$name"
    git -C "$repo" tag "${SUBDIR:+$SUBDIR/}v$VERSION"

    # The consumer: one call into the library.
    app="$work/consumer"
    cp -R "$dir/consumer" "$app"
    sed "s|@GIT@|$repo|" "$dir/consumer/ingot.toml" > "$app/ingot.toml"

    retry "$ingot" -C "$app" lock >>"$log" 2>&1 || { failed lock "ingot lock failed"; return; }
    "$ingot" -C "$app" build >>"$log" 2>&1 || { failed build "ingot build failed"; return; }
    "$ingot" -C "$app" run >"$work/out" 2>>"$log" || { cat "$work/out" >>"$log"; failed smoke "ingot run failed"; return; }
    cat "$work/out" >>"$log"
    last=$(tail -n 1 "$work/out")
    [ "$last" = "$SMOKE" ] || { failed smoke "ingot run printed \"$last\", not \"$SMOKE\""; return; }

    if [ "$OUTCOME" = unsupported ]; then
        cat "$log" >&2
        echo "corpus: $name: claimed unsupported, but it builds and runs: update docs/eligibility.md" >&2
        [ -n "${GITHUB_ACTIONS:-}" ] && echo "::error title=corpus $name::claimed unsupported, but it builds and runs"
        return 1
    fi
    echo "corpus: $name: $OUTCOME, smoke printed \"$last\""
}

[ $# -gt 0 ] || { echo "usage: corpus.sh <corpus entry dir>..." >&2; exit 2; }
"$ingot" --version
status=0
for entry in "$@"; do
    run_entry "$entry" || status=1
done
exit $status
