plugins {
    id("ingot.java")
    application
    // Native image of the CLI (ING-17, ADR-0010). Its tasks are never part of `check`.
    id("org.graalvm.buildtools.native") version "1.1.18"
}

description = "The ingot command-line interface."

dependencies {
    implementation(project(":ingot-core"))
    implementation(project(":ingot-lsp"))
    testImplementation(testFixtures(project(":ingot-core")))
    // Test only: validates `ingot outdated --format json` against schemas/ingot.outdated-1.schema.json.
    testImplementation("com.networknt:json-schema-validator:3.0.9")
}

tasks.test {
    // InitSchemaTest validates the manifest `ingot init` writes against the published schema.
    systemProperty("ingot.schemas", rootProject.layout.projectDirectory.dir("schemas").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("schemas"))
}

application {
    applicationName = "ingot"
    mainClass = "br.com.febasi.ingot.cli.Main"
}

// Expose the build version to `ingot --version` without hard-coding it.
val generateVersion by tasks.registering {
    val out = layout.buildDirectory.dir("generated/version")
    val v = project.version.toString()
    inputs.property("version", v)
    outputs.dir(out)
    doLast {
        val f = out.get().file("br/com/febasi/ingot/cli/version.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("version=$v\n")
    }
}
sourceSets.main { resources.srcDir(generateVersion) }

// Native image (docs/native-image.md). `nativeCompile` and `nativeSmokeTest` are separate
// tasks, so `check` never needs GraalVM. The GraalVM JDK comes from GRAALVM_HOME when it is
// set, and otherwise from a native-image capable GraalVM toolchain for ingot.javaRelease,
// which the foojay resolver in settings.gradle.kts downloads on first use.
val javaRelease = providers.gradleProperty("ingot.javaRelease").map(String::toInt).get()
val graalvmHome = providers.environmentVariable("GRAALVM_HOME")

graalvmNative {
    // Reachability metadata lives in src/main/resources/META-INF/native-image; Ingot has no
    // third-party runtime library that the shared metadata repository would describe.
    metadataRepository { enabled = false }
    toolchainDetection = false
    binaries.named("main") {
        imageName = "ingot"
        mainClass = application.mainClass
        // An executable, never a shared library, whatever the plugin infers.
        sharedLibrary = false
        if (!graalvmHome.isPresent) {
            javaLauncher = javaToolchains.launcherFor {
                languageVersion = JavaLanguageVersion.of(javaRelease)
                vendor = JvmVendorSpec.GRAAL_VM
                nativeImageCapable = true
            }
        }
        // Extra native-image flags, for example -PingotNativeArgs=-march=compatibility in CI.
        buildArgs.addAll(
            providers.gradleProperty("ingotNativeArgs")
                .map { it.split(" ").filter(String::isNotBlank) }
                .orElse(listOf()),
        )
    }
}

// Runs the native binary through real commands, so missing reachability metadata fails here
// and not on a user's machine. Fixture repositories are built with the system git.
tasks.register<Exec>("nativeSmokeTest") {
    group = "verification"
    description = "Runs the native ingot binary through every CLI command (scripts/native-smoke.sh)."
    val image = tasks.named("nativeCompile")
    val binary = layout.buildDirectory.file("native/nativeCompile/ingot")
    val script = rootProject.layout.projectDirectory.file("scripts/native-smoke.sh")
    val v = project.version.toString()
    dependsOn(image)
    inputs.file(script)
    executable = "sh"
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(script.asFile.absolutePath, binary.get().asFile.absolutePath, v)
    })
}
