# shellcheck shell=sh
# Shared starting points for the setup cost tasks (docs/benchmarks.md#setup-cost).
# Sourced by base.sh and verify.sh, never by a counted step: what is here is not part of
# any tool's setup.
#
# Every script runs with: HOME, PROJECT, WORKSPACE, TOKEN, MAVEN_URL, GIT_HOST, JAVA_HOME,
# MAVEN_HOME_39, MAVEN_HOME_4, GRADLE_HOME, INGOT, INGOT_VERSION, PLUGIN_REPO_URL and
# EXTENSION_REPO (set by SetupCost).
set -eu

main_java() {
  mkdir -p "$PROJECT/src/main/java/com/example/app"
  cat > "$PROJECT/src/main/java/com/example/app/Main.java" <<'EOF'
package com.example.app;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        System.out.println(com.example.bench.liba.Greeter.greet());
    }
}
EOF
}

# A Maven application that builds but does not use the library yet.
maven_app() {
  mkdir -p "$PROJECT"
  cat > "$PROJECT/pom.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example.app</groupId>
  <artifactId>app</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
</project>
EOF
  main_java
}

# A Gradle application with the settings `gradle init` writes in Gradle 9.
gradle_app() {
  mkdir -p "$PROJECT"
  printf 'rootProject.name = "app"\n' > "$PROJECT/settings.gradle.kts"
  cat > "$PROJECT/build.gradle.kts" <<'EOF'
plugins {
    java
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
}
EOF
  printf 'org.gradle.configuration-cache=true\norg.gradle.caching=true\norg.gradle.parallel=true\n' > "$PROJECT/gradle.properties"
  main_java
}

library_source() {
  mkdir -p "$PROJECT/src/main/java/com/example/bench/libr"
  cat > "$PROJECT/src/main/java/com/example/bench/libr/Release.java" <<'EOF'
package com.example.bench.libr;

public final class Release {
    private Release() {}

    public static String name() {
        return "lib-r";
    }
}
EOF
}

# A library built with Maven, already on the git host, never released.
maven_library() {
  mkdir -p "$PROJECT"
  cat > "$PROJECT/pom.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example.bench</groupId>
  <artifactId>lib-r</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
</project>
EOF
  library_source
  pushed
}

# A library built with Gradle, already on the git host, never released.
gradle_library() {
  mkdir -p "$PROJECT"
  printf 'rootProject.name = "lib-r"\n' > "$PROJECT/settings.gradle.kts"
  cat > "$PROJECT/build.gradle.kts" <<'EOF'
plugins {
    `java-library`
}

group = "com.example.bench"
version = "1.0.0"

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
}
EOF
  printf 'org.gradle.configuration-cache=true\norg.gradle.caching=true\norg.gradle.parallel=true\n' > "$PROJECT/gradle.properties"
  printf 'build/\n.gradle/\n' > "$PROJECT/.gitignore"
  library_source
  pushed
}

# The library's history is on the host (its repository exists, as for every tool).
pushed() {
  cd "$PROJECT"
  git init --quiet
  git add -A
  git commit --quiet -m "lib-r"
  git remote add origin "https://$GIT_HOST/acme/lib-r.git"
  git push --quiet -u origin main
}

# Fetches a file from the registry with the token, without putting it on the command line.
registry_has() {
  printf 'user = "bench:%s"\n' "$TOKEN" | curl -fsS --config - -o /dev/null "$MAVEN_URL/$1"
}

mvn39() { "$MAVEN_HOME_39/bin/mvn" -q "$@"; }
mvn4() { "$MAVEN_HOME_4/bin/mvn" -q "$@"; }
gradle() { "$GRADLE_HOME/bin/gradle" -q "$@"; }
