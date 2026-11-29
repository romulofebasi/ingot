# IDE integration

A dependency manager is only as good as the editor experience around it. Ingot's rule:
**never ask an IDE to learn Ingot when it already understands something Ingot can
produce.** Integration comes in four tiers, cheapest first. Each tier works on its own.

```mermaid
flowchart TB
    subgraph t0 [Tier 0: bridges, no IDE work]
        g[Gradle plugin] --> any0[IntelliJ, Eclipse Buildship,<br/>VS Code Gradle, NetBeans]
        m[Maven extension] --> any0
    end
    subgraph t1 [Tier 1: manifest editing, no plugin]
        sch[JSON Schema] --> any1[VS Code Even Better TOML,<br/>IntelliJ TOML, Zed, Helix]
    end
    subgraph t2 [Tier 2: standalone projects]
        sync[ingot ide sync] --> jdt[jdt.ls: VS Code Java, Eclipse,<br/>Neovim, Zed, Helix]
        sync --> ij[IntelliJ .iml modules]
    end
    subgraph t3 [Tier 3: rich editing]
        lsp[ingot lsp] --> any3[Any LSP client,<br/>IntelliJ LSP API]
        plug[IntelliJ plugin] --> ijp[Graph tool window,<br/>notifications]
    end
```

| Tier | Delivered in | What the user gets | Work per new editor |
| :-- | :-- | :-- | :-- |
| 0. Bridges | v0.3.0 Gradle, v0.5.0 Maven | Dependencies as modules with sources, debugging, navigation | None |
| 1. Schema | v0.4.0 | Completion, hover docs and validation in `ingot.toml` | None (SchemaStore) |
| 2. `ide sync` | v0.4.0 | Standalone Ingot projects open in any jdt.ls editor and IntelliJ | None |
| 3. `ingot lsp` | v0.4.0 | Version completion from real git tags, lock drift, quick fixes | A few lines of client config |
| 3. IntelliJ plugin | v1.0.0 | Dependency graph, "add from git" action, notifications | Not applicable |

## Tier 0: through Gradle and Maven

Most Java developers already open projects through Gradle or Maven import. The bridges
make git dependencies look like **local modules**, not like opaque jars:

- The Gradle settings plugin ([gradle-plugin.md](gradle-plugin.md)) includes each package
  as a `java-library` project whose project directory is the cached source tree. IntelliJ shows it under the project with
  a distinct group (`ingot`), so it is obvious which modules come from git.
- Source navigation lands in the exact commit recorded in `ingot.lock`.
- Breakpoints in a dependency work without attaching sources.
- Gradle's incremental compilation and build cache apply to dependencies too.
- The Maven extension serves the same packages through a workspace reader, which
  IntelliJ and Eclipse m2e treat like modules of a reactor build.

The cached sources are read-only, so an accidental edit in the IDE fails loudly instead
of silently diverging from the lock. To work on a dependency, use a local override
(planned): `ingot override github.com/acme/money-java ../money-java` points the build
at a working copy, and `ingot.lock` records that an override is active so CI refuses it.

## Tier 1: editing `ingot.toml`

[`schemas/ingot.toml.schema.json`](../schemas/ingot.toml.schema.json) (JSON Schema draft
2020-12) describes every key `ManifestParser` accepts, with a description, examples,
allowed values and patterns: package names, JPMS module names, the Java release,
package paths, Maven coordinates, semantic versions, version tags and full commit ids.
Unknown keys are reported, as the parser reports them. The test suite checks that the
schema and the parser agree: the examples in [manifest.md](manifest.md), the parser's
own sample manifests and the output of `ingot init` validate, and manifests the parser
rejects fail validation at the offending key or value.

`ingot init` writes the directive that schema-aware TOML extensions read on the first
line:

```toml
#:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json
```

While the repository is private that URL needs GitHub credentials, so editors cannot
download it yet. Until then, point the directive or the editor mapping at a local copy
of the schema, for example `#:schema ./schemas/ingot.toml.schema.json` relative to the
manifest, or an absolute `file://` URL.

### VS Code

Install Even Better TOML (`tamasfe.even-better-toml`), which runs Taplo. It honors the
`#:schema` directive with no further setup. Without the directive, map the file in
`settings.json`:

```json
{
  "evenBetterToml.schema.associations": {
    "^(.*(/|\\\\)ingot\\.toml|ingot\\.toml)$": "https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json"
  }
}
```

