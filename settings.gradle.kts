plugins {
    // Provisions the Java toolchain declared by ingot.javaRelease when it is not installed.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "ingot"

include("ingot-core", "ingot-cli")
include("ingot-gradle-plugin")
include("ingot-lsp")
include("ingot-maven-extension")
include("ingot-maven-resolver")
include("ingot-build")
include("ingot-bench")
