#!/usr/bin/env bash
#
# release.sh (Febasi standard, Gradle variant). Cut a release from Conventional Commits
# with git-cliff: compute the next semver, sync it into gradle.properties, run the gate,
# regenerate CHANGELOG.md, then commit and tag. Pushing the tag triggers release.yml.
#
# Requires git-cliff >= 2.2 on PATH (`brew install git-cliff`).
#
# Usage: ./scripts/release.sh               (auto version)
#        ./scripts/release.sh minor         (force: major | minor | patch)
#        ./scripts/release.sh 1.2.0-rc.1    (explicit: start or promote a pre-release)
set -Eeuo pipefail
cd "$(git rev-parse --show-toplevel)"

CLIFF="git-cliff"
BASELINE="v0.1.0"
BUMP_ARG="${1:-}"

command -v "$CLIFF" >/dev/null 2>&1 || {
  echo "git-cliff not found. Install with: brew install git-cliff" >&2
  exit 1
}

# shellcheck source=release-lib.sh
. scripts/release-lib.sh

release_preflight
NEXT="$(release_next "${BUMP_ARG}")"
VERSION="${NEXT#v}"
release_check_tag "$NEXT"
echo "Releasing $NEXT"

sed -i.bak -E "s/^version=.*/version=${VERSION}/" gradle.properties && rm -f gradle.properties.bak

sh scripts/check-versions.sh
./gradlew check --no-daemon

release_changelog "$NEXT" "$BASELINE"
release_commit_and_tag "$NEXT"
