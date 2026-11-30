# shellcheck shell=sh
# step: Declare the GitHub Packages repository with credentials in build.gradle.kts
# kind: edit
cat > build.gradle.kts <<EOF
plugins {
    java
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
}

repositories {
    maven {
        name = "github"
        url = uri("$MAVEN_URL")
        credentials(PasswordCredentials::class)
    }
}
EOF
