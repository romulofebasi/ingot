// ingot-build: the standalone build engine (ING-16, ADR-0009, ADR-0013). It compiles the root
// package and workspace members with javax.tools in process, runs tests with the JUnit Platform
// console launcher in a forked JVM, and packages jars. Git packages come from the core's output
// cache (ING-32) and Maven artifacts from ingot-maven-resolver (ING-34); the core never depends
// on this module.
plugins {
    id("ingot.java")
}

description = "Standalone build: compile, test, run and package without Gradle or Maven."

dependencies {
    api(project(":ingot-core"))
    implementation(project(":ingot-maven-resolver"))
    testImplementation(testFixtures(project(":ingot-core")))
    testImplementation(testFixtures(project(":ingot-maven-resolver")))
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.17")
}

// Real JUnit jars that the tests publish to the in-process Maven repository, so a sample project
// resolves its test engine and the console launcher like any other Maven artifact: Ingot bundles
// none of them.
val junitForSamples: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    junitForSamples(platform("org.junit:junit-bom:6.0.1"))
    junitForSamples("org.junit.jupiter:junit-jupiter")
    junitForSamples("org.junit.platform:junit-platform-console")
}

tasks.test {
    val junit = objects.fileCollection().from(junitForSamples)
    inputs.files(junit).withPropertyName("junitForSamples")
    jvmArgumentProviders.add(CommandLineArgumentProvider {
        listOf("-Dingot.test.junit=" + junit.files.joinToString(File.pathSeparator) { it.absolutePath })
    })
}
