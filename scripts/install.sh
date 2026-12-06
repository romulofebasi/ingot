#!/bin/sh
#
# install.sh [version]. Installs the native ingot CLI from a GitHub release for this
# machine's OS and architecture, after checking the archive against the release's
# SHA256SUMS. Without a version it installs the latest release. POSIX sh, so it also runs
# as a one-liner (Windows: install.ps1):
#
#   curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | sh
#
#   INGOT_VERSION       the release to install when no argument is given (1.0.0 or v1.0.0)
#   INGOT_INSTALL_DIR   where the binary goes (default ~/.local/bin)
#   INGOT_REPO          owner/repo to download from (default romulofebasi/ingot)
#   INGOT_VERIFY_ATTESTATION
#                       1 to also verify the archive's build provenance attestation with
#                       `gh attestation verify` (needs an authenticated gh); the install fails
#                       when gh is missing or the verification fails. 0 or empty: no check;
#                       any other value is an error. The attestation must come from
#                       romulofebasi/ingot's release.yml, so it refuses another INGOT_REPO.
#                       Releases up to v0.12.0 have no attestation, so they fail it.
#
# While the repository is private, downloads go through an authenticated `gh` CLI; once
# it is public, curl is enough. Nothing runs with elevated privileges.
set -eu

# Everything runs from main, called on the last line: piped into sh, nothing runs before the
# whole script has arrived, and no command it starts can read the rest of the script from stdin.
main() {
    repo=${INGOT_REPO:-romulofebasi/ingot}
    dir=${INGOT_INSTALL_DIR:-$HOME/.local/bin}
    tag=${1:-${INGOT_VERSION:-}}
    case "$tag" in ""|v*) ;; *) tag="v$tag" ;; esac

    fail() { echo "install: $*" >&2; exit 1; }

    # The identity an attestation must have is Ingot's own, never one taken from INGOT_REPO: a
    # fork's release workflow can attest its own archives.
    attested_repo=romulofebasi/ingot
    case "${INGOT_VERIFY_ATTESTATION:-}" in
        1) verify=true
           [ "$repo" = "$attested_repo" ] || fail "INGOT_VERIFY_ATTESTATION=1 verifies only releases of $attested_repo, not of INGOT_REPO=$repo" ;;
        0|"") verify=false ;;
        *) fail "INGOT_VERIFY_ATTESTATION must be 1, 0 or empty, not '$INGOT_VERIFY_ATTESTATION'" ;;
    esac

    case "$(uname -s)" in
        Darwin) os=macos ;;
        Linux) os=linux ;;
        MINGW*|MSYS*|CYGWIN*) fail "on Windows use scripts/install.ps1 (docs/install.md)" ;;
        *) fail "no native build for $(uname -s); build from source (README.md)" ;;
    esac
    case "$(uname -m)" in
        arm64|aarch64) arch=arm64 ;;
        x86_64|amd64) arch=x64 ;;
        *) fail "no native build for $(uname -m)" ;;
    esac

    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT INT TERM

    use_gh=false
    if command -v gh >/dev/null 2>&1 && gh auth status >/dev/null 2>&1; then
        use_gh=true
    fi

    if [ -z "$tag" ]; then
        if $use_gh; then
            tag=$(gh release view -R "$repo" --json tagName -q .tagName)
        else
            tag=$(curl -fsSL "https://api.github.com/repos/$repo/releases/latest" \
                | sed -n 's/.*"tag_name": *"\([^"]*\)".*/\1/p' | head -n 1)
        fi
        [ -n "$tag" ] || fail "cannot find the latest release of $repo"
    fi
    version=${tag#v}
    archive="ingot-$version-$os-$arch.tar.gz"

    echo "install: downloading $archive from $repo $tag"
    if $use_gh; then
        gh release download "$tag" -R "$repo" -D "$tmp" -p "$archive" -p SHA256SUMS
    else
        base="https://github.com/$repo/releases/download/$tag"
        curl -fsSL -o "$tmp/$archive" "$base/$archive"
        curl -fsSL -o "$tmp/SHA256SUMS" "$base/SHA256SUMS"
    fi

    expected=$(awk -v f="$archive" '$2 == f || $2 == "*" f { print $1 }' "$tmp/SHA256SUMS")
    [ -n "$expected" ] || fail "SHA256SUMS lists no $archive"
    if command -v sha256sum >/dev/null 2>&1; then
        actual=$(sha256sum "$tmp/$archive" | awk '{ print $1 }')
    else
        actual=$(shasum -a 256 "$tmp/$archive" | awk '{ print $1 }')
    fi
    [ "$actual" = "$expected" ] || fail "checksum mismatch for $archive: expected $expected, got $actual"

    # Opt-in, and then fail closed: built by the repository's release workflow, from the tag.
    if $verify; then
        command -v gh >/dev/null 2>&1 || fail "INGOT_VERIFY_ATTESTATION=1 needs the GitHub CLI (gh) on PATH"
        gh attestation verify "$tmp/$archive" --repo "$attested_repo" \
            --signer-workflow "$attested_repo/.github/workflows/release.yml" --source-ref "refs/tags/$tag" \
            --deny-self-hosted-runners \
            || fail "the build provenance attestation of $archive did not verify; nothing was installed"
        echo "install: verified the build provenance attestation of $archive"
    fi

    tar -xzf "$tmp/$archive" -C "$tmp"
    mkdir -p "$dir"
    install -m 0755 "$tmp/ingot-$version-$os-$arch/ingot" "$dir/ingot"
    # The JVM jars of the standalone build commands (ING-16), which the binary looks for in ../lib/ingot.
    if [ -d "$tmp/ingot-$version-$os-$arch/lib" ]; then
        rm -rf "$dir/../lib/ingot"
        mkdir -p "$dir/../lib/ingot"
        cp "$tmp/ingot-$version-$os-$arch/lib/"*.jar "$dir/../lib/ingot/"
    fi
    echo "install: $("$dir/ingot" --version) installed to $dir/ingot"
    case ":$PATH:" in *":$dir:"*) ;; *) echo "install: add $dir to PATH" ;; esac
}

main "$@"
