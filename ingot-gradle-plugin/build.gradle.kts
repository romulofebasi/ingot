// ingot-gradle-plugin: the Gradle settings plugin (ING-8). Git packages become source projects.
plugins {
    id("ingot.java")
    // ingot-core is copied into the plugin jar, so the plugin resolves as one artifact from the
    // Gradle Plugin Portal or Maven Central (ING-46, RELEASING.md).
    id("ingot.embedded-core")
    id("ingot.publish")
    `java-gradle-plugin`
    id("com.gradle.plugin-publish") version "2.2.1"
}

description = "Gradle settings plugin that includes Ingot git packages as java-library projects."

dependencies {
    testImplementation(testFixtures(project(":ingot-core")))
    testImplementation(testFixtures(project(":ingot-maven-resolver")))
}

gradlePlugin {
    website = "https://febasi.com.br/products/ingot"
    // scripts/move-references.sh rewrites the repository slug when the repository moves.
    vcsUrl = "https://github.com/romulofebasi/ingot"
    plugins {
        create("ingot") {
            id = "br.com.febasi.ingot"
            implementationClass = "br.com.febasi.ingot.gradle.IngotSettingsPlugin"
            displayName = "Ingot"
            description = "Git-native dependencies for the JVM. Drop-in for Gradle and Maven."
            tags = listOf("dependencies", "dependency-management", "git", "lockfile", "settings-plugin")
        }
    }
}

tasks.pluginUnderTestMetadata {
    // TestKit builds load the plugin as users do: with ingot-core, which the jar embeds.
    pluginClasspath.from(configurations.named("embeddedClasses"))
}

tasks.test {
    // TestKit builds share one Gradle user home so their daemons and caches are reused.
    systemProperty("ingot.testKitDir", layout.buildDirectory.dir("test-kit").get().asFile.absolutePath)
    // ING-76 spike: -Pingot.gradleVersion=8.14.3 runs the TestKit builds on that Gradle.
    systemProperty("ingot.gradleVersion", providers.gradleProperty("ingot.gradleVersion").getOrElse(""))
}
