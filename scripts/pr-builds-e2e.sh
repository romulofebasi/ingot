#!/bin/sh
# shellcheck disable=SC2030,SC2031 # library() keeps its git environment in a subshell on purpose
#
# pr-builds-e2e.sh: pull request builds without the libraries' git credentials, end to end
# (ING-83, docs/pr-builds.md). The PR builds e2e workflow runs it in three jobs:
#
#   tools <out>           build this checkout's CLI, Gradle plugin and Maven extension as
#                         0.0.0-pr-builds-e2e into <out> (the CLI and a Maven repository)
#   worker <tools> <out> <standin|private>
#                         the trusted worker: check scripts/pr-builds-e2e/ingot.lock against
#                         the private library's host and export it as a bundle into <out>
#   pr <tools> <bundle>   the pull-request job: with no credential and a git that fails if
#                         it is run, import the bundle into a Gradle and a Maven project and
#                         build both, locked
#   library <dir>         write the private library as a git repository into <dir>, the same
#                         commit every time, so the committed lock pins it wherever it lives
#
# The private library is github.com/romulofebasi/ingot-e2e-private. `worker ... private` reads
# it with INGOT_E2E_READ_TOKEN, required (see docs/pr-builds.md#the-end-to-end-run);
# `worker ... standin` reads a local bare repository that `library` writes, through git's
# url.insteadOf. Either way the lock, the bundle and the pull-request job are the same.
#
# Needs git, JDK 25 and, for `pr`, Maven 3.9 or newer. Not part of `check`.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
here="$root/scripts/pr-builds-e2e"
version=0.0.0-pr-builds-e2e
url=https://github.com/romulofebasi/ingot-e2e-private.git

say() { echo "pr-builds-e2e: $*"; }
fail() { echo "pr-builds-e2e: $*" >&2; exit 1; }

# The library's single commit: fixed names and dates, and no user configuration, so its id is
# the one ingot.lock pins.
library() { # library <dir>
    dir=$1
    [ ! -e "$dir" ] || fail "$dir exists"
    mkdir -p "$dir/src/main/java/e2e/privatelib"
    printf '[package]\nname = "ingot-e2e-private"\n' > "$dir/ingot.toml"
    cat > "$dir/src/main/java/e2e/privatelib/Greeting.java" <<'EOF'
package e2e.privatelib;

/** The private library of the Ingot pull request builds e2e run (ING-83). */
public final class Greeting {
    private Greeting() {
    }

    public static String text() {
        return "hello from a private library";
    }
}
EOF
    (
        cd "$dir"
        export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
        export GIT_AUTHOR_NAME="Ingot e2e" GIT_AUTHOR_EMAIL=e2e@example.invalid GIT_AUTHOR_DATE="2026-12-06T00:00:00+0000"
        export GIT_COMMITTER_NAME="Ingot e2e" GIT_COMMITTER_EMAIL=e2e@example.invalid GIT_COMMITTER_DATE="2026-12-06T00:00:00+0000"
        git init -q -b main
        git add -A
        git -c commit.gpgsign=false commit -q -m "ingot-e2e-private 1.0.0"
        git -c tag.gpgsign=false tag v1.0.0
    )
}

tools() { # tools <out>
    out=$1
    mkdir -p "$out"
    (cd "$root" && ./gradlew --no-daemon --quiet -Pversion="$version" -Dmaven.repo.local="$out/m2" \
        :ingot-cli:installDist :ingot-gradle-plugin:publishToMavenLocal :ingot-maven-extension:publishToMavenLocal)
    rm -rf "$out/ingot"
    cp -R "$root/ingot-cli/build/install/ingot" "$out/ingot"
    [ "$("$out/ingot/bin/ingot" --version)" = "ingot $version" ] || fail "the CLI is not $version"
}

worker() { # worker <tools> <out> <standin|private>
    ingot="$1/ingot/bin/ingot"
    out=$2
    tmp=$(mktemp -d)
    # The token file, if any, goes with the directory on every exit.
    trap 'rm -rf "$tmp"' EXIT INT TERM
    export INGOT_HOME="$tmp/ingot-home"
    export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL="$tmp/gitconfig"
    : > "$GIT_CONFIG_GLOBAL"
    case "$3" in
        private)
            [ -n "${INGOT_E2E_READ_TOKEN:-}" ] || fail "worker private: INGOT_E2E_READ_TOKEN is not set in the ingot-e2e environment"
            say "worker: reading $url with INGOT_E2E_READ_TOKEN"
            # The token goes into a file only the credential helper reads, and out of the
            # environment, so neither Ingot's JVM nor anything it starts inherits it.
            (umask 077 && printf '%s\n' "$INGOT_E2E_READ_TOKEN" > "$tmp/token")
            unset INGOT_E2E_READ_TOKEN
            git config --global credential.https://github.com.helper \
                "!f() { echo username=x-access-token; printf 'password='; cat '$tmp/token'; }; f"
            ;;
        standin)
            unset INGOT_E2E_READ_TOKEN
            say "worker: the private library is a local stand-in for $url, with the same commit"
            library "$tmp/library"
            git clone -q --bare "$tmp/library" "$tmp/ingot-e2e-private.git"
            git config --global "url.file://$tmp/ingot-e2e-private.git.insteadOf" "$url"
            ;;
        *) fail "worker needs standin or private" ;;
    esac
    project="$tmp/project"
    mkdir -p "$project"
    cp "$here/ingot.toml" "$here/ingot.lock" "$project/"
    # As the trusted-export recipe does: the hosts must agree with the lock before it is exported.
    "$ingot" -C "$project" lock --locked --refresh
    rm -rf "$out"
    "$ingot" -C "$project" fetch --export "$out"
    [ -f "$out/ingot.provenance" ] || fail "the export wrote no provenance record"
}

