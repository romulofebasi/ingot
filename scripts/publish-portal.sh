#!/bin/sh
#
# publish-portal.sh validate|publish. The Gradle Plugin Portal steps of the release workflow
# (ING-84, RELEASING.md):
#
# - validate: `:ingot-gradle-plugin:publishPlugins --validate-only`, the Portal checks the
#   plugin built in this checkout. The stage job runs it after scripts/publish-stage.sh.
# - publish: `:ingot-gradle-plugin:publishStagedPlugin`, the staged plugin in
#   build/staging/repository uploaded as it is. The publish job runs it.
#
# A version the Portal already has is success, not an error, so a re-run is safe: the
# plugin's page answering 200 skips the request, and a refusal whose reason says the version
# already exists (a version still waiting for the Portal's approval has no page yet) passes.
# Any other refusal fails. GRADLE_PORTAL_URL, read by the plugin-publish plugin, also moves
# the page check (scripts/publish-portal-dry-run.sh points both at a local stand-in). Reads
# GRADLE_PUBLISH_KEY and GRADLE_PUBLISH_SECRET from the environment.
set -eu
cd "$(git rev-parse --show-toplevel)"

say() { echo "publish-portal: $*"; }
fail() { echo "publish-portal: $*" >&2; exit 1; }

usage="usage: scripts/publish-portal.sh validate|publish"
[ "$#" = 1 ] || fail "$usage"
case "$1" in
    validate) set -- :ingot-gradle-plugin:publishPlugins --validate-only ;;
    publish) set -- :ingot-gradle-plugin:publishStagedPlugin ;;
    *) fail "$usage" ;;
esac

version=$(sed -n 's/^version=//p' gradle.properties)
portal=${GRADLE_PORTAL_URL:-https://plugins.gradle.org}
# The plugin's own page, not its m2 marker: the Portal's m2 redirects to Maven Central, which
# may already have the marker, so the marker says nothing about the Portal.
page="$portal/plugin/br.com.febasi.ingot/$version"
if [ "$(curl -sS -o /dev/null -w '%{http_code}' "$page" || true)" = 200 ]; then
    say "the plugin $version is already on the Plugin Portal; nothing to do"
    exit 0
fi

log=$(mktemp)
trap 'rm -f "$log"' EXIT INT TERM
# No configuration cache: the credentials and the signing key must never be written to a
# cache entry.
status=0
./gradlew --no-configuration-cache "$@" > "$log" 2>&1 || status=$?
cat "$log"
[ "$status" != 0 ] || exit 0

# The plugin-publish plugin prints the Portal's reason after "Server responded with:".
if grep -q 'Server responded with' "$log" \
    && grep -qiE 'already (exists|been published|published)' "$log"; then
    say "the Plugin Portal already has the plugin $version; nothing to do"
    exit 0
fi
fail "the Plugin Portal step failed"
