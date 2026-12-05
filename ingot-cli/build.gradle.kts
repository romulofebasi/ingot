plugins {
    id("ingot.java")
    application
    // Native image of the CLI (ING-17, ADR-0010). Its tasks are never part of `check`.
    id("org.graalvm.buildtools.native") version "1.1.20"
}

description = "The ingot command-line interface."

// The standalone build (ING-16) compiles with javac, which a native image cannot run, and
// brings Maven Resolver. It is on the JVM distribution's class path only: the native image is
// built from runtimeClasspath, which does not hold it, and hands `ingot build`, `test`, `run`
// and `package` to a JVM (docs/native-image.md). Main loads it by name.
val standalone: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    implementation(project(":ingot-core"))
    implementation(project(":ingot-lsp"))
    standalone(project(":ingot-build"))
    // Maven Resolver logs through SLF4J; without a provider SLF4J prints a warning on every run.
    standalone("org.slf4j:slf4j-nop:2.0.20")
    testImplementation(project(":ingot-build"))
    testImplementation(testFixtures(project(":ingot-core")))
    // Test only: validates `ingot outdated --format json` against schemas/ingot.outdated-1.schema.json.
    testImplementation("com.networknt:json-schema-validator:3.0.9")
    // Test only: SbomCommandTest pins Maven artifacts and processors from the in-process repository (ING-49).
    testImplementation(project(":ingot-maven-resolver"))
    testImplementation(testFixtures(project(":ingot-maven-resolver")))
    testRuntimeOnly("org.slf4j:slf4j-nop:2.0.20")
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

val standaloneOnly = objects.fileCollection().from(standalone).minus(objects.fileCollection().from(configurations.runtimeClasspath))
tasks.startScripts { classpath = classpath!! + standaloneOnly }
tasks.named<JavaExec>("run") { classpath(standaloneOnly) }
distributions.main {
    contents {
        into("lib") { from(standaloneOnly) }
    }
}

// Expose the build version to `ingot --version` without hard-coding it.
val generateVersion by tasks.registering {
    val out = layout.buildDirectory.dir("generated/version")
    val v = project.version.toString()
    // ING-76 spike: the JDK and build tool floors doctor checks, from gradle.properties.
    val floors = listOf("ingot.bridgeRelease", "ingot.javaRelease", "ingot.gradleFloor", "ingot.mavenFloor")
        .associateWith { providers.gradleProperty(it).get() }
    inputs.property("version", v)
    inputs.property("floors", floors)
    outputs.dir(out)
    doLast {
        val f = out.get().file("br/com/febasi/ingot/cli/version.properties").asFile
        f.parentFile.mkdirs()
        f.writeText("version=$v\n" + floors.entries.joinToString("") { "${it.key}=${it.value}\n" })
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
        // SIGTERM and SIGINT run the shutdown hooks, as on a JVM: the JVM hand-off stops the
        // delegated JVM and what it started from one (ING-66). Without it a signal ends the image
        // without running them.
        buildArgs.add("--install-exit-handlers")
        // Extra native-image flags, for example -PingotNativeArgs=-march=compatibility in CI.
        buildArgs.addAll(
            providers.gradleProperty("ingotNativeArgs")
                .map { it.split(" ").filter(String::isNotBlank) }
                .orElse(listOf()),
        )
    }
}

// The JVM jars next to the native binary, as the release archive ships them.
val copyNativeLib by tasks.registering(Sync::class) {
    from(tasks.named("installDist").map { (it as Sync).destinationDir.resolve("lib") })
    dependsOn("installDist")
    into(layout.buildDirectory.dir("native/nativeCompile/lib"))
}

// Runs the native binary through real commands, so missing reachability metadata fails here
// and not on a user's machine. Fixture repositories are built with the system git. Windows
// runs the PowerShell twin of the script against ingot.exe (ING-66).
val windowsHost = System.getProperty("os.name").lowercase().startsWith("windows")
tasks.register<Exec>("nativeSmokeTest") {
    group = "verification"
    description = "Runs the native ingot binary through every CLI command (scripts/native-smoke.sh, .ps1 on Windows)."
    val image = tasks.named("nativeCompile")
    val binary = layout.buildDirectory.file(if (windowsHost) "native/nativeCompile/ingot.exe" else "native/nativeCompile/ingot")
    val script = rootProject.layout.projectDirectory.file(if (windowsHost) "scripts/native-smoke.ps1" else "scripts/native-smoke.sh")
    val v = project.version.toString()
    dependsOn(image)
    // The native binary hands standalone build commands to a JVM with the jars in lib/ next to
    // it, as the release archive lays them out (the smoke script runs `ingot build`).
    dependsOn(copyNativeLib)
    inputs.file(script)
    if (windowsHost) {
        executable = "pwsh"
        argumentProviders.add(CommandLineArgumentProvider {
            listOf("-NoLogo", "-NoProfile", "-NonInteractive", "-File", script.asFile.absolutePath, binary.get().asFile.absolutePath, v)
        })
    } else {
        executable = "sh"
        argumentProviders.add(CommandLineArgumentProvider {
            listOf(script.asFile.absolutePath, binary.get().asFile.absolutePath, v)
        })
    }
}
