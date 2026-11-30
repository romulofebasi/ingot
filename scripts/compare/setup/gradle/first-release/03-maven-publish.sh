# shellcheck shell=sh
# step: Apply maven-publish and declare the publication and the repository in build.gradle.kts
# kind: edit
cat > build.gradle.kts <<EOF
plugins {
    \`java-library\`
    \`maven-publish\`
}

group = "com.example.bench"
version = "1.0.0"

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
    repositories {
        maven {
            name = "github"
            url = uri("$MAVEN_URL")
            credentials(PasswordCredentials::class)
        }
    }
}
EOF
