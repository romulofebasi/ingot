// ingot-bench: JMH microbenchmarks and git graph scenarios (ADR-0011, docs/benchmarks.md).
// Nothing here runs in `check` except quick smoke tests; scripts/bench.sh runs the benchmarks.
plugins {
    id("ingot.java")
    application
}

description = "Ingot benchmarks: JMH microbenchmarks and scenarios over generated git graphs."

val jmhVersion = "1.37"

dependencies {
    implementation(project(":ingot-core"))
    implementation("org.openjdk.jmh:jmh-core:$jmhVersion")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:$jmhVersion")
    testImplementation(testFixtures(project(":ingot-core")))
}

application {
    applicationName = "ingot-bench"
    mainClass = "br.com.febasi.ingot.bench.scenario.ScenarioRunner"
}

// scripts/bench.sh runs the benchmarks outside Gradle, with the toolchain JDK the build uses.
val benchJavaHome = javaToolchains.launcherFor(java.toolchain).map { it.metadata.installationPath.asFile.absolutePath }
tasks.register("printJavaHome") {
    description = "Prints the toolchain JDK that scripts/bench.sh runs the benchmarks with."
    val home = benchJavaHome
    doLast { println(home.get()) }
}

// scripts/compare.sh measures Gradle with the distribution of this build's wrapper.
tasks.register("printGradleHome") {
    description = "Prints the Gradle distribution that scripts/compare.sh measures."
    val home = gradle.gradleHomeDir?.absolutePath ?: ""
    doLast { println(home) }
}
