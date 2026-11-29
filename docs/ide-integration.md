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
directly. It speaks LSP over stdin and stdout (`ingot lsp`, or `ingot lsp --stdio` for
clients that pass the flag) and only handles files named `ingot.toml`, so it can be
attached to every TOML file next to Taplo.

| Capability | What it does | Network |
| :-- | :-- | :-- |
| Completion | Inside a version string (`"1.4.0"`, `{ version = "..." }`) lists the semver tags of that repository, newest first; inside `{ tag = "..." }` lists the tag names. Tags that are not versions are left out. | Yes: `git ls-remote`, only when completion is requested, cached for 5 minutes per URL |
| Hover | On a dependency: the locked version and tag, the full commit, the source URL, and who requires it (this manifest and every locked package that depends on it) | No: reads `ingot.lock` |
| Diagnostics | TOML syntax and manifest errors at the position the core parser reports; every invalid package path; no `ingot.lock` yet; lock out of date, on the dependency that changed; two majors of one package in the graph, when the git cache already holds the graph | No: the buffer, `ingot.lock` and the git cache |
| Code action: update | Update to the latest compatible tag: same major, no pre-release, keeping the `version` or `tag` spelling | No: tags from the last completion or from the cache |
| Code action: lock | "Run ingot lock" when the lock is missing or out of date, through the `ingot.lock` command | Yes: it is `ingot lock`, run because the user asked |

How the checks work, so the answers match the CLI:

- **Lock out of date** compares the lock's `inputs` digest with the open buffer
  ([the fast path](lockfile.md#the-fast-path)), with no resolution. When it differs, each
  dependency is checked against its `[[package]]` entry (missing, a requirement above the
  locked version or on another major, another URL, another `rev`).
- **Two majors** runs the core resolver against the cache-only view of the git source,
  so it is the same rule `ingot lock` applies. Anything the cache cannot answer (a tag it
  has not seen, a repository never fetched) is not reported; `ingot lock` reports it.
- **Not reported:** an unknown repository and a tag that does not exist. Both need the
  git host, and the server never contacts it on open or on edit.
- **The lock command** locks the saved `ingot.toml`, as `ingot lock` in a terminal would;
  save the buffer first. A lock written from a terminal is picked up on the next save or
  edit of the manifest.

The server reads `INGOT_HOME` like the CLI, so it shares the git cache with `ingot lock`.
Its protocol is implemented on the JDK (no LSP library), which keeps the CLI a single
dependency-free distribution and native-image friendly.

### VS Code

There is no published extension yet. A thin one is enough; it needs only the
`vscode-languageclient` package:

```json
{
  "name": "ingot-lsp",
  "version": "0.0.1",
  "engines": { "vscode": "^1.82.0" },
  "activationEvents": ["workspaceContains:**/ingot.toml", "onLanguage:toml"],
  "main": "./extension.js",
  "dependencies": { "vscode-languageclient": "^9.0.1" }
}
```

```js
// extension.js
const { LanguageClient } = require("vscode-languageclient/node");
let client;
exports.activate = () => {
  client = new LanguageClient("ingot", "Ingot",
    { command: "ingot", args: ["lsp"] },
    { documentSelector: [{ scheme: "file", pattern: "**/ingot.toml" }] });
  return client.start();
};
exports.deactivate = () => client && client.stop();
```

Any generic LSP client extension works the same way: command `ingot`, arguments
`["lsp"]`, document pattern `**/ingot.toml`.

### IntelliJ IDEA

Without writing a plugin, install LSP4IJ and add a server under Settings, Languages and
Frameworks, Language Servers: command `ingot lsp`, and a file name pattern mapping for
`ingot.toml` (language TOML).

A plugin built on the IntelliJ Platform LSP API registers the same command:

```kotlin
class IngotLspSupport : LspServerSupportProvider {
    override fun fileOpened(project: Project, file: VirtualFile, starter: LspServerSupportProvider.LspServerStarter) {
        if (file.name == "ingot.toml") starter.ensureServerStarted(IngotLspDescriptor(project))
    }
}

private class IngotLspDescriptor(project: Project) : ProjectWideLspServerDescriptor(project, "Ingot") {
    override fun isSupportedFile(file: VirtualFile) = file.name == "ingot.toml"
    override fun createCommandLine() = GeneralCommandLine("ingot", "lsp")
}
```

```xml
<depends>com.intellij.modules.lsp</depends>
<extensions defaultExtensionNs="com.intellij">
  <platform.lsp.serverSupportProvider implementation="IngotLspSupport"/>
</extensions>
```

### Neovim

Start the server for each `ingot.toml`, next to `taplo`:

```lua
vim.api.nvim_create_autocmd({ "BufReadPost", "BufNewFile" }, {
  pattern = "ingot.toml",
  callback = function(args)
    vim.lsp.start({
      name = "ingot",
      cmd = { "ingot", "lsp" },
      root_dir = vim.fs.dirname(vim.api.nvim_buf_get_name(args.buf)),
    })
  end,
})
```

With Neovim 0.11 and nvim-lspconfig style configuration:

```lua
vim.lsp.config("ingot", {
  cmd = { "ingot", "lsp" },
  filetypes = { "toml" },
  root_markers = { "ingot.toml" },
})
vim.lsp.enable("ingot")
```

The server ignores TOML files that are not `ingot.toml`, so the wider `filetypes` is safe.

### Helix

In `languages.toml` (user or `.helix/languages.toml` in the repository):

```toml
[language-server.ingot]
command = "ingot"
args = ["lsp"]

[[language]]
name = "toml"
language-servers = ["taplo", "ingot"]
```

### Zed

Zed registers language servers through extensions. Until an Ingot extension is
published, a development extension (Extensions, Install Dev Extension) needs two files:

```toml
# extension.toml
id = "ingot"
name = "Ingot"
version = "0.0.1"
schema_version = 1

[language_servers.ingot]
name = "Ingot"
languages = ["TOML"]
```

```rust
// src/lib.rs
use zed_extension_api::{self as zed, LanguageServerId, Result};

struct Ingot;

impl zed::Extension for Ingot {
    fn new() -> Self {
        Ingot
    }

    fn language_server_command(&mut self, _id: &LanguageServerId, worktree: &zed::Worktree) -> Result<zed::Command> {
        let ingot = worktree.which("ingot").ok_or("ingot is not on the PATH")?;
        Ok(zed::Command { command: ingot, args: vec!["lsp".into()], env: Default::default() })
    }
}

zed::register_extension!(Ingot);
```

Then keep Taplo next to it in `settings.json`:
`"languages": { "TOML": { "language_servers": ["taplo", "ingot"] } }`.

### The IntelliJ plugin

The IntelliJ plugin (v1.0.0) adds what LSP cannot express: a dependency graph tool
window, actions such as "Add dependency from git URL", and notifications when the lock
drifts after a `git pull`.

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
