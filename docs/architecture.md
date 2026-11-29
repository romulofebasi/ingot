# Architecture

This document describes how Ingot is built and why. Decisions are recorded in
[ADRs](adr/index.md); this page explains how they fit together.

## Goals and non-goals

Goals:

- A git repository and a semver tag are enough to publish a JVM library.
- Private repositories work with the developer's own git credentials.
- Resolution is deterministic and verifiable: same manifest, same versions, same bytes.
- Existing Gradle and Maven projects adopt Ingot without changing build tools.
- Every IDE works, first through the build tools it already understands.

Non-goals:

- Replacing Maven Central. Published artifacts stay where they are and are passed through.
- A plugin system or build scripts. Ingot compiles declared sources; it does not run
  arbitrary build logic from dependencies ([ADR-0001](adr/0001-dependency-layer-bridge-first.md)).
- A hosted registry. The repository path is the identity ([ADR-0002](adr/0002-package-identity-and-versions.md)).

## System context

```mermaid
flowchart TB
    dev([Developer])
    ci([CI job])
    ide([IDE])

    subgraph ingot [Ingot]
        cli[ingot CLI]
        core[ingot-core]
        gp[Gradle settings plugin]
        mx[Maven core extension]
        lsp[ingot lsp]
    end

    git[(Git hosts<br/>GitHub, GitLab, Gitea,<br/>file:// for tests)]
    central[(Maven Central and<br/>company repositories)]

    dev --> cli
    dev --> ide
    ci --> cli
    ci --> gp
    ide --> gp
    ide --> mx
    ide --> lsp
    cli --> core
    gp --> core
    mx --> core
    lsp --> core
    core -->|system git| git
    gp -.->|maven: coordinates passed through| central
    mx -.-> central
```

Ingot resolves git packages. Maven coordinates declared in a manifest are handed to the
host build tool unchanged, so Gradle and Maven keep resolving them with their own
repositories, mirrors and proxies.

## Modules

```mermaid
flowchart LR
    subgraph core [ingot-core: JDK only]
        manifest[manifest<br/>TOML subset parser]
        version[version<br/>SemVer, requirements]
        resolve[resolve<br/>MVS]
        source[source<br/>PackageSource SPI]
        gitsrc[source.git<br/>system git, mirrors]
        lock[lock<br/>ingot.lock]
        hash[hash<br/>content hash]
        model[model<br/>ingot.model/1]
    end
    cli[ingot-cli] --> core
    gradle[ingot-gradle-plugin] --> core
    maven[ingot-maven-extension] --> core
    lspmod[ingot-lsp<br/>v0.4.0] --> core

    manifest --> version
    resolve --> source
    resolve --> manifest
    gitsrc -.implements.-> source
    lock --> hash
    model --> resolve
```

| Module | Responsibility | Depends on |
| :-- | :-- | :-- |
| `ingot-core` | Manifest, versions, resolution, git source, lockfile, content hash, model | JDK 25 only |
| `ingot-cli` | Command-line entry point and output formatting | `ingot-core` |
| `ingot-gradle-plugin` | Settings plugin that turns packages into source projects | `ingot-core`, Gradle API |
| `ingot-maven-extension` | Core extension that adds packages as reactor modules, with a workspace reader | `ingot-core` (bundled in its jar), Maven API (provided) |
| `ingot-lsp` | Language server for `ingot.toml` (`ingot lsp`), with JSON-RPC on the JDK | `ingot-core` |

`ingot-core` has **no third-party dependencies** ([ADR-0005](adr/0005-jdk-only-core-and-system-git.md)).
It is loaded inside Gradle and Maven class loaders, where a second copy of a TOML or
JSON library would conflict with the host's.

## Resolution

Resolution turns a root manifest into a **build list**: exactly one version per
package. It uses minimal version selection ([ADR-0003](adr/0003-minimal-version-selection.md)).

