plugins {
    id("ingot.java")
    application
}

description = "The ingot command-line interface."

dependencies {
    implementation(project(":ingot-core"))
    implementation(project(":ingot-lsp"))
    testImplementation(testFixtures(project(":ingot-core")))
    // Test only: validates `ingot outdated --format json` against schemas/ingot.outdated-1.schema.json.
    testImplementation("com.networknt:json-schema-validator:1.5.6")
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
