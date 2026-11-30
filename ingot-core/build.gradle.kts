// ingot-core: resolution engine. Runtime dependencies: the JDK only (ADR-0005).
plugins {
    id("ingot.java")
    `java-test-fixtures`
}

description = "Ingot resolution engine: manifest, versions, MVS, git source, lockfile and model."

dependencies {
    // Test only: validates emitted ingot.model/1 documents against the published schema.
    testImplementation("com.networknt:json-schema-validator:3.0.9")
    // Test only: ManifestSchema validates ingot.toml text against schemas/ingot.toml.schema.json.
    testFixturesImplementation("com.networknt:json-schema-validator:3.0.9")
}

tasks.test {
    systemProperty("ingot.schemas", rootProject.layout.projectDirectory.dir("schemas").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("schemas"))
    // The manifest examples in docs/manifest.md are validated against the schema.
    systemProperty("ingot.docs", rootProject.layout.projectDirectory.dir("docs").asFile.absolutePath)
    inputs.dir(rootProject.layout.projectDirectory.dir("docs"))
}
