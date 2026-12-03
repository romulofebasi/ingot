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
- The Maven core extension ([maven-extension.md](maven-extension.md)) adds each package to
  the reactor as a module whose sources are the cached tree, and serves it through a
  workspace reader. For an IDE that does not run the extension during import, listing the
  generated `.ingot/maven` aggregator as a module makes the packages ordinary modules of the
  POM tree.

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

A project built by Ingot alone (standalone mode, [ADR-0009](adr/0009-usage-modes.md)) has
no Gradle or Maven file for an editor to import. `ingot ide sync` writes the files editors
read, from `ingot.model/1` ([ADR-0006](adr/0006-ingot-model-integration-contract.md)): it
builds the model as `ingot model` does and renders it, so it never resolves on its own.

```console
$ ingot ide sync              # Eclipse and IntelliJ files
$ ingot ide sync --eclipse    # only .project, .classpath and .settings/
$ ingot ide sync --idea       # only .idea/ and the .iml modules
$ ingot ide sync --no-fetch   # download nothing; use the trees already in the cache
```

| File | Read by | Content |
| :-- | :-- | :-- |
| `.project` | Eclipse JDT and jdt.ls, which powers VS Code Java, Neovim (nvim-jdtls), Zed and Helix | A Java project named after the root, with one linked folder per source folder of every git package (`ingot-<name>-java`, `ingot-<name>-resources`) pointing at its read-only tree in the Ingot cache |
| `.classpath` | Same | The root's standard folders (`src/main/java` always, `src/main/resources`, `src/test/java`, `src/test/resources` when present; the test ones with the `test` attribute), the linked package folders, the JRE container `JavaSE-<java>`, and every Maven passthrough artifact found in the local Maven repository, with its `-sources.jar` attached when present |
| `.settings/org.eclipse.jdt.core.prefs` | Same | Compliance, source and target set to the root's `java`, with `--release` enabled |
| `.idea/modules.xml`, `<name>.iml` | IntelliJ IDEA | The root module with the same standard folders |
| `.idea/ingot/ingot.<name>.iml` | IntelliJ IDEA | One module per git package, grouped under `ingot`, whose content root is the cached tree, with `src/main/java` and `src/main/resources` marked |
| `.idea/ingot/members/<name>.iml` | IntelliJ IDEA | One module per [workspace member](manifest.md#workspace), named after its package, whose content root is the member's directory, with its standard folders |
| `<member>/.project`, `<member>/.classpath`, `<member>/.settings/` | Eclipse JDT and jdt.ls | One Java project per workspace member in its own directory, described like the root's |
| `.idea/libraries/ingot_*.xml` | IntelliJ IDEA | One project library per Maven passthrough artifact found locally, with its sources jar |
| `.idea/misc.xml` | IntelliJ IDEA | The project SDK named after the root's `java` (for example `25`) and its language level |

How the model maps to the files:

- **Packages are sources, not jars.** Every git package is presented with its source tree,
  as the Gradle bridge does, so navigation and breakpoints land in the commit recorded in
  `ingot.lock`. The trees are read-only, so an accidental edit fails.
- **Scopes follow the graph.** A package that only `[dev-dependencies]` reach is marked
  for tests (the `test` attribute in Eclipse, scope `TEST` in IntelliJ), and so is a Maven
  artifact that only tests use. IntelliJ module dependencies follow each package's own
  `dependencies`, and those its consumers see are exported, so a dependency's API types reach
  its consumers.
- **Workspace members are projects.** In a [workspace](manifest.md#workspace), every member is
  an IntelliJ module and an Eclipse project of its own. A dependency on a member is a module
  dependency (IntelliJ) or a project dependency (Eclipse, `kind="src" path="/<member>"` and the
  member in `.project`'s `<projects>`), never a git package. Each project links the packages it
  compiles itself; a member's packages reach the projects that require it through that member.
  Root and member names must differ, since both editors name projects after `[package] name`.
- **Kinds map to scopes.** [Dependency kinds](manifest.md#dependency-kinds) (`dependencyKinds`
  and the `kind` of Maven entries in the model) become IDE scopes:

  | Kind | IntelliJ scope | Exported to consumers (IntelliJ) | Eclipse JDT |
  | :-- | :-- | :-- | :-- |
  | `compile` | `COMPILE` | yes | On the class path |
  | `compile-only` | `PROVIDED` | no | On the class path |
  | `runtime-only` | `RUNTIME` | yes | Left out |
  | `optional = true` | `COMPILE` | no | On the class path |
  | dev-dependency | `TEST` | no | On the class path with the `test` attribute |

  The root exports nothing: it has no consumers. JDT has no provided or runtime scope, and a
  project compiles the sources of every package it links, so an Eclipse project links each
  package its own compile needs, the compile-only and optional dependencies of its packages
  included; a runtime-only package or artifact is left out, since nothing compiles against it.
  Limits: in Eclipse a launch configuration misses runtime-only dependencies and includes
  compile-only ones, and the root sees the compile-only dependencies of its packages, so the
  editor can accept a reference that `ingot build`, Gradle or Maven reject. IntelliJ follows the
  kinds as the build does.
- **`provides` is honored.** A Maven entry with `providedBy` set is never listed as a
  library; the providing package is used instead.
- **Maven artifacts are passed through, not resolved.** Ingot does not download Maven
  artifacts (that is Gradle's, Maven's or, later, ING-34's job). `ide sync` looks for
  `group/artifact/version/artifact-version.jar` in `INGOT_MAVEN_REPO`, by default
  `~/.m2/repository`, and prints a warning for each one it cannot find. Transitive Maven
  dependencies are not added. When two packages request different versions of one
  artifact, the root's request wins, otherwise the first package's in path order, with a
  warning.
- **JPMS.** The Eclipse files place every package on the root project's source path, with
  each package's `module-info.java` excluded, so a root `module-info.java` cannot
  `requires` them; `ide sync` warns when the root declares a module. IntelliJ, with a
  module per package, and the Gradle bridge do not have this limit.

Rules:

- **Generated and overwritten.** Every file starts with a comment saying that
  `ingot ide sync` generated it and that the next sync overwrites it. Edits are lost,
  including those an IDE makes to these files; change `ingot.toml` and sync again.
- **Idempotent and deterministic.** The output depends only on the model, the trees it
  names and the local Maven repository. A file whose content did not change is not
  written, so a second run prints `IDE files are up to date` and leaves every byte and
  timestamp as it was. Modules and libraries in `.idea/ingot/` and `.idea/libraries/ingot_*`
  that the model no longer names are removed, and so are member modules in
  `.idea/ingot/members/`.
- **No hidden network.** Like `ingot model`, a sync answers from `ingot.lock` and the cache
  when they are current, with no git host contacted. Otherwise it resolves and fetches as
  `ingot model` does. With `--no-fetch`, trees are read from the mirrors already in the
  cache; when the cache cannot answer, the files are written without the packages that
  have no tree, and a warning names each one.
- **Ignored by git.** `ingot init` appends the generated paths to `.gitignore` (creating
  it when needed): `/.project`, `/.classpath`, `/.settings/`, `/bin/`, `/*.iml`,
  `/.idea/modules.xml`, `/.idea/misc.xml`, `/.idea/ingot/`, `/.idea/libraries/ingot_*.xml`
  and `/out/` (the output folders the files name). A line already covered, such as an
  existing `.idea/`, is not added twice. `ide sync` itself never edits `.gitignore`, a file
  under version control the user did not ask it to touch; when lines are missing it
  prints a `hint:` with them, including each member's Eclipse files (`/lib/.project`, ...).
- **Run anywhere in the workspace.** Run in a member's directory, `ide sync` writes the
  files of the whole workspace at its root
  ([commands in a member directory](manifest.md#commands-in-a-member-directory)).

A Build Server Protocol server is a later option if file generation proves too static; it
is deliberately not the first step because BSP support differs between editors.

### Manual check: VS Code with the Java extension

1. Install "Extension Pack for Java" (or only "Language Support for Java by Red Hat",
   `redhat.java`) and make a JDK of the manifest's `java` release known to it
   (`java.configuration.runtimes` with the name `JavaSE-25`, or `JAVA_HOME`).
2. In a project with a git dependency, run `ingot lock` and `ingot ide sync`.
3. Open the folder. The status bar shows the Java language server importing an Eclipse
   project (not Gradle or Maven). The Java Projects view lists `ingot-<name>-java`
   folders.
4. Type a class of the dependency in a root source file. Completion offers it and adds
   the import; there is no "cannot be resolved" diagnostic.
5. Go to Definition (F12) on that class opens the file under
   `~/.ingot/src/<path>@<version>-<commit>/`, read-only.
6. If the workspace was opened before the sync, run "Java: Clean Java Language Server
   Workspace" once, since jdt.ls caches the project description.

### Manual check: IntelliJ IDEA

1. Run `ingot ide sync`, then File, Open, and pick the project directory (not a Gradle
   or Maven file). IntelliJ opens the `.idea` project.
2. If IntelliJ reports that the SDK `25` is missing, choose a JDK of that release in
   Project Structure, Project, SDK, or name an installed JDK `25`.
3. The Project view shows the root module and, grouped under `ingot`, one module per git
   package whose content root is in `~/.ingot/src`.
4. A class of a dependency resolves in a root source file, and Navigate, Declaration
   opens the cached file; editing it reports that the file is read-only.
5. Run `ingot ide sync` again after changing `ingot.toml`; IntelliJ reloads the changed
   files.

## Tier 3: `ingot lsp` and the IntelliJ plugin

Some help needs live data: which tags exist, what the lock says, whether a newer
version is out. `ingot lsp` is a language server for `ingot.toml` that uses the core
directly. It speaks LSP over stdin and stdout (`ingot lsp`, or `ingot lsp --stdio` for
clients that pass the flag) and only handles files named `ingot.toml`, so it can be
attached to every TOML file next to Taplo.

| Capability | What it does | Network |
| :-- | :-- | :-- |
| Completion | Inside a version string (`"1.4.0"`, `{ version = "..." }`) lists the semver tags of that repository, newest first; inside `{ tag = "..." }` lists the tag names. Tags that are not versions are left out. Inside `kind = "..."` of `[dependencies]` lists `compile`, `compile-only` and `runtime-only` ([dependency kinds](manifest.md#dependency-kinds)), without the network. | Yes: `git ls-remote` (for a repository with no mirror yet, the fetch that creates it), only when completion is requested, cached for 5 minutes per URL; the listing is kept as the freshness record |
| Hover | On a dependency: the locked version and tag, the full commit, the source URL, who requires it (this manifest and every locked package that depends on it), and the requirement that selected its version, with a pointer to [`ingot why`](why.md) | No: reads `ingot.lock`, the saved manifests and the mirrors |
| Diagnostics | TOML syntax and manifest errors at the position the core parser reports; every invalid package path; no `ingot.lock` yet; lock out of date, on the dependency that changed; two majors of one package in the graph, when the git cache already holds the graph | No: the buffer, `ingot.lock` and the git cache |
| Diagnostics: freshness | Newer releases on the requirement string (information, `update-available`: the newest compatible release and the newest major); a locked tag that named another commit at the last host read (warning, `tag-moved`). See [freshness](freshness.md#language-server) | No: the [freshness records](freshness.md#the-freshness-record) of the last host read by any command, completion included |
| Code action: update | Update to the latest compatible tag: same major, no pre-release, keeping the `version` or `tag` spelling | No: tags from the last completion, the freshness record, or the cache |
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
   fetches on open; it shows what is locked and offers to resolve. The bridges are
   the exception by nature: an IDE import is a Gradle or Maven build, and the plugin or
   the extension resolves and fetches when the build starts, as the build tool does for any
   dependency.
