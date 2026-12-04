#!/bin/sh
#
# render-scoop-manifest.sh <version> <SHA256SUMS> <base-url> [owner/repo]. Prints the Scoop
# manifest for a release (ING-66): packaging/scoop/ingot.json.tmpl with the Windows archive URL
# under <base-url> and its checksum read from <SHA256SUMS> (sha256sum output that lists
# ingot-<version>-windows-x64.zip). Fails if the Windows archive is missing.
# Used by release.yml; the rendered ingot.json is attached to the release. Publishing it to a
# bucket is a manual step until the repository is public (RELEASING.md).
set -eu

version=$1
sums=$2
base_url=${3%/}
repo=${4:-romulofebasi/ingot}
here=$(cd "$(dirname "$0")/.." && pwd)
template="$here/packaging/scoop/ingot.json.tmpl"

file="ingot-$version-windows-x64.zip"
sum=$(awk -v f="$file" '{ n = $2; sub(/^\*/, "", n) } n == f { print $1 }' "$sums")
case "$sum" in
    *[!0-9a-f]* | "") sum= ;;
esac
if [ "${#sum}" != 64 ]; then
    echo "render-scoop-manifest: no SHA-256 for $file in $sums" >&2
    exit 1
fi

sed -e "s|@VERSION@|$version|g" \
    -e "s|@BASE_URL@|$base_url|g" \
    -e "s|@REPO@|$repo|g" \
    -e "s|@SHA256_WINDOWS_X64@|$sum|g" \
    "$template"
