#!/bin/sh
#
# publish-smoke.sh <version> [--repository <dir>]. Builds a clean Gradle project and a clean
# Maven project that consume Ingot <version> the way the README tells users to, against a
# local git package (ING-46, RELEASING.md). Run it after a release, by hand or with the
# Publish smoke workflow; nothing of this checkout is on the class path.
#
# - Without --repository: the published artifacts. The Gradle plugin is resolved once from
#   the Gradle Plugin Portal and once from Maven Central only (its marker is on both), and the
#   Maven extension from Maven Central.
# - With --repository <dir>: a staged repository (build/staging/repository from
#   scripts/publish-stage.sh) is the only place Ingot comes from, which proves before a
#   release that each staged artifact works alone, without ingot-core or anything else.
#
# Needs git, JDK 25 (JAVA_HOME or on PATH) and Maven 3.9 or newer (`mvn` on PATH, or MVN).
# Gradle comes from this checkout's wrapper.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)

version=${1:?usage: scripts/publish-smoke.sh <version> [--repository <dir>]}
repository=""
if [ "${2:-}" = --repository ]; then
    repository=$(cd "${3:?--repository needs a directory}" && pwd)
fi
mvn=${MVN:-mvn}

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export INGOT_HOME="$tmp/ingot-home"
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
unset MAVEN_OPTS MAVEN_ARGS

say() { echo "publish-smoke: $*"; }
fail() { echo "publish-smoke: $*" >&2; exit 1; }
g() { git -c user.name=smoke -c user.email=smoke@example.com -c commit.gpgsign=false -c tag.gpgsign=false "$@"; }

# The git package both projects depend on: example.com/smoke/lib 1.0.0, a local repository.
lib="$tmp/repos/lib"
mkdir -p "$lib/src/main/java/smoke"
printf '[package]\nname = "lib"\n' > "$lib/ingot.toml"
cat > "$lib/src/main/java/smoke/Lib.java" <<'EOF'
package smoke;

public final class Lib {
    private Lib() {
    }

    public static String greeting() {
        return "hello from a git package";
    }
}
EOF
(cd "$lib" && g init -q -b main && g add -A && g commit -qm init && g tag v1.0.0)

app_sources() { # app_sources <project dir>
    mkdir -p "$1/src/main/java/app"
    cat > "$1/src/main/java/app/App.java" <<'EOF'
package app;

public final class App {
    public static void main(String[] args) {
        System.out.println(smoke.Lib.greeting());
    }
}
EOF
    printf '[package]\nname = "app"\n\n[dependencies]\n"example.com/smoke/lib" = { version = "1.0.0", git = "file://%s" }\n' "$lib" > "$1/ingot.toml"
}

gradle_project() { # gradle_project <name> <pluginManagement repositories block>
    dir="$tmp/$1"
    app_sources "$dir"
    cp "$root/gradlew" "$dir/"
    mkdir -p "$dir/gradle"
    cp -R "$root/gradle/wrapper" "$dir/gradle/"
    printf 'toolchainVersion=25\n' > "$dir/gradle/gradle-daemon-jvm.properties"
    cat > "$dir/settings.gradle.kts" <<EOF
pluginManagement {
    repositories {
$2
    }
}

plugins {
    id("br.com.febasi.ingot") version "$version"
}

rootProject.name = "app"
EOF
    cat > "$dir/build.gradle.kts" <<'EOF'
plugins {
    java
}

dependencies {
    implementation(ingot("example.com/smoke/lib"))
}
EOF
    say "Gradle: $1"
    (cd "$dir" && ./gradlew --no-daemon --quiet --refresh-dependencies --no-configuration-cache build) ||
        fail "the Gradle project $1 did not build"
    [ -f "$dir/ingot.lock" ] || fail "the Gradle project $1 wrote no ingot.lock"
    [ -f "$dir/build/libs/app.jar" ] || fail "the Gradle project $1 produced no jar"
}

maven_project() { # maven_project <local repository> [extra mvn arguments]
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
    cat > "$dir/pom.xml" <<'EOF'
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
      <groupId>example.com.smoke</groupId>
      <artifactId>lib</artifactId>
      <version>1.0.0</version>
    </dependency>
  </dependencies>
</project>
EOF
    printf '<settings/>\n' > "$tmp/settings.xml"
    say "Maven: $($mvn --version | head -n 1)"
    (cd "$dir" && "$mvn" --batch-mode --no-transfer-progress --quiet -s "$tmp/settings.xml" \
        -Dmaven.repo.local="$1" verify) || fail "the Maven project did not build"
    [ -f "$dir/ingot.lock" ] || fail "the Maven project wrote no ingot.lock"
    [ -f "$dir/target/app-1.0.0.jar" ] || fail "the Maven project produced no jar"
}

if [ -n "$repository" ]; then
    say "consuming $version from $repository only"
    gradle_project gradle-staged "        maven { url = uri(\"file://$repository\") }"
    # Maven reads its local repository first; a copy of the staged one stands in for Central.
    mkdir -p "$tmp/m2"
    cp -R "$repository/." "$tmp/m2/"
    maven_project "$tmp/m2"
else
    say "consuming the published $version"
    gradle_project gradle-portal "        gradlePluginPortal()"
    gradle_project gradle-central "        mavenCentral()"
    maven_project "$tmp/m2"
fi
say "ok: Ingot $version works from a clean Gradle project and a clean Maven project"
