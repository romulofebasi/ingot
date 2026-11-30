# shellcheck shell=sh
# step: Use the package in build.gradle.kts
# kind: edit
cat > build.gradle.kts <<EOF
plugins {
    java
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
}

dependencies {
    implementation(ingot("$GIT_HOST/acme/lib-a"))
}
EOF
