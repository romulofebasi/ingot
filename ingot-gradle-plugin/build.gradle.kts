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

// Publishes the plugin to the Plugin Portal from the staged Maven repository as it is (ING-84):
// the jars, POM and signatures that scripts/publish-stage.sh signed, checked and compared with a
// rebuild, never a fresh build. The release workflow's publish job runs it; publishPlugins
// stays for `--validate-only` in its stage job.
tasks.register<com.gradle.publish.PublishExistingTask>("publishStagedPlugin") {
    group = "Plugin Portal"
    description = "Publishes the staged plugin artifacts in build/staging/repository to the Gradle Plugin Portal."
    val plugin = gradlePlugin.plugins.getByName("ingot")
    pluginId = plugin.id
    displayName = plugin.displayName
    pluginDescription = plugin.description
    tags = plugin.tags
    website = gradlePlugin.website
    vcsUrl = gradlePlugin.vcsUrl
    pluginVersion = project.version.toString()
    pluginCoordinates = "${project.group}:${project.name}:${project.version}"
    fileRepositoryRoot = rootProject.layout.buildDirectory.dir("staging/repository")
}

tasks.pluginUnderTestMetadata {
    // TestKit builds load the plugin as users do: with ingot-core, which the jar embeds.
    pluginClasspath.from(configurations.named("embeddedClasses"))
}

tasks.test {
    // TestKit builds share one Gradle user home so their daemons and caches are reused.
    systemProperty("ingot.testKitDir", layout.buildDirectory.dir("test-kit").get().asFile.absolutePath)
}
