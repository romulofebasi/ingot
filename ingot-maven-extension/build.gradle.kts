// ingot-maven-extension: the Maven core extension (ING-13). Git packages become reactor modules.
plugins {
    id("ingot.java")
    // ingot-core is copied into the extension jar, so the extension is one artifact without
    // dependencies: .mvn/extensions.xml names it and Maven loads it into its own class realm.
    id("ingot.embedded-core")
    // Published to Maven Central (ING-46, RELEASING.md).
    id("ingot.publish")
}

description = "Maven core extension that adds Ingot git packages to the reactor as synthesized modules."

// The Maven version the extension compiles against: the oldest supported line (3.9), so no
// API from a newer Maven slips in. The functional tests run on every version of `testedMaven`:
// the `test` task on the first, one extra task per other version.
val mavenVersion = "3.9.16"
val testedMaven = listOf(mavenVersion, "3.10.2", "4.0.0-rc-5")

dependencies {
    // Maven provides its API at run time: the equivalent of the provided scope.
    compileOnly("org.apache.maven:maven-core:$mavenVersion")
    testImplementation(testFixtures(project(":ingot-core")))
    testImplementation(testFixtures(project(":ingot-maven-resolver")))
}

interface Injected {
    @get:Inject
    val archives: ArchiveOperations
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

testedMaven.forEachIndexed { index, version ->
    // Maven's local repository of the functional tests on this version. The extension named in
    // .mvn/extensions.xml is published there, so it is found without a remote repository. Each
    // version has its own (ING-58): the test tasks run in parallel, the first build of each
    // downloads its plugins into it, and Maven 3.9, 3.10 and 4.0 lock and track a local
    // repository in ways that do not exclude one another, so a shared one is written by two
    // Maven processes at once. Within a task the tests, and so the Maven builds, run one at a time.
    val repository = layout.buildDirectory.dir("maven-test/repository-$version")
    val publishRepository = "TestLocal" + version.replace(Regex("[^A-Za-z0-9]"), "_")
    publishing.repositories.maven {
        name = publishRepository
        url = uri(repository)
    }
    val distribution = configurations.create("maven-$version") {
        isCanBeConsumed = false
        isTransitive = false
    }
    dependencies.add(distribution.name, "org.apache.maven:apache-maven:$version:bin@zip")
    val unpack = tasks.register<Sync>("unpackMaven-$version") {
        val archives = objects.newInstance<Injected>().archives
        from(distribution.elements.map { files -> files.map { archives.zipTree(it.asFile) } })
        into(layout.buildDirectory.dir("maven-test/distribution-$version"))
    }
    val configure: Test.() -> Unit = {
        dependsOn("publishMavenPublicationTo${publishRepository}Repository", unpack)
        val home = layout.buildDirectory.dir("maven-test/distribution-$version/apache-maven-$version").get().asFile.absolutePath
        systemProperty("ingot.mavenHome", home)
        systemProperty("ingot.mavenRepository", repository.get().asFile.absolutePath)
        systemProperty("ingot.extensionVersion", project.version.toString())
    }
    if (index == 0) {
        tasks.test(configure)
    } else {
        val extra = tasks.register<Test>("testMaven-$version") {
            description = "Runs the functional tests on Maven $version."
            group = "verification"
            testClassesDirs = sourceSets.test.get().output.classesDirs
            classpath = sourceSets.test.get().runtimeClasspath
            configure()
        }
        tasks.check { dependsOn(extra) }
    }
}
