<p align="center">
  <img src="docs/assets/brand/seal.svg" width="104" alt="Ingot seal">
</p>

<h1 align="center">Ingot</h1>

<p align="center"><strong>Git-native dependencies for the JVM. Drop-in for Gradle and Maven.</strong></p>

<p align="center">
  <img src="docs/assets/badges/ingot-git-native.svg" alt="ingot: git-native">
  <img src="https://img.shields.io/badge/status-pre--release-9E3F1C?labelColor=1a1712" alt="status: pre-release">
  <img src="https://img.shields.io/badge/java-25-E8794A?labelColor=1a1712" alt="java: 25">
</p>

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

> Status: pre-release, private. The core resolver and CLI of milestone
> [v0.2.0](https://github.com/romulofebasi/ingot/milestone/1) are merged, and so is the
> Gradle settings plugin of v0.3.0; benchmarks and performance work are next. Nothing is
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

## The hallmark

Real ingots are stamped with what makes them trustworthy: purity, weight, serial. Every
package in `ingot.lock` carries the same kind of stamp.

<p align="center">
  <img src="docs/assets/brand/hallmark-copper.svg" width="440" alt="Ingot hallmark: tag 1.4.2, commit a91f3c0, sha256 41d79b">
</p>

| Stamp | Lock field | What it protects against |
| :-- | :-- | :-- |
| Tag | `version`, `tag` | Ambiguity: the version is the tag a maintainer published |
| Commit | `commit` | A moved tag: resolution fails and names both commits |
| SHA-256 | `hash` | A rewritten history or a tampered cache: the content itself is checked |

See [docs/lockfile.md](docs/lockfile.md) for the exact rules.

## Install

Every release from v0.7.0 on attaches a native `ingot` binary (GraalVM native image, no JVM
needed) for macOS arm64 and x64 and Linux x64 and arm64, as
`ingot-<version>-<os>-<arch>.tar.gz`, with a `SHA256SUMS` file. `git` must be on `PATH`.

While the repository is private, download with an authenticated
[GitHub CLI](https://cli.github.com) and check the archive before installing it:

```console
$ v=0.7.0; a=ingot-$v-macos-arm64.tar.gz
$ gh release download v$v -R romulofebasi/ingot -p "$a" -p SHA256SUMS
$ grep " $a\$" SHA256SUMS | shasum -a 256 -c -
$ tar -xzf "$a" && install -m 0755 "ingot-$v-macos-arm64/ingot" ~/.local/bin/ingot
```

`scripts/install.sh [version]` does the same for the current machine: it picks the archive
for its OS and architecture, verifies it against `SHA256SUMS`, and installs to
`~/.local/bin` (or `INGOT_INSTALL_DIR`). It uses `gh` when it is authenticated and plain
`curl` otherwise.

A Homebrew formula is rendered for every release (`ingot.rb` among the assets). The
`brew install` tap is published when the repository moves to the public Febasi
organization ([ING-18](https://github.com/romulofebasi/ingot/issues/18)); Homebrew cannot
download private release assets.

Without a release, build the JVM distribution or the native image from source (below).

## Use it with your build

Ingot does not ask you to leave Gradle or Maven. It adds git dependencies to them.

```kotlin
// settings.gradle.kts: next to ingot.toml
pluginManagement { includeBuild("../ingot") }   // a checkout of this repository, until it is published
plugins { id("br.com.febasi.ingot") }
```

```kotlin
// build.gradle.kts
dependencies {
    implementation(ingot("github.com/acme/money-java"))
}
```

```console
$ ./gradlew build                      # writes ingot.lock when the resolution changed
$ ./gradlew build -Pingot.locked=true  # in CI: fail instead of changing ingot.lock
```

Each git package is compiled once per machine and consumed as a jar with a sources jar
(binary mode, the default), so a second project reuses it without compiling, and your IDE
navigates and debugs into its sources. `ingot { source("<path>") }` in
`settings.gradle.kts` makes a package a project `:ingot:<name>` built from the read-only
tree in the Ingot cache instead, and `ingot { mode = "source" }` does it for all. The Gradle
daemon needs JDK 25. Details: [docs/gradle-plugin.md](docs/gradle-plugin.md).

Maven 3.9 or newer, with a core extension:

```xml
<!-- .mvn/extensions.xml: next to ingot.toml -->
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>0.2.0</version>   <!-- ./gradlew :ingot-maven-extension:publishToMavenLocal, until it is published -->
  </extension>
</extensions>
```

```xml
<!-- pom.xml -->
<dependency>
  <groupId>github.com.acme</groupId>
  <artifactId>money-java</artifactId>
  <version>1.4.2</version>
</dependency>
```

```console
$ mvn verify                      # writes ingot.lock when the resolution changed
$ mvn verify -Dingot.locked=true  # in CI
```

Each git package becomes a reactor module under `.ingot/maven/` whose sources are the
read-only tree in the Ingot cache. Maven runs on JDK 25. Details:
[docs/maven-extension.md](docs/maven-extension.md).

Any existing Gradle or Maven library becomes an Ingot package by adding an `ingot.toml`
at its root. The standard `src/main/java` layout is the Ingot layout.

Three modes, chosen per project ([ADR-0009](docs/adr/0009-usage-modes.md)): **bridge**
(Gradle or Maven compile git packages as source projects), **hybrid** (they consume jars
Ingot compiled once per machine) and **standalone**, an opt-in `ingot build` with no
plugins and no build scripts for projects that can drop Gradle or Maven.

## IDE support

| Editor | How |
| :-- | :-- |
| IntelliJ IDEA, Eclipse, VS Code, NetBeans | Through the Gradle or Maven bridge: dependencies appear as libraries with attached sources (Gradle binary mode) or as modules with sources |
| VS Code, Neovim, Zed, Helix, Eclipse | `ingot ide sync` writes the files jdt.ls reads, for projects without Gradle or Maven |
| Any editor with TOML support | JSON Schema for `ingot.toml`: completion, hover docs, validation |
| Any LSP client | `ingot lsp`: version completion from git tags, hover with the locked commit, lock drift diagnostics, quick fixes |

Details and the plan per editor: [docs/ide-integration.md](docs/ide-integration.md).

## Commands

| Command | What it does |
| :-- | :-- |
| `ingot init` | Write an `ingot.toml` for the current directory |
| `ingot resolve` | Print the build list without writing anything |
| `ingot lock` | Resolve and write `ingot.lock` |
| `ingot fetch` | Download and verify the sources of every locked package; `--export <dir>` writes them as a bundle, `--import <dir>` checks a bundle against `ingot.lock` and uses it |
| `ingot vendor` | Copy the locked sources into `vendor/ingot` with a provenance record; `--verify` checks them offline |
| `ingot tree` | Show the dependency graph with resolved versions and commits |
| `ingot model` | Emit `ingot.model/1` JSON for bridges and tools |
| `ingot outdated` | Compare every locked package with its host: newer compatible and major releases, and moved or deleted tags. Read-only; `--format json` for tools ([freshness](docs/freshness.md)) |
| `ingot update <path> [<version>]` | Raise one direct dependency (default: its newest compatible release) and write `ingot.lock` |
| `ingot lsp` | Serve the `ingot.toml` language server on stdin and stdout, for editors |
| `ingot ide sync` | Write Eclipse (jdt.ls) and IntelliJ project files from the model, for projects without Gradle or Maven |
| `ingot store status` | Show the content-addressed store, the cached source trees and the registered projects |
| `ingot store prune` | Remove cached trees and store entries that no lock on this machine references |

Add `--locked` to fail instead of changing the lock, and `--json` for machine output.
When `ingot.lock` and the cache already answer, `lock`, `fetch` and `model` make no network
call; add `--refresh` to ask the git hosts anyway ([the fast path](docs/lockfile.md#the-fast-path)).
Each source tree is hashed once and recorded, so a warm command reads no package file; add
`--verify` to hash every tree again, as CI should ([verify once](docs/lockfile.md#verify-once)).
Tags, fetches and trees of different repositories are handled in parallel, at most 8 git
operations per host at once; set `INGOT_JOBS` to change that, or to 1 to run sequentially. The
result never depends on it ([parallel resolution](docs/architecture.md#parallel-resolution)).
Source files are kept once per content in `$INGOT_HOME/store` and cloned into each tree where
the file system can clone (APFS); `INGOT_STORE_LINK` chooses `clone`, `hardlink` or `copy`
([the store](docs/store.md)). A clean CI machine can start from the sources and compiled
packages of an earlier run with `ingot store import`, checked against `ingot.lock`
([cache directories](docs/cache.md)).
Warm commands never read a host just to look for updates. What online commands already read is
kept in `$INGOT_HOME/freshness`, and at a terminal (never in CI) Ingot prints at most one line a
day when it shows newer releases or a moved tag; `INGOT_NO_UPDATE_HINTS=1` turns it off. Nothing
leaves your machine beyond the git reads you already make. Scheduled CI templates watch for
moved tags and open update pull requests ([freshness](docs/freshness.md), [CI](docs/ci.md)).

## Badges for your repository

Show that a library can be consumed from git, or that a build is pinned by Ingot.
The badges are served from [febasi.com.br](https://febasi.com.br/products/ingot#ingot-badges)
with the Ingot mark inside; the same SVGs live in
[`docs/assets/badges/`](docs/assets/badges) for projects that prefer to vendor them.

<p>
  <img src="docs/assets/badges/ingot-package.svg" alt="ingot: package">&nbsp;
  <img src="docs/assets/badges/ingot-pinned.svg" alt="ingot: pinned">&nbsp;
  <img src="docs/assets/badges/ingot-git-native.svg" alt="ingot: git-native">&nbsp;&nbsp;
  <img src="docs/assets/badges/ingot-package-hallmark-dark.svg" alt="Ingot package hallmark">
</p>

- `package`: your library has an `ingot.toml` and semver tags.
- `pinned`: your build verifies an `ingot.lock`.
- `git-native`: anything that uses Ingot.
- A version such as `v1.4.2` shows the release a project pins.

```markdown
[![ingot: package](https://febasi.com.br/badges/ingot/package.svg)](https://febasi.com.br/products/ingot)
[![ingot: pinned](https://febasi.com.br/badges/ingot/pinned.svg)](https://febasi.com.br/products/ingot)
[![ingot: git-native](https://febasi.com.br/badges/ingot/git-native.svg)](https://febasi.com.br/products/ingot)
```

Add `?style=hallmark` for the larger plaque (`&theme=light` on light pages), or use
`.json` instead of `.svg` as a [shields.io endpoint](https://shields.io/badges/endpoint-badge)
to restyle it. Anything outside `package`, `pinned`, `git-native` and a semver version
returns 404, so a badge can never be made to say something else. Without any Febasi
service, `python3 scripts/brand/badges.py` prints equivalent shields.io static URLs.
The brand rules are in [docs/brand.md](docs/brand.md).

## Documentation

- [Architecture](docs/architecture.md): components, resolution, caches, trust boundaries
- [Manifest reference](docs/manifest.md): every key of `ingot.toml`
- [Lockfile](docs/lockfile.md): format and verification rules
- [`ingot.model/1`](docs/model.md): the integration contract
- [Vendoring](docs/vendor.md): `ingot vendor`, builds without credentials
- [Trusted export](docs/trusted-export.md): private packages in credentialless pull-request CI, with a GitHub Actions example
- [Bundles and `ingot.provenance`](docs/bundle.md): the format and its verification
- [The store](docs/store.md): the content-addressed store, link modes and `ingot store prune`
- [Cache directories](docs/cache.md): `ingot store export` and `import` for CI and team caches, with a GitHub Actions example
- [Gradle settings plugin](docs/gradle-plugin.md): setup, `ingot(...)`, locked mode, IDE check
- [Maven core extension](docs/maven-extension.md): setup, coordinates, locked mode, IDE check
- [IDE integration](docs/ide-integration.md)
- [Native image](docs/native-image.md): building the native CLI and its reachability metadata
- [Security model](docs/security.md)
- [Comparison with existing tools](docs/comparison.md)
- [Benchmarks](docs/benchmarks.md): method, how to run, the v0.2.0 baseline
- [Architecture decision records](docs/adr/index.md)
- [Brand and badges](docs/brand.md)

## Building from source

Requires JDK 25 or newer and git.

```console
$ ./gradlew check          # compile and run every test
$ ./gradlew :ingot-cli:installDist
$ ingot-cli/build/install/ingot/bin/ingot --help
```

The native binary needs GraalVM for Java 25, from `GRAALVM_HOME` or downloaded by Gradle
on first use; see [docs/native-image.md](docs/native-image.md):

```console
$ ./gradlew :ingot-cli:nativeSmokeTest   # ingot-cli/build/native/nativeCompile/ingot
```

See [CONTRIBUTING.md](CONTRIBUTING.md) for the workflow and conventions. Found a bug or have
an idea? [Open an issue](https://github.com/romulofebasi/ingot/issues/new/choose) with one of
the forms. Questions: [SUPPORT.md](SUPPORT.md). Vulnerabilities: [SECURITY.md](SECURITY.md).

## License

Not decided yet. The repository stays private until the license is chosen and it moves
to the Febasi GitHub organization ([ING-18](https://github.com/romulofebasi/ingot/issues/18)).

---

<p align="center">
  <img src="docs/assets/brand/assay-stamp-copper.svg" width="120" alt="Ingot assay stamp: cast from git, pinned by tag, sealed by hash">
  <br>
  <sub>Cast from git. Pinned by tag. Sealed by hash. A <a href="https://febasi.com.br/products/ingot">Febasi Labs</a> project.</sub>
</p>
