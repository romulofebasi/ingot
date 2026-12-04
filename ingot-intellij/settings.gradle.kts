// ingot-intellij is a build of its own, not a project of the root build: it downloads full
// IntelliJ IDEA distributions to compile, test and verify against, so `./gradlew check` at the
// root never pays for it. Run it with the root wrapper: `./gradlew -p ingot-intellij check`
// (docs/intellij-plugin.md).
plugins {
    // Provisions the JDK 21 toolchain when it is not installed, as the root build does for 25.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "ingot-intellij"
