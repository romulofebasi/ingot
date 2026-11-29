// ingot-gradle-plugin: the Gradle settings plugin (ING-8). Git packages become source projects.
plugins {
    id("ingot.java")
    `java-gradle-plugin`
}

description = "Gradle settings plugin that includes Ingot git packages as java-library projects."

dependencies {
    implementation(project(":ingot-core"))
    testImplementation(testFixtures(project(":ingot-core")))
}

gradlePlugin {
    plugins {
        create("ingot") {
            id = "br.com.febasi.ingot"
            implementationClass = "br.com.febasi.ingot.gradle.IngotSettingsPlugin"
            displayName = "Ingot"
            description = "Git-native dependencies: each package in ingot.toml becomes a java-library project."
        }
    }
}

tasks.test {
    // TestKit builds share one Gradle user home so their daemons and caches are reused.
    systemProperty("ingot.testKitDir", layout.buildDirectory.dir("test-kit").get().asFile.absolutePath)
}
