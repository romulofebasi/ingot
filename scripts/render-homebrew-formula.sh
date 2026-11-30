#!/bin/sh
#
# render-homebrew-formula.sh <version> <SHA256SUMS> <base-url> [owner/repo]. Prints the
# Homebrew formula for a release: packaging/homebrew/ingot.rb.tmpl with the archive URLs
# under <base-url> and the checksums read from <SHA256SUMS> (sha256sum output for the
# ingot-<version>-<os>-<arch>.tar.gz archives). Fails if any platform is missing.
# Used by release.yml; the rendered ingot.rb is attached to the release. Publishing it to
# a tap is a manual step until the repository is public (RELEASING.md).
set -eu

version=$1
sums=$2
base_url=${3%/}
repo=${4:-romulofebasi/ingot}
here=$(cd "$(dirname "$0")/.." && pwd)
template="$here/packaging/homebrew/ingot.rb.tmpl"

sum() { # sum <os> <arch>
    file="ingot-$version-$1-$2.tar.gz"
    s=$(awk -v f="$file" '{ n = $2; sub(/^\*/, "", n) } n == f { print $1 }' "$sums")
    case "$s" in
        [0-9a-f]*) [ "${#s}" = 64 ] && { printf '%s' "$s"; return; } ;;
    esac
    echo "render-homebrew-formula: no SHA-256 for $file in $sums" >&2
    exit 1
}

macos_arm64=$(sum macos arm64)
macos_x64=$(sum macos x64)
linux_arm64=$(sum linux arm64)
linux_x64=$(sum linux x64)

sed -e "s|@VERSION@|$version|g" \
    -e "s|@BASE_URL@|$base_url|g" \
    -e "s|@REPO@|$repo|g" \
    -e "s|@SHA256_MACOS_ARM64@|$macos_arm64|g" \
    -e "s|@SHA256_MACOS_X64@|$macos_x64|g" \
    -e "s|@SHA256_LINUX_ARM64@|$linux_arm64|g" \
    -e "s|@SHA256_LINUX_X64@|$linux_x64|g" \
    "$template"
