// ingot-maven-extension: the Maven core extension (ING-13). Git packages become reactor modules.
plugins {
    id("ingot.java")
    `maven-publish`
}

description = "Maven core extension that adds Ingot git packages to the reactor as synthesized modules."

// The Maven version the extension compiles against: the oldest supported line (3.9), so no
// API from a newer Maven slips in. The functional tests run on every version of `testedMaven`:
// the `test` task on the first, one extra task per other version.
val mavenVersion = "3.9.16"
val testedMaven = listOf(mavenVersion, "3.10.2", "4.0.0-rc-5")

// ingot-core is copied into the extension jar, so the extension is one artifact without
// dependencies: .mvn/extensions.xml names it and Maven loads it into its own class realm.
val bundled = configurations.create("bundled") {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    bundled(project(":ingot-core"))
    compileOnly(project(":ingot-core"))
    // Maven provides its API at run time: the equivalent of the provided scope.
    compileOnly("org.apache.maven:maven-core:$mavenVersion")
    testImplementation(project(":ingot-core"))
    testImplementation(testFixtures(project(":ingot-core")))
}

interface Injected {
    @get:Inject
    val archives: ArchiveOperations
}

tasks.jar {
    val archives = objects.newInstance<Injected>().archives
    from(bundled.elements.map { files -> files.map { archives.zipTree(it.asFile) } }) {
        exclude("META-INF/MANIFEST.MF")
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
    repositories {
        // The functional tests use this directory as Maven's local repository, so the
        // extension named in .mvn/extensions.xml is found there without a remote repository.
        maven {
            name = "testLocal"
            url = uri(layout.buildDirectory.dir("maven-test/repository"))
        }
    }
}

val repository = layout.buildDirectory.dir("maven-test/repository").get().asFile.absolutePath

testedMaven.forEachIndexed { index, version ->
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
        dependsOn("publishMavenPublicationToTestLocalRepository", unpack)
        val home = layout.buildDirectory.dir("maven-test/distribution-$version/apache-maven-$version").get().asFile.absolutePath
        systemProperty("ingot.mavenHome", home)
        systemProperty("ingot.mavenRepository", repository)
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
            // Both tasks share Maven's local repository; one Maven build at a time writes it.
            mustRunAfter(tasks.test)
            configure()
        }
        tasks.check { dependsOn(extra) }
    }
}