```mermaid
sequenceDiagram
    autonumber
    participant U as ingot lock
    participant R as Resolver (MVS)
    participant S as GitSource
    participant G as git
    participant L as Lockfile

    U->>R: resolve(root manifest)
    loop each (package, minimum) not yet visited
        R->>S: versions(package)
        S->>G: git ls-remote --tags url
        G-->>S: refs/tags/v1.4.0 a91f3c0 ...
        R->>S: manifest(package, 1.4.0)
        S->>G: git fetch (mirror) + git show a91f3c0:ingot.toml
        G-->>S: manifest text
        S-->>R: dependencies of package@1.4.0
    end
    R-->>U: build list = max minimum per package
    U->>S: contentHash(package, commit)
    S->>G: git ls-tree -r + cat-file --batch
    U->>L: write sorted entries (version, tag, commit, hash)
```

The algorithm, in one paragraph: start from the root requirements; for every
(package, version) pair reached, read that version's manifest and add its requirements;
the build list holds, for each package, the highest version that any reached manifest
required. Major versions are different identities on the class path, so a graph that
requires `1.x` and `2.x` of the same package is an error that shows both requirement
paths.

MVS never picks "the latest tag". It picks the highest version **someone asked for**.
Upgrading is an explicit act (`ingot update`, planned) that edits a manifest, so a
new upstream release can never change a build by itself.

## Integrity

| Threat | Defense |
| :-- | :-- |
| A tag is moved to another commit | The lock stores the commit; verification fails and names both commits |
| History is rewritten under the same commit id | The lock stores a SHA-256 content hash computed from file contents, not from git object ids |
| A mirror or cache is tampered with | The hash is recomputed when sources are materialized |
| A dependency runs code at build time | Ingot packages have no build scripts; annotation processors require an explicit opt-in (v0.7.0) |

The content hash is computed over the tree at the commit:
`sha256( for each file sorted by path: path + "\0" + hex(sha256(content)) + "\n" )`.
It does not depend on git's object format, so a SHA-256 git repository, a vendored
copy and an exported bundle produce the same value. See [lockfile.md](lockfile.md).

## Caches

```
$INGOT_HOME (default ~/.ingot)
├── git/
│   └── <sha256(url)[0:16]>.git      bare mirror, one per repository URL
├── src/
│   └── <path>@<version>-<commit[0:12]>/   read-only source tree, extracted from the mirror
├── verified/
│   └── <key>                        verification record of one tree (path, commit, hash)
└── build/                           compiled outputs, content-addressed (v0.7.0)
```

