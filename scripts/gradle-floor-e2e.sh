#!/bin/sh
#
# gradle-floor-e2e.sh: the published settings plugin on the oldest Gradle it supports, as a user
# gets it (ING-102, ADR-0031). It publishes this checkout's plugin into a private Maven
# repository, then builds a Kotlin DSL project that applies it from there, on a Gradle
# ingot.gradleFloor daemon running on the floor JDK (ingot.bridgeRelease):
#
#   1. the build compiles and runs against a git package, with the configuration cache, and the
#      second run reuses the cache entry;
#   2. the same build passes with isolated projects on;
#   3. the package's compiled output declares org.gradle.jvm.version = the floor JDK;
#   4. on the Gradle release before the floor, the plugin refuses the build and names the floor.
#
# FLOOR_JAVA_HOME is the floor JDK (CI sets it from JAVA_HOME_17_X64); this checkout itself
# builds with the JDK its toolchain asks for. The Gradle distributions come from
# services.gradle.org through the wrapper. Not part of `check`; the "Gradle floor" job runs it.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
: "${FLOOR_JAVA_HOME:?set FLOOR_JAVA_HOME to a JDK of ingot.bridgeRelease}"
floor=$(sed -n 's/^ingot.gradleFloor=//p' "$root/gradle.properties")
floor_java=$(sed -n 's/^ingot.bridgeRelease=//p' "$root/gradle.properties")
below=${BELOW_FLOOR:-8.7}
version=0.0.0-floor-e2e

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export INGOT_HOME="$tmp/ingot-home"
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null

say() { echo "gradle-floor-e2e: $*"; }
fail() { echo "gradle-floor-e2e: $*" >&2; exit 1; }
g() { git -c user.name=e2e -c user.email=e2e@example.com -c commit.gpgsign=false -c tag.gpgsign=false "$@"; }

m2="$tmp/m2"
say "publishing this checkout's plugin as $version"
(cd "$root" && ./gradlew --no-daemon --quiet -Pversion="$version" -Dmaven.repo.local="$m2" \
    :ingot-gradle-plugin:publishToMavenLocal)

# The git package the project depends on. It declares the floor release: a JDK $floor_java
# compiler cannot target a newer one.
lib="$tmp/repos/lib"
mkdir -p "$lib/src/main/java/e2e"
printf '[package]\nname = "lib"\njava = "%s"\n' "$floor_java" > "$lib/ingot.toml"
cat > "$lib/src/main/java/e2e/Lib.java" <<'EOF'
package e2e;

public final class Lib {
    private Lib() {
    }

    public static String greeting() {
        return "hello from a git package";
    }
}
EOF
(cd "$lib" && g init -q -b main && g add -A && g commit -qm init && g tag v1.0.0)

app="$tmp/app"
mkdir -p "$app/src/main/java/app" "$app/gradle/wrapper"
cp "$root/gradlew" "$app/"
cp "$root/gradle/wrapper/gradle-wrapper.jar" "$app/gradle/wrapper/"
wrapper() { # wrapper <gradle version>
    printf 'distributionUrl=https\\://services.gradle.org/distributions/gradle-%s-bin.zip\n' "$1" \
        > "$app/gradle/wrapper/gradle-wrapper.properties"
}
printf '[package]\nname = "app"\njava = "%s"\n\n[dependencies]\n"example.com/e2e/lib" = { version = "1.0.0", git = "file://%s" }\n' \
    "$floor_java" "$lib" > "$app/ingot.toml"
cat > "$app/settings.gradle.kts" <<EOF
pluginManagement {
    repositories {
        maven { url = uri("file://$m2") }
        gradlePluginPortal()
    }
}

plugins {
    id("br.com.febasi.ingot") version "$version"
}

rootProject.name = "app"
EOF
cat > "$app/build.gradle.kts" <<'EOF'
plugins {
    application
}

dependencies {
    implementation(ingot("example.com/e2e/lib"))
}

application {
    mainClass = "app.App"
}
EOF
cat > "$app/src/main/java/app/App.java" <<'EOF'
package app;

public final class App {
    public static void main(String[] args) {
        System.out.println(e2e.Lib.greeting());
    }
}
EOF

gradle() { # gradle <args>: the project's wrapper on the floor JDK, in a daemon of its own
    (cd "$app" && JAVA_HOME="$FLOOR_JAVA_HOME" ./gradlew --no-daemon --stacktrace "$@") 2>&1
}

wrapper "$floor"
say "Gradle $floor on $("$FLOOR_JAVA_HOME/bin/java" -version 2>&1 | head -1)"
out=$(gradle --version) || fail "gradle --version failed: $out"
case "$out" in *"Gradle $floor"*) ;; *) fail "the wrapper does not run Gradle $floor: $out" ;; esac

out=$(gradle run --configuration-cache) || fail "the first build failed: $out"
case "$out" in *"hello from a git package"*) ;; *) fail "the app did not run: $out" ;; esac
case "$out" in *"Configuration cache entry stored"*) ;; *) fail "no configuration cache entry was stored: $out" ;; esac
say "first build: ran, configuration cache stored"

out=$(gradle run --configuration-cache) || fail "the second build failed: $out"
case "$out" in *"Reusing configuration cache"*) ;; *) fail "the second build did not reuse the configuration cache: $out" ;; esac
say "second build: configuration cache reused"

out=$(gradle run -Dorg.gradle.unsafe.isolated-projects=true) || fail "the build failed with isolated projects: $out"
case "$out" in *"hello from a git package"*) ;; *) fail "the app did not run with isolated projects: $out" ;; esac
say "isolated projects: passed"

module=$(find "$INGOT_HOME/build" -name 'lib-1.0.0.module' | head -1)
[ -n "$module" ] || fail "no compiled output of lib in $INGOT_HOME/build"
grep -q "\"org.gradle.jvm.version\": $floor_java" "$module" || fail "$module does not declare org.gradle.jvm.version $floor_java"
say "lib's module metadata declares org.gradle.jvm.version $floor_java"

wrapper "$below"
if out=$(gradle help); then
    fail "Gradle $below was not refused: $out"
fi
want="the Ingot plugin needs Gradle $floor or newer, and this build runs Gradle $below"
case "$out" in *"$want"*) ;; *) fail "Gradle $below failed without naming the floor: $out" ;; esac
say "Gradle $below: refused, naming $floor"
say "ok"
