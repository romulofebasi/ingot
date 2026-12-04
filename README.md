<p align="center">
  <img src="docs/assets/brand/seal.svg" width="104" alt="Ingot seal">
</p>

<h1 align="center">Ingot</h1>

<p align="center"><strong>Git-native dependencies for the JVM. Drop-in for Gradle and Maven.</strong></p>

<p align="center">
  <img src="docs/assets/badges/ingot-git-native.svg" alt="ingot: git-native">
  <img src="https://img.shields.io/badge/status-pre--release-9E3F1C?labelColor=1a1712" alt="status: pre-release">
  <img src="https://img.shields.io/badge/java-25-E8794A?labelColor=1a1712" alt="java: 25">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-E8794A?labelColor=1a1712" alt="license: Apache-2.0"></a>
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#features">Features</a> ·
  <a href="docs/commands.md">Commands</a> ·
  <a href="#roadmap">Roadmap</a> ·
  <a href="docs/README.md">Docs</a>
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
"github.com/acme/mono/ledger"       = { version = "0.3.0", path = "ledger" } # one package of a monorepo, tags ledger/v0.3.0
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

> [!NOTE]
> Pre-release, private. v0.8.0 is the latest release, on GitHub only. The Gradle plugin and
> the Maven extension are published to the Plugin Portal and Maven Central when the repository
> goes public; until then, use them from a [local build](CONTRIBUTING.md#using-a-local-build).

## Why

Swift went from CocoaPods and Carthage to SwiftPM, and dependency management became a
URL and a version. Java still lives in two worlds:

| You want to | Maven or Gradle today | With Ingot |
| :-- | :-- | :-- |
| Depend on a library that lives in git | Publish it somewhere first, or use JitPack | Add the repository path |
| Depend on a **private** library | A token in `settings.xml` or `gradle.properties`, even to read | Your SSH agent or `gh auth`, nothing else |
| Use your fork of a published library | Publish the fork under new coordinates | `provides = ["maven:group:artifact"]` |
| Know a tag was not moved | Trust the server | `ingot.lock` stores the commit and a content hash |
| Open it in your IDE | Works | Works: dependencies come with sources you can step into |

Gradle source dependencies have no locking and break IDE import; JitPack builds on someone
else's machine. The longer comparison: [docs/comparison.md](docs/comparison.md).

## Quick start

**1. Install `ingot`.** Download the native binary for macOS or Linux from the latest release,
or run `scripts/install.sh`, which also checks it against `SHA256SUMS`. `git` must be on `PATH`.
[Install guide](docs/install.md).

**2. Declare.** `ingot init` writes an `ingot.toml`; add dependencies as above. Any Gradle or
Maven library becomes an Ingot package by adding an `ingot.toml` at its root: the standard
`src/main/java` layout is the Ingot layout ([manifest reference](docs/manifest.md)).

**3. Lock.** `ingot lock` resolves and writes `ingot.lock`. Commit both files.

**4. Build** with the tool you already use. Ingot adds git dependencies to it:

<details>
<summary><b>Gradle</b>: a settings plugin, compiled jars with sources</summary>

```kotlin
// settings.gradle.kts: next to ingot.toml
plugins { id("br.com.febasi.ingot") version "0.8.0" }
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

Each git package is compiled once per machine and consumed as a jar with a sources jar, so
your IDE navigates and debugs into it. `ingot { source("<path>") }` builds one from source
instead. Gradle daemon on JDK 25. [Gradle plugin](docs/gradle-plugin.md).

</details>

<details>
<summary><b>Maven</b>: a core extension, packages as reactor modules</summary>

```xml
<!-- .mvn/extensions.xml: next to ingot.toml -->
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>0.8.0</version>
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

Each git package becomes a reactor module whose sources are the read-only tree in the Ingot
cache. Maven 3.9 or newer on JDK 25. [Maven extension](docs/maven-extension.md).

</details>

<details>
<summary><b>No build tool</b>: <code>ingot build</code>, <code>test</code>, <code>run</code>, <code>package</code></summary>

```console
$ ingot build             # javac into build/libs, skipped when nothing changed
$ ingot test              # JUnit Platform
$ ingot run -- --port 8080
$ ingot package --fat     # one runnable jar
```

An opt-in mode with no plugins and no build scripts, for projects that can drop Gradle or
Maven. [Standalone mode](docs/standalone.md).

</details>

The three modes, bridge, hybrid and standalone, are defined in
[ADR-0009](docs/adr/0009-usage-modes.md); where scopes, shading, ProGuard and signing live in
each is in [build customization](docs/build-customization.md).

## Features

| | What you get |
| :-- | :-- |
| **Git is the registry** | The repository path is the name, semver tags are the versions. Packages in monorepo subdirectories and multi-package workspaces. [Manifest](docs/manifest.md) |
| **Private by default** | Reads with the git credentials you already have. No tokens in build files. |
| **Reproducible** | [Minimal version selection](docs/adr/0003-minimal-version-selection.md): the same manifest resolves to the same versions next year. The lock records commit and content hash, so a moved tag fails. [Lockfile](docs/lockfile.md) |
| **Signed and trusted** | Tags verified against your trust policy (SSH and OpenPGP), the signer recorded in the lock, and a changed signer never accepted silently. [Trust](docs/trust.md) |
| **Your build, unchanged** | Gradle plugin and Maven extension; Maven artifacts stay with Maven. [Install](docs/install.md) |
| **Standalone and native** | `ingot build`, `test`, `run`, `package` without build scripts; a native CLI that needs no JVM to start. [Standalone](docs/standalone.md) |
| **Every editor** | IntelliJ, Eclipse, VS Code and NetBeans through the bridges; `ingot ide sync` and `ingot lsp` for the rest; a JSON Schema for `ingot.toml`. [IDE integration](docs/ide-integration.md) |
| **Fast and offline** | No network when the lock answers, one copy of each file on disk, parallel git per host, compiled packages reused across projects. [Benchmarks](docs/benchmarks.md) |
| **CI without credentials** | Vendoring, verified bundles and a trusted export for pull-request builds; shared caches. [CI recipes](docs/ci.md) |
| **Stay current** | `ingot outdated`, `ingot update`, and a daily one-line hint that never phones home. [Freshness](docs/freshness.md) |
| **Release with proof** | `ingot release` and `api-diff` check the version against the API change ([release](docs/release.md)) |
| **Explain and account** | `ingot why` and `why-not` for every version; CycloneDX and SPDX SBOMs and a license policy from the lock. [Why](docs/why.md), [SBOM](docs/sbom.md) |

Every command, its options and the environment variables: [docs/commands.md](docs/commands.md).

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
    C --> CLI["ingot build (standalone)"]
```

1. **Identity is the repository path.** `github.com/acme/money-java` is both the name
   and the place. No registry, no namespace squatting.
2. **Versions are semver tags.** A requirement is a minimum; the build uses the highest
   minimum anyone in the graph asked for.
3. **The lockfile is an integrity record.** Every package is stamped like a real ingot:
   tag, commit and a SHA-256 of the source tree. A moved tag is never accepted.
4. **The core speaks one contract.** Every integration consumes
   [`ingot.model/1`](docs/model.md) instead of resolving on its own.

<p align="center">
  <img src="docs/assets/brand/hallmark-copper.svg" width="400" alt="Ingot hallmark: tag 1.4.2, commit a91f3c0, sha256 41d79b">
</p>

The full design is in [docs/architecture.md](docs/architecture.md); what each stamp protects
against, in [the hallmark](docs/lockfile.md#the-hallmark).

## Roadmap

```mermaid
timeline
    title Ingot releases
    v0.2 : Core resolution : Lock with integrity
    v0.5 : Gradle and Maven bridges : Editors : Vendoring
    v0.6 : Private libraries in CI : Freshness
    v0.7 : Standalone build : Native CLI
    v0.8 : ingot why : SBOM and licenses
    v0.9 : Signed tags : Verified semver
    v1.0 : Public organization : IntelliJ plugin
    v1.1 : ingot mcp : ingot patch
    v1.2 : Organization index : Verified binaries
```

| Version | Theme | Status |
| :-- | :-- | :-- |
| v0.8.0 | Explain and account: `ingot why`, SBOM and licenses | Released (GitHub only) |
| v0.9.0 | Supply chain trust: signed tags, trust policy, verified semver | In progress |
| v1.0.0 | Stable contracts, public organization, Maven Central and the Plugin Portal | Planned |
| v1.1.0 | Agents and everyday fixes: `ingot mcp`, local patches | Planned |
| v1.2.0 | Organization scale: dependency index, verified binaries | Planned |

Full plan, issue by issue: [ROADMAP.md](ROADMAP.md). What changed: [CHANGELOG.md](CHANGELOG.md).

## Documentation

| Guide | For |
| :-- | :-- |
| [Install](docs/install.md) | Binary, Gradle plugin, Maven extension, signatures, from source |
| [Commands](docs/commands.md) | Every command, options and environment variables |
| [Manifest](docs/manifest.md) and [lockfile](docs/lockfile.md) | `ingot.toml` keys, `ingot.lock` format and verification |
| [Gradle](docs/gradle-plugin.md), [Maven](docs/maven-extension.md), [standalone](docs/standalone.md) | Each build mode in depth |
| [CI recipes](docs/ci.md) | Locked builds, caches, vendoring, credentialless pull requests |
| [Security model](docs/security.md) | What Ingot protects against, and what it does not |
| [Architecture](docs/architecture.md) | Components, resolution, caches, trust boundaries |

All guides: [docs/README.md](docs/README.md). Design decisions: [ADRs](docs/adr/index.md).
Show that your library is an Ingot package: [badges](docs/brand.md#badges).

## Contributing

Requires JDK 25 and git: `./gradlew check` runs every test. Setup, workflow and conventions
are in [CONTRIBUTING.md](CONTRIBUTING.md). Found a bug or have an idea?
[Open an issue](https://github.com/romulofebasi/ingot/issues/new/choose) with one of the forms.
Questions: [SUPPORT.md](SUPPORT.md). Vulnerabilities: [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE), copyright Febasi. Contributions are welcome under the
[Developer Certificate of Origin](CONTRIBUTING.md#developer-certificate-of-origin); how the
project is run is in [GOVERNANCE.md](GOVERNANCE.md). The Ingot name and marks are trademarks
of Febasi: use them freely to point at the project, as [TRADEMARKS.md](TRADEMARKS.md) describes.

---

<p align="center">
  <img src="docs/assets/brand/assay-stamp-copper.svg" width="120" alt="Ingot assay stamp: cast from git, pinned by tag, sealed by hash">
  <br>
  <sub>Cast from git. Pinned by tag. Sealed by hash. A <a href="https://febasi.com.br/products/ingot">Febasi Labs</a> project.</sub>
</p>
