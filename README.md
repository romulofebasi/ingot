# Ingot

**Git-native dependencies for the JVM. Drop-in for Gradle and Maven.**

Point at a repository, pin a tag, build. Private repositories work with the git
credentials you already have: no `settings.xml` tokens, no package registry, no
third-party build service.

```toml
# ingot.toml
#:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json

[package]
name   = "billing"
module = "com.acme.billing"
java   = "25"

[dependencies]
"github.com/acme/money-java"        = "1.4.0"                 # minimum 1.4.0 within major 1
"github.com/acme/internal-sdk"      = { tag = "v2.1.0" }      # private: uses your SSH agent
"maven:com.fasterxml.jackson.core:jackson-databind" = "2.18.2" # handed to Gradle or Maven as is
```

```console
$ ingot lock
resolved 3 packages (2 git, 1 maven) in 0.4s
wrote ingot.lock

$ ingot tree
billing
├── github.com/acme/money-java 1.4.2 (a91f3c0)
│   └── github.com/acme/decimal-java 0.9.1 (5be27d4)
└── github.com/acme/internal-sdk 2.1.0 (0c4e88a)
```

> Status: pre-release, private. The core resolver and CLI are under active development
> in milestone [v0.2.0](https://github.com/romulofebasi/ingot/milestone/1). Nothing here is
> published yet. See the [roadmap](ROADMAP.md).

## Why

Swift went from CocoaPods and Carthage to SwiftPM, and dependency management became a
URL and a version. Java still lives in two worlds:

| You want to | Maven or Gradle today | With Ingot |
| :-- | :-- | :-- |
| Depend on a library that lives in git | Publish it somewhere first, or use JitPack | Add the repository path |
| Depend on a **private** library | A token in `settings.xml` or `gradle.properties`, even to read | Your SSH agent or `gh auth`, nothing else |
| Use your fork of a published library | Publish the fork under new coordinates | `provides = ["maven:group:artifact"]` |
| Know a tag was not moved | Trust the server | `ingot.lock` stores the commit and a content hash |
| Open it in your IDE | Works | Works: dependencies are source modules you can step into |

Gradle has had experimental source dependencies since 2018, without locking and with
broken IDE import. JitPack builds on someone else's machine and charges for private
repositories. A longer comparison is in [docs/comparison.md](docs/comparison.md).

## How it works

```mermaid
flowchart LR
    M[ingot.toml] --> C[ingot core]
    C -->|ls-remote, fetch| G[(git: GitHub, GitLab,<br/>self-hosted, local)]
    C -->|MVS| L[ingot.lock]
    C --> MD[ingot.model/1]
    MD --> GP[Gradle plugin]
    MD --> MX[Maven extension]
    MD --> IDE[IDEs: sync, LSP]
    MD --> CLI[ingot build]
```

1. **Identity is the repository path.** `github.com/acme/money-java` is both the name
   and the place. No registry, no namespace squatting.
2. **Versions are semver tags.** A requirement is a minimum; the build uses the highest
   minimum anyone in the graph asked for ([minimal version selection](docs/adr/0003-minimal-version-selection.md)).
   The same manifest resolves to the same versions next year, lockfile or not.
3. **The lockfile is an integrity record.** It stores the commit and a SHA-256 of the
   source tree for every package. A moved tag fails the build.
4. **The core speaks one contract.** Every integration (Gradle, Maven, IDEs) consumes
   [`ingot.model/1`](docs/model.md) instead of resolving on its own.

The full design, with diagrams, is in [docs/architecture.md](docs/architecture.md).

## Use it with your build

Ingot does not ask you to leave Gradle or Maven. It adds git dependencies to them.

```kotlin
// settings.gradle.kts (v0.3.0)
plugins { id("br.com.febasi.ingot") version "0.3.0" }
```

```xml
<!-- .mvn/extensions.xml (v0.5.0) -->
<extension>
  <groupId>br.com.febasi.ingot</groupId>
  <artifactId>ingot-maven-extension</artifactId>
  <version>0.5.0</version>
</extension>
```

Any existing Gradle or Maven library becomes an Ingot package by adding an `ingot.toml`
at its root. The standard `src/main/java` layout is the Ingot layout.

Three modes, chosen per project ([ADR-0009](docs/adr/0009-usage-modes.md)): **bridge**
(Gradle or Maven compile git packages as source projects), **hybrid** (they consume jars
Ingot compiled once per machine) and **standalone**, an opt-in `ingot build` with no
plugins and no build scripts for projects that can drop Gradle or Maven.

## IDE support

| Editor | How |
| :-- | :-- |
| IntelliJ IDEA, Eclipse, VS Code, NetBeans | Through the Gradle or Maven bridge: dependencies appear as modules with sources |
| VS Code, Neovim, Zed, Helix, Eclipse | `ingot ide sync` writes the files jdt.ls reads, for projects without Gradle or Maven |
| Any editor with TOML support | JSON Schema for `ingot.toml`: completion, hover docs, validation |
| Any LSP client | `ingot lsp`: version completion from git tags, lock drift diagnostics |

Details and the plan per editor: [docs/ide-integration.md](docs/ide-integration.md).

## Commands

| Command | What it does |
| :-- | :-- |
| `ingot init` | Write an `ingot.toml` for the current directory |
| `ingot resolve` | Print the build list without writing anything |
| `ingot lock` | Resolve and write `ingot.lock` |
| `ingot fetch` | Download and verify the sources of every locked package |
| `ingot tree` | Show the dependency graph with resolved versions and commits |
| `ingot model` | Emit `ingot.model/1` JSON for bridges and tools |

Add `--locked` to fail instead of changing the lock, and `--json` for machine output.

## Documentation

- [Architecture](docs/architecture.md): components, resolution, caches, trust boundaries
- [Manifest reference](docs/manifest.md): every key of `ingot.toml`
- [Lockfile](docs/lockfile.md): format and verification rules
- [`ingot.model/1`](docs/model.md): the integration contract
- [IDE integration](docs/ide-integration.md)
- [Security model](docs/security.md)
- [Comparison with existing tools](docs/comparison.md)
- [Architecture decision records](docs/adr/index.md)

## Building from source

Requires JDK 25 or newer and git.

```console
$ ./gradlew check          # compile and run every test
$ ./gradlew :ingot-cli:installDist
$ ingot-cli/build/install/ingot/bin/ingot --help
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for the workflow and conventions.

## License

Not decided yet. The repository is private until the license and the public
organization are settled ([ING-18](https://github.com/romulofebasi/ingot/issues/18)).
