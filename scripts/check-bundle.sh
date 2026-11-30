#!/bin/sh
#
# check-bundle.sh <repository-dir> <version> <public-keys-file>. Checks a staged Maven
# repository before it is uploaded to Maven Central (ING-46, RELEASING.md), so a bundle that
# Central would reject, or that would ship something it should not, fails here:
#
# - exactly the published components, each at <version>: the Maven extension, the Gradle
#   plugin and its marker, and nothing else (no ingot-core, no ingot-bench);
# - every jar component has its jar, sources jar and javadoc jar; the bridge jars embed
#   ingot-core and their POMs declare no dependency; the marker depends on the plugin only;
# - every POM has the metadata Central requires: name, description, url, license, developer,
#   organization and SCM;
# - every file has .md5 and .sha1 checksums that match, and an .asc signature that gpg
#   verifies with a key from <public-keys-file> (KEYS for a release).
#
# Needs gpg, openssl, unzip and xmllint. Prints one line per component, lists every problem,
# and exits non-zero if there is any.
set -eu

repo=${1:?usage: scripts/check-bundle.sh <repository-dir> <version> <public-keys-file>}
version=${2:?usage: scripts/check-bundle.sh <repository-dir> <version> <public-keys-file>}
keys=${3:?usage: scripts/check-bundle.sh <repository-dir> <version> <public-keys-file>}
[ -d "$repo" ] || { echo "check-bundle: $repo is not a directory" >&2; exit 1; }
[ -f "$keys" ] || { echo "check-bundle: $keys is not a file" >&2; exit 1; }
for tool in gpg openssl unzip xmllint; do
    command -v "$tool" > /dev/null || { echo "check-bundle: $tool is not on PATH" >&2; exit 1; }
done

group=br.com.febasi.ingot
group_dir=br/com/febasi/ingot
expected="br.com.febasi.ingot.gradle.plugin
ingot-gradle-plugin
ingot-maven-extension"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export GNUPGHOME="$tmp/gnupg"
mkdir -m 700 "$GNUPGHOME"
gpg --batch --quiet --import "$keys" 2>/dev/null
fingerprints=$(gpg --batch --with-colons --list-keys | sed -n 's/^fpr:::::::::\([0-9A-F]*\):$/\1/p')
[ -n "$fingerprints" ] || { echo "check-bundle: no public key in $keys" >&2; exit 1; }

problems=0
problem() { echo "check-bundle:   $*" >&2; problems=$((problems + 1)); }

# The components present: every directory that holds a POM.
found=$(cd "$repo" && find . -name '*.pom' | sed 's#^\./##' | awk -F/ '{ print $(NF-2) }' | sort -u)
if [ "$found" != "$expected" ]; then
    problem "components: expected [$(printf '%s ' $expected)], found [$(printf '%s ' $found)]"
fi
stray=$(cd "$repo" && find . -type f ! -path "./$group_dir/*" | sed 's#^\./##')
[ -z "$stray" ] || problem "files outside $group_dir: $stray"

pom_value() { # pom_value <pom> <path below project, as /a/b>
    xpath=$(printf '%s' "$2" | sed 's#/\([a-zA-Z]*\)#/*[local-name()="\1"]#g')
    xmllint --xpath "string(/*[local-name()=\"project\"]$xpath)" "$1" 2>/dev/null || true
}

verified() { # verified <file>: the signature verifies with one of the imported keys
    status=$(gpg --batch --status-fd 1 --verify "$1.asc" "$1" 2>/dev/null || true)
    signer=$(printf '%s\n' "$status" | sed -n 's/^\[GNUPG:\] VALIDSIG \([0-9A-F]*\) .*/\1/p')
    [ -n "$signer" ] && printf '%s\n' "$fingerprints" | grep -qx "$signer"
}

for artifact in $expected; do
    dir="$repo/$group_dir/$artifact/$version"
    base="$dir/$artifact-$version"
    pom="$base.pom"
    before=$problems
    if [ ! -f "$pom" ]; then
        problem "$artifact: no $artifact-$version.pom"
        continue
    fi

    for field in /groupId /artifactId /version /name /description /url /licenses/license/name \
        /licenses/license/url /developers/developer/name /organization/name /scm/url /scm/connection; do
        [ -n "$(pom_value "$pom" "$field")" ] || problem "$artifact: the POM has no $field"
    done
    [ "$(pom_value "$pom" /groupId)" = "$group" ] || problem "$artifact: groupId is not $group"
    [ "$(pom_value "$pom" /version)" = "$version" ] || problem "$artifact: version is not $version"
    [ "$(pom_value "$pom" /licenses/license/name)" = "Apache-2.0" ] || problem "$artifact: the license is not Apache-2.0"

    dependencies=$(xmllint --xpath 'count(//*[local-name()="dependencies"]/*[local-name()="dependency"])' "$pom" 2>/dev/null || echo 0)
    if [ "$(pom_value "$pom" /packaging)" = pom ]; then
        # A plugin marker: a POM whose one dependency is the plugin.
        [ "$dependencies" = 1 ] && [ "$(pom_value "$pom" /dependencies/dependency/artifactId)" = ingot-gradle-plugin ] &&
            [ "$(pom_value "$pom" /dependencies/dependency/version)" = "$version" ] ||
            problem "$artifact: the marker must depend on ingot-gradle-plugin $version only"
    else
        [ "$dependencies" = 0 ] || problem "$artifact: the POM declares $dependencies dependencies; the jar embeds ingot-core and needs none"
        for suffix in .jar -sources.jar -javadoc.jar; do
            [ -s "$base$suffix" ] || problem "$artifact: no $artifact-$version$suffix"
        done
        if [ -s "$base.jar" ]; then
            unzip -l "$base.jar" | grep -q 'br/com/febasi/ingot/resolve/' || problem "$artifact: the jar does not embed ingot-core"
        fi
        if [ -s "$base-sources.jar" ]; then
            unzip -l "$base-sources.jar" | grep -q 'br/com/febasi/ingot/resolve/.*\.java' || problem "$artifact: the sources jar does not embed the ingot-core sources"
        fi
    fi

    files=$(find "$dir" -type f ! -name '*.asc' ! -name '*.md5' ! -name '*.sha1' ! -name '*.sha256' ! -name '*.sha512' | sort)
    for f in $files; do
        name=${f##*/}
        [ "$(cat "$f.md5" 2>/dev/null)" = "$(openssl dgst -md5 -r "$f" | cut -d' ' -f1)" ] || problem "$name: missing or wrong .md5"
        [ "$(cat "$f.sha1" 2>/dev/null)" = "$(openssl dgst -sha1 -r "$f" | cut -d' ' -f1)" ] || problem "$name: missing or wrong .sha1"
        if [ ! -f "$f.asc" ]; then
            problem "$name: no .asc signature"
        elif ! verified "$f"; then
            problem "$name: the signature does not verify with a key from $keys"
        fi
    done

    count=$(find "$dir" -type f | wc -l | tr -d ' ')
    if [ "$problems" = "$before" ]; then
        echo "check-bundle: ok  $group:$artifact:$version ($count files, signed, checksummed)"
    else
        echo "check-bundle: bad $group:$artifact:$version" >&2
    fi
done

if [ "$problems" != 0 ]; then
    echo "check-bundle: $problems problems in $repo" >&2
    exit 1
fi
echo "check-bundle: $repo is a complete, signed bundle for $version"
