#!/bin/sh
#
# publish-central.sh <repository-dir> <version> [--validate-only]. Uploads a staged repository
# (scripts/publish-stage.sh) to Maven Central through the Central Portal Publisher API
# (https://central.sonatype.org/publish/publish-portal-api/) and waits for the result
# (ING-46, RELEASING.md). Only the release workflow runs it.
#
# - Default: publishingType=AUTOMATIC. Central validates the bundle and publishes it; the
#   script returns as soon as the deployment is PUBLISHING (or PUBLISHED): from then on the
#   publication is Central's own work and cannot be undone, and waiting for it can take from
#   minutes to hours. The release workflow's "Confirm on Maven Central" job watches for the
#   artifacts off the critical path (ING-84). Set PUBLISH_CENTRAL_WAIT=published to wait
#   here instead. Central releases are immutable.
# - --validate-only: publishingType=USER_MANAGED. Central validates the bundle (signatures
#   against the public keyservers, POM rules, checksums), the script waits for VALIDATED and
#   then drops the deployment, so nothing is published. Used for pre-release tags.
#
# A version already on Maven Central is not uploaded again, so a re-run of a release job that
# failed after this step is safe. Reads MAVEN_CENTRAL_USERNAME and MAVEN_CENTRAL_PASSWORD (a
# Central Portal user token) from the environment and never prints them. Needs curl and zip.
set -eu

usage="usage: scripts/publish-central.sh <repository-dir> <version> [--validate-only]"
repo=${1:?$usage}
version=${2:?$usage}
mode=${3:-publish}
case "$mode" in
    publish) type=AUTOMATIC ;;
    --validate-only) type=USER_MANAGED ;;
    *) echo "$usage" >&2; exit 2 ;;
esac
: "${MAVEN_CENTRAL_USERNAME:?MAVEN_CENTRAL_USERNAME is not set}"
: "${MAVEN_CENTRAL_PASSWORD:?MAVEN_CENTRAL_PASSWORD is not set}"

api=https://central.sonatype.com/api/v1/publisher
probe=https://repo1.maven.org/maven2/br/com/febasi/ingot/ingot-maven-extension/$version/ingot-maven-extension-$version.pom
timeout=${PUBLISH_CENTRAL_TIMEOUT:-3600}

say() { echo "publish-central: $*"; }
fail() { echo "publish-central: $*" >&2; exit 1; }

if [ "$mode" = publish ] && curl -fsS -o /dev/null --head "$probe" 2>/dev/null; then
    say "$version is already on Maven Central; nothing to upload"
    exit 0
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM

# The header lives in a file readable only by this user, never on a command line.
umask 077
token=$(printf '%s:%s' "$MAVEN_CENTRAL_USERNAME" "$MAVEN_CENTRAL_PASSWORD" | base64 | tr -d '\n')
[ "${GITHUB_ACTIONS:-}" != true ] || echo "::add-mask::$token"
printf 'Authorization: Bearer %s\n' "$token" > "$tmp/auth"
unset token
umask 022

# The bundle is the repository layout without maven-metadata.xml, which Central maintains.
bundle="$tmp/ingot-$version.zip"
(cd "$repo" && find . -type f ! -name 'maven-metadata.xml*' | sed 's#^\./##' | sort | zip -q -X "$bundle" -@)
say "uploading $(unzip -l "$bundle" | tail -n 1 | awk '{ print $2 }') files as ingot-$version ($type)"
id=$(curl -fsS -H @"$tmp/auth" \
    -F "bundle=@$bundle;type=application/octet-stream" \
    "$api/upload?publishingType=$type&name=ingot-$version") || fail "the upload was refused"
say "deployment $id"

state() {
    curl -fsS -X POST -H @"$tmp/auth" "$api/status?id=$id" > "$tmp/status.json" || return 0
    sed -n 's/.*"deploymentState" *: *"\([A-Z_]*\)".*/\1/p' "$tmp/status.json"
}

waited=0
last=""
while :; do
    current=$(state)
    [ "$current" = "$last" ] || say "state ${current:-unknown}"
    last=$current
    case "$current" in
        FAILED)
            cat "$tmp/status.json" >&2
            echo >&2
            fail "Central rejected the deployment; it is kept in the portal for support" ;;
        VALIDATED)
            if [ "$type" = USER_MANAGED ]; then
                curl -fsS -X DELETE -H @"$tmp/auth" "$api/deployment/$id" || fail "could not drop deployment $id; drop it in the portal"
                say "validated by Central and dropped: nothing was published"
                exit 0
            fi ;;
        PUBLISHING)
            if [ "${PUBLISH_CENTRAL_WAIT:-publishing}" != published ]; then
                say "validated; Central is publishing $version (deployment $id), which needs no further action"
                exit 0
            fi ;;
        PUBLISHED)
            say "published $version to Maven Central"
            exit 0 ;;
    esac
    [ "$waited" -lt "$timeout" ] || fail "deployment $id is still ${current:-unknown} after ${timeout}s; follow it in the portal"
    sleep 15
    waited=$((waited + 15))
done
