// ingot-lsp: the language server for ingot.toml (ING-12). JSON-RPC is implemented here on
// the JDK, so the module adds no third-party runtime dependency to the CLI distribution.
plugins {
    id("ingot.java")
}

description = "Language server for ingot.toml: tag completion, lock hover, diagnostics and quick fixes."

dependencies {
    api(project(":ingot-core"))
    testImplementation(testFixtures(project(":ingot-core")))
}