Once the SchemaStore entry exists, Even Better TOML picks it up from the catalog and
neither the directive nor the mapping is needed.

### IntelliJ IDEA

The bundled TOML plugin validates against JSON Schemas and reads SchemaStore mappings.
Before registration, add a manual mapping: Settings, Languages and Frameworks, Schemas
and DTDs, JSON Schema Mappings, then add an entry with the schema URL (or the local
file), schema version "JSON Schema version 2020-12" if offered, and a file path pattern
`ingot.toml`.

### Zed, Helix and Neovim

These editors use Taplo as the TOML language server, which honors the `#:schema`
directive. To map the file without the directive, add a `.taplo.toml` at the
repository root:

```toml
[[rule]]
include = ["**/ingot.toml"]

[rule.schema]
path = "https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json"
```

- **Zed**: the TOML extension starts Taplo; no editor setting is needed.
- **Helix**: Taplo is the default TOML language server once `taplo` is on the `PATH`
  (`hx --health toml` shows it).
- **Neovim**: enable `taplo` in nvim-lspconfig (`vim.lsp.enable("taplo")` or
  `require("lspconfig").taplo.setup({})`).

The schema carries Taplo hints (`x-taplo`): documentation links on keys and the keys
inserted when a table is created.

### SchemaStore registration

Registration in the [SchemaStore catalog](https://www.schemastore.org) waits until the
repository is public (ING-18), because the catalog must be able to fetch the schema.
The entry to add to `src/api/json/catalog.json` in SchemaStore is:

```json
{
  "name": "Ingot manifest",
  "description": "Ingot git-native JVM dependency manifest (ingot.toml)",
  "fileMatch": ["ingot.toml"],
  "url": "https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json"
}
```

The pull request description can read: "Add the schema for `ingot.toml`, the manifest of
Ingot, a git-native dependency layer for the JVM. The schema is maintained in the Ingot
repository and tested against the manifest parser."

## Tier 2: projects without Gradle or Maven

From v0.7.0 a project can be built by Ingot alone. Editors still need a project model,
so `ingot ide sync` writes the files they read from `ingot.model/1`:

| File | Read by |
| :-- | :-- |
| `.project`, `.classpath`, `.settings/org.eclipse.jdt.core.prefs` | Eclipse JDT and jdt.ls, which powers VS Code Java, Neovim (nvim-jdtls), Zed and Helix |
| `.idea/modules.xml`, `*.iml`, `.idea/libraries/` | IntelliJ IDEA |

Generated files carry a header comment, are idempotent, and are listed in
`.gitignore` by `ingot init`. A Build Server Protocol server is a later option if file
generation proves too static; it is deliberately not the first step because BSP
support differs between editors.

## Tier 3: `ingot lsp` and the IntelliJ plugin

Some help needs live data: which tags exist, what the lock says, whether a newer
version is out. `ingot lsp` is a language server for `ingot.toml` that uses the core
directly:

| Capability | Example |
| :-- | :-- |
| Completion | Typing a version lists the semver tags of that repository |
| Hover | `money-java 1.4.0` shows the resolved version, commit, and who requires it |
| Diagnostics | Unknown repository, tag not found, lock out of date, two majors in the graph |
| Code actions | Update to the latest compatible tag, add the missing lock entry |

One server serves every editor: VS Code through a thin extension, IntelliJ through its
LSP API, Neovim, Zed and Helix through their standard LSP configuration. The IntelliJ
plugin (v1.0.0) adds what LSP cannot express: a dependency graph tool window, actions
such as "Add dependency from git URL", and notifications when the lock drifts after a
`git pull`.

## Design rules for every integration

1. **Read the model, never re-resolve.** Integrations consume `ingot.model/1` or call
   the core in process. Two resolvers would eventually disagree.
2. **Cheap first.** Generated files and schemas before plugins.
3. **Same answer everywhere.** The CLI, the bridge and the LSP show the same versions
   and commits because they read the same lock.
4. **No hidden network.** Ingot's own editor tooling (`ide sync`, `ingot lsp`) never
   fetches on open; it shows what is locked and offers to resolve. The Gradle bridge is
   the exception by nature: an IDE import is a Gradle build, and the plugin resolves and
   fetches when Gradle configures, as Gradle does for any dependency.
