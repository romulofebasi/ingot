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

dependencies {
    implementation("com.example.bench:lib-a:1.0.0")
}
EOF
