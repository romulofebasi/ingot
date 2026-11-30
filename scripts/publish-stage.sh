#!/bin/sh
#
# publish-stage.sh [--ephemeral-key] [--no-rebuild]. Builds every publication of the release
# into build/staging/repository, the Maven Central bundle, without uploading anything (ING-46,
# RELEASING.md):
#
# 1. Stage: `publishAllPublicationsToStagingRepository`, signed with the in-memory key in
#    SIGNING_KEY and SIGNING_PASSWORD.
# 2. Check: scripts/check-bundle.sh verifies the layout, the POMs, the checksums and every
#    signature against the public key (KEYS, or the ephemeral key).
# 3. Rebuild: a second, unsigned build of HEAD in a fresh git worktree, without the build
#    cache, must produce byte-identical jars, POMs and module metadata. Skipped with
#    --no-rebuild, and when the working tree has uncommitted changes (the rebuild sees HEAD).
#
# --ephemeral-key generates a throwaway signing key in a temporary GnuPG home instead of
# reading SIGNING_KEY: the dry run of the Publish dry run workflow and of a local checkout.
# Needs git, gpg, unzip and xmllint.
set -eu
cd "$(git rev-parse --show-toplevel)"

ephemeral=false
rebuild=true
for arg in "$@"; do
    case "$arg" in
        --ephemeral-key) ephemeral=true ;;
        --no-rebuild) rebuild=false ;;
        *) echo "usage: scripts/publish-stage.sh [--ephemeral-key] [--no-rebuild]" >&2; exit 2 ;;
    esac
done

say() { echo "publish-stage: $*"; }
fail() { echo "publish-stage: $*" >&2; exit 1; }

version=$(sed -n 's/^version=//p' gradle.properties)
staging=build/staging/repository
tmp=$(mktemp -d)
worktree=""
cleanup() {
    [ -z "$worktree" ] || git worktree remove --force "$worktree" 2>/dev/null || true
    rm -rf "$tmp"
}
trap cleanup EXIT INT TERM

if [ "$ephemeral" = true ]; then
    say "generating a throwaway signing key"
    export GNUPGHOME="$tmp/gnupg"
    mkdir -m 700 "$GNUPGHOME"
    SIGNING_PASSWORD=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
    gpg --batch --quiet --pinentry-mode loopback --passphrase "$SIGNING_PASSWORD" \
        --quick-gen-key "Ingot publish dry run <dry-run@invalid>" rsa3072 sign 1d
    SIGNING_KEY=$(gpg --batch --pinentry-mode loopback --passphrase "$SIGNING_PASSWORD" --armor --export-secret-keys)
    export SIGNING_KEY SIGNING_PASSWORD
    gpg --batch --armor --export > "$tmp/keys.asc"
    keys="$tmp/keys.asc"
    unset GNUPGHOME
else
    [ -n "${SIGNING_KEY:-}" ] || fail "SIGNING_KEY is not set; pass --ephemeral-key for a dry run"
    keys=KEYS
fi

say "staging $version into $staging"
rm -rf build/staging
# No configuration cache: the signing key must never be written to a cache entry.
./gradlew --no-configuration-cache publishAllPublicationsToStagingRepository
sh scripts/check-bundle.sh "$staging" "$version" "$keys"

if [ "$rebuild" = false ]; then
    say "rebuild skipped (--no-rebuild)"
    exit 0
fi
if [ -n "$(git status --porcelain)" ]; then
    say "rebuild skipped: the working tree has uncommitted changes and the rebuild would see HEAD"
    exit 0
fi

say "rebuilding HEAD in a fresh worktree to compare the artifacts byte for byte"
worktree="$tmp/rebuild"
git worktree add --quiet --detach "$worktree" HEAD
(
    cd "$worktree"
    unset SIGNING_KEY SIGNING_PASSWORD
    ./gradlew --no-configuration-cache --no-build-cache publishAllPublicationsToStagingRepository
)

# Signatures differ on every run (they carry a timestamp); maven-metadata.xml records the
# publication time and is not part of the bundle. Everything else must be identical.
compared=0
differ=0
for f in $(cd "$staging" && find . -type f ! -name '*.asc' ! -name '*.asc.*' ! -name 'maven-metadata.xml*' | sort); do
    compared=$((compared + 1))
    if ! cmp -s "$staging/$f" "$worktree/$staging/$f"; then
        echo "publish-stage: differs from the rebuild: $f" >&2
        differ=$((differ + 1))
    fi
done
other=$(cd "$worktree/$staging" && find . -type f ! -name '*.asc' ! -name '*.asc.*' ! -name 'maven-metadata.xml*' | wc -l | tr -d ' ')
[ "$other" = "$compared" ] || fail "the rebuild staged $other files, the first build $compared"
[ "$differ" = 0 ] || fail "$differ of $compared files differ from the rebuild: the build is not reproducible"
say "reproducible: $compared files identical in a second build"