pr() { # pr <tools> <bundle>
    tools=$1
    bundle=$2
    ingot="$tools/ingot/bin/ingot"
    # No credential reaches this job: checked in the runner's own system, global and local git
    # configuration, before this script replaces it.
    if git config --show-origin --get-regexp '^credential' 2>/dev/null; then
        fail "a git credential helper is configured in the pull-request job"
    fi
    [ -z "${INGOT_E2E_READ_TOKEN:-}" ] || fail "INGOT_E2E_READ_TOKEN is set in the pull-request job"
    tmp=$(mktemp -d)
    trap 'rm -rf "$tmp"' EXIT INT TERM
    export INGOT_HOME="$tmp/ingot-home"
    export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
    # INGOT_GIT would choose another git than the failing one below.
    unset MAVEN_OPTS MAVEN_ARGS INGOT_GIT
    # git itself fails if anything runs it.
    mkdir -p "$tmp/no-git"
    cat > "$tmp/no-git/git" <<EOF
#!/bin/sh
echo "git \$*" >> "$tmp/git-calls.log"
echo "pr-builds-e2e: git must not run in the pull-request job" >&2
exit 97
EOF
    chmod +x "$tmp/no-git/git"
    PATH="$tmp/no-git:$PATH"
    export PATH

    app_sources() { # app_sources <project dir>
        mkdir -p "$1/src/main/java/app"
        cat > "$1/src/main/java/app/App.java" <<'EOF'
package app;

public final class App {
    public static void main(String[] args) {
        System.out.println(e2e.privatelib.Greeting.text());
    }
}
EOF
        cp "$here/ingot.toml" "$here/ingot.lock" "$1/"
        "$ingot" -C "$1" fetch --import "$bundle"
    }

    # Gradle, Kotlin DSL, with this checkout's wrapper and plugin.
    dir="$tmp/gradle-app"
    app_sources "$dir"
    cp "$root/gradlew" "$dir/"
    mkdir -p "$dir/gradle"
    cp -R "$root/gradle/wrapper" "$dir/gradle/"
    cat > "$dir/settings.gradle.kts" <<EOF
pluginManagement {
    repositories {
        maven { url = uri("file://$tools/m2") }
        gradlePluginPortal()
        mavenCentral()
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
    implementation(ingot("github.com/romulofebasi/ingot-e2e-private"))
}
EOF
    say "Gradle: full build, locked, from the imported bundle"
    # JAVA_HOME, when set, also wins over an org.gradle.java.home in ~/.gradle/gradle.properties.
    (cd "$dir" && ./gradlew --no-daemon --quiet --no-configuration-cache ${JAVA_HOME:+"-Dorg.gradle.java.home=$JAVA_HOME"} \
        build -Pingot.locked=true) ||
        fail "the Gradle build failed"
    [ -f "$dir/build/libs/app.jar" ] || fail "the Gradle build produced no jar"

    # Maven, with this checkout's extension.
    dir="$tmp/maven-app"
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
      <groupId>github.com.romulofebasi</groupId>
      <artifactId>ingot-e2e-private</artifactId>
      <version>1.0.0</version>
    </dependency>
  </dependencies>
</project>
EOF
    # The local repository starts as a copy of the tools' one, which holds the extension.
    cp -R "$tools/m2" "$tmp/m2"
    printf '<settings/>\n' > "$tmp/settings.xml"
    say "Maven: full build, locked, from the imported bundle"
    (cd "$dir" && mvn --batch-mode --no-transfer-progress --quiet -s "$tmp/settings.xml" -Dmaven.repo.local="$tmp/m2" \
        -Dingot.locked=true verify) || fail "the Maven build failed"
    [ -f "$dir/target/app-1.0.0.jar" ] || fail "the Maven build produced no jar"

    if [ -s "$tmp/git-calls.log" ]; then
        cat "$tmp/git-calls.log" >&2
        fail "git ran in the pull-request job"
    fi
    rm -rf "$tmp"
    say "ok: the Gradle and the Maven build used the imported private library, with no credential and no git"
}

case "${1:-}" in
    library) library "$2" ;;
    tools) tools "$2" ;;
    worker) worker "$2" "$3" "${4:-}" ;;
    pr) pr "$2" "$3" ;;
    *) fail "usage: pr-builds-e2e.sh library <dir> | tools <out> | worker <tools> <out> <standin|private> | pr <tools> <bundle>" ;;
esac
