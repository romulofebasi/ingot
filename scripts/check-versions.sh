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
check .github/workflows/ci.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/ci.yml)")"
check .github/workflows/native.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/native.yml)")"
check .github/workflows/release.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/release.yml | sort -u)")"
check .github/workflows/publish-dry-run.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/publish-dry-run.yml | sort -u)")"
check .github/workflows/publish-smoke.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/publish-smoke.yml | sort -u)")"
check .github/workflows/intellij.yml "$(major "$(sed -n 's/^ *java-version: *//p' .github/workflows/intellij.yml)")"

[ "$status" = 0 ] && printf 'check-versions: Java %s everywhere\n' "$expected"
exit "$status"
