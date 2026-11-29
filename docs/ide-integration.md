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

`schemas/ingot.toml.schema.json` describes every key with a description, examples and
allowed values. `ingot init` writes the directive that schema-aware TOML extensions
read:

```toml
#:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json
```

- **VS Code**: Even Better TOML (Taplo) honors the directive and, once registered,
  the SchemaStore catalog entry for `ingot.toml`.
- **IntelliJ IDEA**: the bundled TOML plugin uses SchemaStore mappings; a manual mapping
  works before registration (Settings, Languages and Frameworks, Schemas and DTDs, JSON
  Schema Mappings).
- **Zed, Helix, Neovim**: through Taplo as the TOML language server.

The SchemaStore registration happens when the repository is public (ING-10).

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
