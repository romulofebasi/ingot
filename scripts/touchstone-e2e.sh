#!/bin/sh
#
# touchstone-e2e.sh [version]: the public path, end to end (ING-86, ADR-0030). A consumer of
# the reference package github.com/romulofebasi/ingot-touchstone is locked and built the way
# the README tells users to, with a released Ingot (default 0.11.1), from an empty INGOT_HOME,
# anonymously over HTTPS:
#
#   1. standalone: `ingot run` with the released CLI, then `ingot outdated` must show 1.1.0,
#      `ingot why` must explain 1.0.0, and a `require` trust policy with the demo key and
#      `bind = "message"` must accept the signed tags of 1.0.0 and, through `ingot update`,
#      1.1.0 (and one with another key must refuse them);
#   2. Gradle: the plugin from Maven Central (`mavenCentral()` in pluginManagement);
#   3. Maven: the extension from Maven Central.
#
# Nothing of this checkout is on the class path; only its Gradle wrapper is used. git runs
# without the system or global configuration and without any token, so no credential helper
# can authenticate a request. Network steps are retried, for GitHub and Maven Central rate
# limits and transient failures.
#
#   INGOT   an ingot binary to use instead of downloading the release's CLI
#   MVN     the Maven command (default mvn; Maven 3.9 or newer)
#
# Needs curl, git, ssh-keygen, JDK 25 (JAVA_HOME or on PATH) and Maven. Not part of `check`;
# the Touchstone e2e workflow runs it weekly.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
version=${1:-0.11.1}
mvn=${MVN:-mvn}

package=github.com/romulofebasi/ingot-touchstone
locked=1.0.0
newer=1.1.0
# The demo signing key of touchstone's tags (docs/trust.md#a-public-example-touchstone).
key="ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIO00KklAZwi2Mt0DJdSqsLvJ/S9i0O/xzWXV+Q7SQLHl ingot-touchstone release"
fingerprint="SHA256:mm0q+/0bzBbVYroqF6t7qk9pJzINqLneZNUYmteUGvc"

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
export GIT_TERMINAL_PROMPT=0
unset GH_TOKEN GITHUB_TOKEN GIT_ASKPASS SSH_ASKPASS MAVEN_OPTS MAVEN_ARGS

say() { echo "touchstone-e2e: $*"; }
fail() { echo "touchstone-e2e: $*" >&2; exit 1; }

# retry <command...>: up to 4 attempts, 20, 40 and 60 seconds apart.
retry() {
    attempt=1
    until "$@"; do
        [ "$attempt" -ge 4 ] && return 1
        say "attempt $attempt failed; retrying in $((attempt * 20))s: $*"
        sleep $((attempt * 20))
        attempt=$((attempt + 1))
    done
}

# A fresh, empty Ingot home per lane, so each lane fetches touchstone from GitHub.
home() { # home <lane>
    export INGOT_HOME="$tmp/home-$1"
    mkdir -p "$INGOT_HOME"
}

# The released CLI, checked against the release's SHA256SUMS.
if [ -n "${INGOT:-}" ]; then
    ingot=$INGOT
else
    case "$(uname -s)" in Darwin) os=macos ;; Linux) os=linux ;; *) fail "no CLI for $(uname -s)" ;; esac
    case "$(uname -m)" in arm64|aarch64) arch=arm64 ;; x86_64|amd64) arch=x64 ;; *) fail "no CLI for $(uname -m)" ;; esac
    archive="ingot-$version-$os-$arch.tar.gz"
    base="https://github.com/romulofebasi/ingot/releases/download/v$version"
    say "downloading $archive"
    retry curl -fsSL -o "$tmp/$archive" "$base/$archive" || fail "cannot download $archive"
    retry curl -fsSL -o "$tmp/SHA256SUMS" "$base/SHA256SUMS" || fail "cannot download SHA256SUMS"
    expected=$(awk -v f="$archive" '$2 == f || $2 == "*" f { print $1 }' "$tmp/SHA256SUMS")
    if command -v sha256sum >/dev/null 2>&1; then
        actual=$(sha256sum "$tmp/$archive" | awk '{ print $1 }')
    else
        actual=$(shasum -a 256 "$tmp/$archive" | awk '{ print $1 }')
    fi
    [ -n "$expected" ] && [ "$expected" = "$actual" ] || fail "$archive does not match SHA256SUMS"
    tar -xzf "$tmp/$archive" -C "$tmp"
    ingot="$tmp/ingot-$version-$os-$arch/ingot"
fi
[ "$("$ingot" --version)" = "ingot $version" ] || fail "the CLI reports $("$ingot" --version), not $version"

app_sources() { # app_sources <project dir>
    mkdir -p "$1/src/main/java/app"
    cat > "$1/src/main/java/app/Main.java" <<'EOF'
package app;

import br.com.febasi.touchstone.Fineness;

public final class Main {
    public static void main(String[] args) {
        System.out.println(Fineness.parse("18K"));
    }
}
EOF
    printf '[package]\nname = "app"\njava = "25"\nmain = "app.Main"\n\n[dependencies]\n"%s" = "%s"\n' \
        "$package" "$locked" > "$1/ingot.toml"
}

# 1. Standalone, with the released CLI.
home standalone
dir="$tmp/standalone"
app_sources "$dir"
say "standalone: ingot run"
out=$(retry "$ingot" -C "$dir" run) || fail "ingot run failed: $out"
printf '%s\n' "$out"
[ "$(printf '%s\n' "$out" | tail -n 1)" = "750 (18K)" ] || fail "ingot run did not print 750 (18K)"
grep -q "^version = \"$locked\"" "$dir/ingot.lock" || fail "ingot.lock does not lock $package $locked"
grep -q "^source = \"https://$package.git\"" "$dir/ingot.lock" || fail "ingot.lock does not read $package over HTTPS"

