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