Mirrors make repeated resolution offline-capable: `ls-remote` is attempted first and a
network failure falls back to the mirror's tags with a warning. When `ingot.lock` matches
the manifest and the mirrors hold every locked commit, commands skip the network
entirely ([lock fast path](lockfile.md#the-fast-path)). A tree is hashed once when it is
written or checked and the result is recorded under `verified/`; later commands trust the
record and read no file of the tree until `--verify` asks
([verify once](lockfile.md#verify-once)). Source trees are never modified in place. Bridges write their build outputs outside `src/`.

The layout above is v0.2.0. From v0.3.0 the global store of
[ADR-0012](adr/0012-global-content-addressed-store.md) replaces per-version copies:

```
$INGOT_HOME
├── git/                             mirrors, as above
├── store/sha256/<2>/<62>            every file once, by content
├── src/<path>@<version>-<commit>/   trees made of clones or hardlinks into store/
└── out/<key>/                       compiled jar and sources jar per (commit, JDK, flags)
```

## Usage modes

[ADR-0009](adr/0009-usage-modes.md) defines how far a project hands its build to Ingot:

| Mode | Who compiles | Default for |
| :-- | :-- | :-- |
| Bridge | Gradle or Maven, git packages as source projects | Existing projects |
| Hybrid | Gradle or Maven, consuming jars Ingot compiled once per machine | Speed without migrating |
| Standalone (opt-in) | `ingot build`, `test`, `run`, `package` | Projects without custom build logic |

## Performance

Speed is measured, not asserted. [ADR-0011](adr/0011-performance-budgets-and-benchmarking.md)
sets the budgets and the continuous benchmarks; the work that meets them is architectural
first (lock fast path, parallel resolution, minimal fetch, verify once, the store), and the
implementation language is reviewed against the same numbers
([ADR-0010](adr/0010-implementation-language.md)).

## Credentials

Ingot runs the system `git` with `GIT_TERMINAL_PROMPT=0`. Everything a developer has
configured keeps working: SSH agents, credential helpers (`gh auth setup-git`, the macOS
keychain, Git Credential Manager), `url.<base>.insteadOf` rewrites and proxies.
Ingot never reads, stores or logs a credential. When git reports an authentication
failure, Ingot explains how to configure one. In CI, the trusted export flow
([ADR-0008](adr/0008-private-libraries-vendor-and-export.md)) keeps credentials out of
pull-request jobs.

## The integration contract

Every consumer of resolution reads one document, `ingot.model/1`
([ADR-0006](adr/0006-ingot-model-integration-contract.md), [model.md](model.md)):

```mermaid
flowchart LR
    core[ingot-core] -->|ingot model --json| model{{ingot.model/1}}
    model --> gp[Gradle plugin:<br/>synthesized java-library projects]
    model --> mx[Maven extension:<br/>synthesized reactor modules,<br/>workspace reader]
    model --> sync[ingot ide sync:<br/>.classpath, .iml]
    model --> lsp[ingot lsp:<br/>hover, diagnostics]
    model --> tools[Third-party tools,<br/>SBOM, dashboards]
```

The bridges run the core in process and use the same Java types; external tools run
`ingot model` and parse JSON. The schema is published in `schemas/` and grows
additively within `/1`.

## How a bridge builds a git dependency

The Gradle plugin is the first and most important integration ([gradle-plugin.md](gradle-plugin.md)):

```mermaid
flowchart TB
    s[settings.gradle.kts<br/>plugins id br.com.febasi.ingot] --> r[resolve ingot.toml with ingot-core]
    r --> f[materialize sources in ~/.ingot/src]
    f --> p["include(':ingot:money-java')<br/>projectDir = cached source<br/>buildDir = build/ingot/..."]
    p --> j[apply java-library,<br/>release from manifest,<br/>dependencies from the resolution graph]
    j --> sub[substitute the package coordinate<br/>and the Maven coordinates it provides]
    sub --> ide[IDE import: modules with sources,<br/>breakpoints, navigation]
```

Because each dependency is a real Gradle project, IntelliJ, Eclipse Buildship and the
VS Code Gradle extension show it as a module: go to definition lands in real source,
breakpoints work, and Gradle compiles it incrementally.

The Maven core extension does the same with Maven's means ([maven-extension.md](maven-extension.md)):

```mermaid
flowchart TB
    x[.mvn/extensions.xml<br/>ingot-maven-extension] --> r[afterSessionStart: resolve ingot.toml<br/>with ingot-core, before any POM is read]
    r --> w[write .ingot/maven/name/pom.xml<br/>sourceDirectory = cached source]
    w --> a[afterProjectsRead: add the modules<br/>in front of the reactor]
    a --> d[point dependencies on package and<br/>provided coordinates at the selected module]
    d --> wr[workspace reader: module outputs,<br/>relocation POMs for other versions]
```

Maven compiles each package with its own compiler plugin, in the same reactor as the
project, and never reads a POM the package ships.

## Source layout

```
ingot/
├── ingot-core/      resolution engine (JDK only)
├── ingot-cli/       the ingot command
├── ingot-gradle-plugin/  the Gradle settings plugin (bridge mode)
├── ingot-maven-extension/  the Maven core extension (bridge mode)
├── schemas/         JSON Schemas: ingot.toml, ingot.model/1
├── docs/            this documentation and the ADRs
└── scripts/         release, toolchain check, standards scripts
```
