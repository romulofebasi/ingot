# shellcheck shell=sh
# step: Add the dependency to build.gradle.kts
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

dependencies {
    implementation("com.example.bench:lib-a:1.0.0")
}
EOF
