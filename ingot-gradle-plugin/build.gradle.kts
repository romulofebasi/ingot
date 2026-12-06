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

// The Gradle floor (ADR-0031): the oldest Gradle the plugin supports, `ingot.gradleFloor` in
// gradle.properties. The plugin reads it from its jar to refuse an older Gradle. The two checks
// below run in CI (the "Gradle floor" job), outside `check`, since each needs that Gradle.
val gradleFloor: String = providers.gradleProperty("ingot.gradleFloor").get()

val generateGradleFloor by tasks.registering {
    val out = layout.buildDirectory.dir("generated/gradle-floor")
    val floor = gradleFloor
    inputs.property("gradleFloor", floor)
    outputs.dir(out)
    doLast {
        val f = out.get().file("br/com/febasi/ingot/gradle/gradle-floor.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("gradleFloor=$floor\n")
    }
}
sourceSets.main { resources.srcDir(generateGradleFloor) }

// The whole TestKit suite on the floor Gradle, with the configuration cache, which every test
// build already uses. Isolated projects are checked by scripts/gradle-floor-e2e.sh on a plain
// consumer build: several suite builds use `allprojects` on purpose, and on 8.8 the task
// dependencies the plugin adds for checked packages (ING-74) are rejected by isolated projects.
val testGradleFloor by tasks.registering(Test::class) {
    description = "Runs the TestKit suite on Gradle $gradleFloor with the configuration cache."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("ingot.testKitDir", layout.buildDirectory.dir("test-kit-floor").get().asFile.absolutePath)
    systemProperty("ingot.gradleVersion", gradleFloor)
}

// The plugin's sources compiled against the jars of the floor Gradle's distribution instead of
// the Gradle running this build, so the plugin uses no API newer than the floor.
repositories {
    exclusiveContent {
        forRepository {
            ivy {
                name = "Gradle distributions"
                url = uri("https://services.gradle.org/distributions")
                patternLayout { artifact("[module]-[revision]-[classifier].[ext]") }
                metadataSources { artifact() }
            }
        }
        filter { includeModule("gradle", "gradle") }
    }
}
val gradleFloorDistribution: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    gradleFloorDistribution("gradle:gradle:$gradleFloor:bin@zip")
}
interface Injected {
    @get:Inject
    val archives: ArchiveOperations
}
val unpackGradleFloor by tasks.registering(Sync::class) {
    val archives = objects.newInstance<Injected>().archives
    from(gradleFloorDistribution.elements.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        include("*/lib/*.jar", "*/lib/plugins/*.jar")
        eachFile { path = name }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("gradle-floor/lib"))
}
val compileAgainstGradleFloor by tasks.registering(JavaCompile::class) {
    description = "Compiles the plugin against the Gradle $gradleFloor API, so it uses nothing newer."
    group = "verification"
    source = sourceSets.main.get().java
    classpath = files(unpackGradleFloor).asFileTree.matching { include("*.jar") } + configurations["embeddedClasses"]
    destinationDirectory = layout.buildDirectory.dir("gradle-floor/classes")
}
