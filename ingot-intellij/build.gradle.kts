// ingot-intellij: the IntelliJ plugin (ING-20, docs/intellij-plugin.md). It talks to the `ingot`
// CLI as a process and reads its JSON (ADR-0006), so it depends on no Ingot module and embeds
// no resolver.
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "br.com.febasi.ingot"
// The version of Ingot itself, which scripts/release.sh writes to the root gradle.properties.
version = providers.fileContents(layout.projectDirectory.file("../gradle.properties")).asText.map { text ->
    Regex("(?m)^version=(.+)$").find(text)?.groupValues?.get(1)?.trim() ?: error("no version= in ../gradle.properties")
}.get()

val javaRelease = providers.gradleProperty("pluginJavaRelease").map(String::toInt).get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaRelease)
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = javaRelease
    // Swing components are Serializable, but nothing here is ever serialized: -serial only.
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial", "-Werror"))
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    pluginConfiguration {
        version = project.version.toString()
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }
    }
    pluginVerification {
        failureLevel = listOf(
            VerifyPluginTask.FailureLevel.COMPATIBILITY_PROBLEMS,
            VerifyPluginTask.FailureLevel.INVALID_PLUGIN,
            VerifyPluginTask.FailureLevel.MISSING_DEPENDENCIES,
            VerifyPluginTask.FailureLevel.INTERNAL_API_USAGES,
            VerifyPluginTask.FailureLevel.NON_EXTENDABLE_API_USAGES,
            VerifyPluginTask.FailureLevel.OVERRIDE_ONLY_API_USAGES,
            VerifyPluginTask.FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
        )
        ides {
            providers.gradleProperty("verifierVersions").get().split(",").map(String::trim).forEach { v ->
                create(IntelliJPlatformType.IntellijIdea, v)
            }
        }
    }
}

tasks.test {
    // Tests start fake `ingot` executables and never the real CLI or the network.
    environment("INGOT_NO_UPDATE_HINTS", "1")
}
