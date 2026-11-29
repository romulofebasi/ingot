plugins {
    id("ingot.java")
    application
}

description = "The ingot command-line interface."

dependencies {
    implementation(project(":ingot-core"))
    testImplementation(testFixtures(project(":ingot-core")))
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
