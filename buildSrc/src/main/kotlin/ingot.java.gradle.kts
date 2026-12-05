// Shared Java conventions for every Ingot module (ADR-0007).
plugins {
    `java-library`
}

// The toolchain is provisioned by Gradle (foojay resolver in settings.gradle.kts), so the
// build does not depend on which JDK happens to run the Gradle daemon.
val javaRelease = providers.gradleProperty("ingot.javaRelease").map(String::toInt).get()

repositories {
    mavenCentral()
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaRelease)
    }
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

// ING-76 spike (not for main): the code the bridges load, and the modules their tests load,
// compile with the JDK 25 toolchain for --release 21. -Pingot.bridgeTestJava=21 runs their
// tests on a JDK 21 launcher, so the Maven and Gradle builds those tests start run on 21 too.
val bridgeModules = setOf("ingot-core", "ingot-gradle-plugin", "ingot-maven-extension", "ingot-maven-resolver")
if (project.name in bridgeModules) {
    val bridgeRelease = providers.gradleProperty("ingot.bridgeRelease").map(String::toInt).get()
    tasks.withType<JavaCompile>().configureEach {
        options.release = bridgeRelease
    }
    // With --release, javac reads the API from ct.sym and warns, without a lint key to silence it,
    // that HomeFilesTest uses com.sun.nio.file.ExtendedOpenOption (jdk.unsupported). Test code only.
    tasks.named<JavaCompile>("compileTestJava") {
        options.compilerArgs.remove("-Werror")
    }
    providers.gradleProperty("ingot.bridgeTestJava").map(String::toInt).orNull?.let { testJava ->
        val launcher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(testJava) }
        tasks.withType<Test>().configureEach { javaLauncher = launcher }
    }
    // -Pingot.testJvmArgs="-Dingot.threads=virtual -Djdk.tracePinnedThreads=full ..." runs the
    // tests under pinning detection (ADR-0031): the core's virtual-thread path on an older JDK.
    providers.gradleProperty("ingot.testJvmArgs").orNull?.let { args ->
        tasks.withType<Test>().configureEach { jvmArgs(args.split(" ").filter(String::isNotBlank)) }
    }
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:all,-missing", true)
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:6.0.1"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Tests create git repositories; keep them away from the developer's global config.
    environment("GIT_CONFIG_NOSYSTEM", "1")
    environment("GIT_CONFIG_GLOBAL", "/dev/null")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
