#!/bin/sh
#
# adopt-e2e.sh: the acceptance test of `ingot init` (ING-67, ADR-0029) against real builds. It
# builds this checkout's CLI, Gradle plugin and Maven extension under a version of their own,
# publishes the plugin and the extension into a private Maven repository, then for a minimal
# Gradle Kotlin DSL project and a minimal Maven project:
#
#   1. runs `ingot init --yes`, which sets the build up;
#   2. declares one dependency on a local git package in ingot.toml, as a user would;
#   3. runs the real build (Gradle from this checkout's wrapper, `mvn` from PATH or MVN);
#   4. checks that the build wrote ingot.lock and a jar, and that `ingot init` then has
#      nothing to change.
#
# The plugin and extension versions in the edited build files come from `ingot init`, which
# writes the running Ingot version; the private repository is the only place that version
# exists. Gradle reaches it through an init script, Maven as its local repository.
#
# Needs git, JDK 25 (JAVA_HOME or on PATH) and Maven 3.9 or newer. Not part of `check`; the
# Adopt e2e workflow runs it. It rebuilds ingot-cli/build/install with the version below.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
mvn=${MVN:-mvn}
version=0.0.0-adopt-e2e

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT INT TERM
export INGOT_HOME="$tmp/ingot-home"
export GIT_CONFIG_NOSYSTEM=1
export GIT_CONFIG_GLOBAL=/dev/null
unset MAVEN_OPTS MAVEN_ARGS

say() { echo "adopt-e2e: $*"; }
fail() { echo "adopt-e2e: $*" >&2; exit 1; }
g() { git -c user.name=e2e -c user.email=e2e@example.com -c commit.gpgsign=false -c tag.gpgsign=false "$@"; }

m2="$tmp/m2"
say "building the CLI, the plugin and the extension as $version"
(cd "$root" && ./gradlew --no-daemon --quiet -Pversion="$version" -Dmaven.repo.local="$m2" \
    :ingot-cli:installDist :ingot-gradle-plugin:publishToMavenLocal :ingot-maven-extension:publishToMavenLocal)
ingot="$root/ingot-cli/build/install/ingot/bin/ingot"
[ "$("$ingot" --version)" = "ingot $version" ] || fail "the CLI reports $("$ingot" --version), not $version"

# The git package both projects depend on: example.com/e2e/lib 1.0.0, a local repository.
lib="$tmp/repos/lib"
mkdir -p "$lib/src/main/java/e2e"
printf '[package]\nname = "lib"\n' > "$lib/ingot.toml"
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

app_sources() { # app_sources <project dir>
    mkdir -p "$1/src/main/java/app"
    cat > "$1/src/main/java/app/App.java" <<'EOF'
package app;

public final class App {
    public static void main(String[] args) {
        System.out.println(e2e.Lib.greeting());
    }
}
EOF
}

# ingot init --yes, then the dependency a user would declare.
adopt() { # adopt <project dir> <expected build file edit>
    out=$("$ingot" -C "$1" init --yes) || fail "ingot init --yes failed in $1: $out"
    printf '%s\n' "$out"
    case "$out" in *"$2"*) ;; *) fail "ingot init did not report $2" ;; esac
    [ -f "$1/ingot.toml" ] || fail "ingot init wrote no ingot.toml in $1"
    printf '"example.com/e2e/lib" = { version = "1.0.0", git = "file://%s" }\n' "$lib" >> "$1/ingot.toml"
}

again() { # again <project dir>
    out=$("$ingot" -C "$1" init) || fail "a second ingot init failed in $1: $out"
    case "$out" in "nothing to change: "*) ;; *) fail "a second ingot init proposed changes in $1: $out" ;; esac
}

# Gradle, Kotlin DSL: settings with only the project name, as `gradle init` writes them.
dir="$tmp/gradle-app"
app_sources "$dir"
cp "$root/gradlew" "$dir/"
mkdir -p "$dir/gradle"
cp -R "$root/gradle/wrapper" "$dir/gradle/"
printf 'rootProject.name = "app"\n' > "$dir/settings.gradle.kts"
cat > "$dir/build.gradle.kts" <<'EOF'
plugins {
    java
}

dependencies {
    implementation(ingot("example.com/e2e/lib"))
}
EOF
adopt "$dir" "updated settings.gradle.kts"
grep -q "id(\"br.com.febasi.ingot\") version \"$version\"" "$dir/settings.gradle.kts" ||
    fail "settings.gradle.kts does not apply the plugin $version"
# The private repository stands in for Maven Central, where init points pluginManagement.
cat > "$tmp/repository.init.gradle" <<EOF
beforeSettings { settings ->
    settings.pluginManagement.repositories.maven { url = 'file://$m2' }
}
EOF
say "Gradle: $(cd "$dir" && ./gradlew --version | grep '^Gradle')"
(cd "$dir" && ./gradlew --no-daemon --quiet --no-configuration-cache -I "$tmp/repository.init.gradle" build) ||
    fail "the Gradle project did not build after ingot init"
[ -f "$dir/ingot.lock" ] || fail "the Gradle build wrote no ingot.lock"
[ -f "$dir/build/libs/app.jar" ] || fail "the Gradle build produced no jar"
again "$dir"

# Maven: a POM without .mvn.
dir="$tmp/maven-app"
app_sources "$dir"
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
      <groupId>example.com.e2e</groupId>
      <artifactId>lib</artifactId>
      <version>1.0.0</version>
    </dependency>
  </dependencies>
</project>
EOF
adopt "$dir" "wrote .mvn/extensions.xml"
grep -q "<version>$version</version>" "$dir/.mvn/extensions.xml" || fail ".mvn/extensions.xml does not name the extension $version"
printf '<settings/>\n' > "$tmp/settings.xml"
say "Maven: $("$mvn" --version | head -n 1)"
(cd "$dir" && "$mvn" --batch-mode --no-transfer-progress --quiet -s "$tmp/settings.xml" -Dmaven.repo.local="$m2" verify) ||
    fail "the Maven project did not build after ingot init"
[ -f "$dir/ingot.lock" ] || fail "the Maven build wrote no ingot.lock"
[ -f "$dir/target/app-1.0.0.jar" ] || fail "the Maven build produced no jar"
again "$dir"

say "ok: ingot init --yes sets up a Gradle and a Maven project, and their first build writes ingot.lock"