say "standalone: ingot outdated"
out=$(retry "$ingot" -C "$dir" outdated) || fail "ingot outdated failed: $out"
printf '%s\n' "$out"
printf '%s\n' "$out" | grep -q "^$package  *$locked .*$newer" || fail "ingot outdated does not show $newer for $package"

say "standalone: ingot why"
out=$("$ingot" -C "$dir" why "$package") || fail "ingot why failed: $out"
printf '%s\n' "$out"
printf '%s\n' "$out" | grep -q "ingot.toml:" || fail "ingot why does not name the requirement in ingot.toml"

trust() { # trust <ssh public key line>: a require policy bound to the message
    cp "$dir/ingot.toml.plain" "$dir/ingot.toml"
    printf '\n[trust]\nmode = "require"\n\n[trust-signers]\ntouchstone = { ssh = "%s" }\n\n[trust-packages]\n"%s" = { signers = ["touchstone"], bind = "message" }\n' \
        "$1" "$package" >> "$dir/ingot.toml"
}
cp "$dir/ingot.toml" "$dir/ingot.toml.plain"

say "standalone: a require trust policy with the demo key and bind = \"message\""
trust "$key"
out=$(retry "$ingot" -C "$dir" lock 2>&1) || fail "the trust policy refused touchstone: $out"
grep -q "^signer = \"ssh:$fingerprint\"" "$dir/ingot.lock" || fail "ingot.lock records no signer ssh:$fingerprint"
grep -q '^binding = "message"' "$dir/ingot.lock" || fail "ingot.lock records no binding = \"message\""
grep -E '^(signer|binding) = ' "$dir/ingot.lock"

say "standalone: ingot update to $newer under the same policy"
out=$(retry "$ingot" -C "$dir" update "$package" 2>&1) || fail "ingot update refused touchstone $newer: $out"
printf '%s\n' "$out"
grep -q "^version = \"$newer\"" "$dir/ingot.lock" || fail "ingot update did not lock $package $newer"
grep -q "^signer = \"ssh:$fingerprint\"" "$dir/ingot.lock" || fail "ingot.lock records no signer for $newer"

say "standalone: the same policy with another key refuses the tag"
ssh-keygen -q -t ed25519 -N '' -C other -f "$tmp/other"
trust "$(cat "$tmp/other.pub")"
rm "$dir/ingot.lock"
if out=$("$ingot" -C "$dir" lock 2>&1); then
    fail "a trust policy with another key accepted touchstone"
fi
printf '%s\n' "$out" | grep -q "ssh:$fingerprint" || fail "the refusal does not name the signing key: $out"
printf '%s\n' "$out" | head -n 3

# 2. Gradle, the plugin from Maven Central.
home gradle
dir="$tmp/gradle"
app_sources "$dir"
cp "$root/gradlew" "$dir/"
mkdir -p "$dir/gradle"
cp -R "$root/gradle/wrapper" "$dir/gradle/"
printf 'toolchainVersion=25\n' > "$dir/gradle/gradle-daemon-jvm.properties"
cat > "$dir/settings.gradle.kts" <<EOF
pluginManagement {
    repositories {
        mavenCentral()
    }
}

plugins {
    id("br.com.febasi.ingot") version "$version"
}

rootProject.name = "app"
EOF
cat > "$dir/build.gradle.kts" <<EOF
plugins {
    application
}

application {
    mainClass = "app.Main"
}

dependencies {
    implementation(ingot("$package"))
}
EOF
say "Gradle: ./gradlew run, the plugin $version from Maven Central"
out=$(cd "$dir" && retry ./gradlew --no-daemon --quiet --no-configuration-cache run) || fail "the Gradle project did not build: $out"
printf '%s\n' "$out"
[ "$(printf '%s\n' "$out" | tail -n 1)" = "750 (18K)" ] || fail "the Gradle run did not print 750 (18K)"
grep -q "^version = \"$locked\"" "$dir/ingot.lock" || fail "the Gradle build did not lock $package $locked"

# 3. Maven, the extension from Maven Central.
home maven
dir="$tmp/maven"
app_sources "$dir"
mkdir -p "$dir/.mvn"
cat > "$dir/.mvn/extensions.xml" <<EOF
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>$version</version>
  </extension>
</extensions>
EOF
cat > "$dir/pom.xml" <<EOF
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>app</groupId>
  <artifactId>app</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>github.com.romulofebasi</groupId>
      <artifactId>ingot-touchstone</artifactId>
      <version>$locked</version>
    </dependency>
  </dependencies>
</project>
EOF
printf '<settings/>\n' > "$tmp/settings.xml"
say "Maven: mvn verify, the extension $version from Maven Central ($("$mvn" --version | head -n 1))"
(cd "$dir" && retry "$mvn" --batch-mode --no-transfer-progress --quiet -s "$tmp/settings.xml" \
    -Dmaven.repo.local="$tmp/m2" verify) || fail "the Maven project did not build"
[ -f "$dir/target/app-1.0.0.jar" ] || fail "the Maven build produced no jar"
grep -q "^version = \"$locked\"" "$dir/ingot.lock" || fail "the Maven build did not lock $package $locked"

say "ok: $package $locked locks and builds anonymously with Ingot $version (standalone, Gradle, Maven); outdated shows $newer; the signed tag passes a bound require policy"
