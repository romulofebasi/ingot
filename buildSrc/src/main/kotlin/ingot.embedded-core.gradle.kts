// Copies ingot-core into the module's jar and sources jar (ING-46, RELEASING.md). A published
// bridge is then one artifact without dependencies: Maven loads the extension named in
// .mvn/extensions.xml into its own class realm, and Gradle loads the settings plugin from the
// Plugin Portal or Maven Central, with nothing else to resolve. The module compiles against
// ingot-core and its tests run with it, but neither its POM nor its Gradle module metadata
// names ingot-core, which is not published on its own.
plugins {
    `java-library`
}

val embedded = configurations.create("embedded") {
    isCanBeConsumed = false
    isCanBeResolved = false
}

// The classes of ingot-core: its runtime jar, without its dependencies (it has none, ADR-0005).
val embeddedClasses = configurations.create("embeddedClasses") {
    isCanBeConsumed = false
    isTransitive = false
    extendsFrom(embedded)
}

// The sources of ingot-core: the variant its `withSourcesJar()` publishes.
val embeddedSources = configurations.create("embeddedSources") {
    isCanBeConsumed = false
    isTransitive = false
    extendsFrom(embedded)
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.DOCUMENTATION))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(DocsType.DOCS_TYPE_ATTRIBUTE, objects.named(DocsType.SOURCES))
    }
}

dependencies {
    embedded(project(":ingot-core"))
    compileOnly(project(":ingot-core"))
    testImplementation(project(":ingot-core"))
}

interface EmbeddedCoreServices {
    @get:Inject
    val archives: ArchiveOperations
}

tasks.named<Jar>("jar") {
    // Local values, so the configuration cache never captures this script object.
    val archives = objects.newInstance<EmbeddedCoreServices>().archives
    val classes = embeddedClasses.elements
    from(classes.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

tasks.named<Jar>("sourcesJar") {
    // Local values, so the configuration cache never captures this script object.
    val archives = objects.newInstance<EmbeddedCoreServices>().archives
    val sources = embeddedSources.elements
    from(sources.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}
