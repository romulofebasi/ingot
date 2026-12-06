#!/bin/sh
#
# check-versions.sh (TOOLCHAIN.md in febasi-standards). The Java release is declared in
# every file a tool reads, and none of them reads the others. Compare them by major and
# report every disagreement at once.
set -eu
cd "$(git rev-parse --show-toplevel)"

major() { printf '%s' "$1" | sed -E 's/[^0-9]*([0-9]+).*/\1/'; }

expected=$(major "$(sed -n 's/^ingot.javaRelease=//p' gradle.properties)")
status=0
check() {
    if [ "$2" != "$expected" ]; then
        printf 'check-versions: %s declares Java %s, gradle.properties declares %s\n' "$1" "${2:-nothing}" "$expected" >&2
        status=1
    fi
}

check .java-version "$(major "$(cat .java-version)")"
check .tool-versions "$(major "$(sed -n 's/^java //p' .tool-versions)")"
# Numeric pins only: the bridges job names its floor JDK through BRIDGE_JAVA, checked below.
check .github/workflows/ci.yml "$(major "$(sed -n 's/^ *java-version: *"\{0,1\}\([0-9]\)/\1/p' .github/workflows/ci.yml | sort -u)")"
check .github/workflows/native.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/native.yml)")"
check .github/workflows/release.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/release.yml | sort -u)")"
check .github/workflows/publish-dry-run.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/publish-dry-run.yml | sort -u)")"
check .github/workflows/publish-smoke.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/publish-smoke.yml | sort -u)")"
check .github/workflows/intellij.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/intellij.yml)")"

# The release of the modules the bridges load (ADR-0031): below the toolchain's, and the JDK the
# floor job of ci.yml tests them on.
bridge=$(major "$(sed -n 's/^ingot.bridgeRelease=//p' gradle.properties)")
if [ -z "$bridge" ] || [ "$bridge" -ge "$expected" ]; then
    printf 'check-versions: gradle.properties declares ingot.bridgeRelease=%s, which must be below ingot.javaRelease=%s\n' \
        "${bridge:-nothing}" "$expected" >&2
    status=1
fi
floor=$(major "$(sed -n 's/^ *BRIDGE_JAVA: *//p' .github/workflows/ci.yml | sort -u)")
if [ "$floor" != "$bridge" ]; then
    printf 'check-versions: .github/workflows/ci.yml tests the bridges on Java %s, gradle.properties declares ingot.bridgeRelease=%s\n' \
        "${floor:-nothing}" "$bridge" >&2
    status=1
fi

[ "$status" = 0 ] && printf 'check-versions: Java %s everywhere, bridges on Java %s\n' "$expected" "$bridge"
exit "$status"
