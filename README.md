<p align="center"><img src="docs/assets/brand/seal.svg" width="104" alt="Ingot seal"></p>

<h1 align="center">Ingot</h1>

<p align="center"><strong>Git-native dependencies for the JVM. Drop-in for Gradle and Maven.</strong></p>

<p align="center">
  <img src="docs/assets/badges/ingot-git-native.svg" alt="ingot: git-native">
  <img src="https://img.shields.io/badge/status-pre--release-9E3F1C?labelColor=1a1712" alt="status: pre-release">
  <img src="https://img.shields.io/badge/java-25-E8794A?labelColor=1a1712" alt="java: 25">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache--2.0-E8794A?labelColor=1a1712" alt="license: Apache-2.0"></a>
</p>

<p align="center"><a href="#quick-start">Quick start</a> · <a href="#what-you-can-do">What you can do</a> · <a href="#use-cases">Use cases</a> · <a href="#where-ingot-fits">Where it fits</a> · <a href="docs/README.md">Docs</a></p>

Share private Java libraries straight from git, keeping your Maven or Gradle build: no
registry to publish to, no tokens in build files, versions, commits and hashes recorded in a
lockfile.

**Requirements:** a JDK 25 or newer to run the build, git 2.30 or newer with the credentials
you already use, and Gradle 9.0+ or Maven 3.9+ (or neither, with the `ingot` CLI).

> [!NOTE]
> Pre-release. The latest release is [v0.10.0](https://github.com/romulofebasi/ingot/releases/tag/v0.10.0),
> with the CLI for macOS and Linux. The Gradle plugin and the Maven extension are on Maven Central at
> 0.9.1; until the Gradle Plugin Portal lists the plugin, add `mavenCentral()` to `pluginManagement`.

## Quick start

### 1. See it work in two minutes

A local repository stands in for the library's host, so no account is needed. Install the CLI
(macOS and Linux, checked against `SHA256SUMS`; [other ways](docs/install.md)), tag a library and
use it from an app:

```sh
curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | sh
mkdir ingot-demo && cd ingot-demo && git init -q money && cd money && mkdir -p src/main/java/money
echo 'package money; public record Money(long cents) {}' > src/main/java/money/Money.java
printf '[package]\nname = "money"\njava = "25"\n' > ingot.toml
git add . && git commit -qm "money 1.0.0" && git tag v1.0.0 && cd ..

mkdir -p app/src/main/java/app && cd app
echo 'package app; public class Main { public static void main(String[] a) { System.out.println(new money.Money(1999)); } }' > src/main/java/app/Main.java
printf '[package]\nname = "app"\nmain = "app.Main"\n\n[dependencies]\n"example.com/you/money" = { version = "1.0.0", git = "%s" }\n' "$(cd ../money && pwd)" > ingot.toml
```

```console
$ ingot run                         # resolves, writes ingot.lock, compiles, runs
compiled example.com/you/money 1.0.0 into the output cache
compiled app (1 source) in 0.05s
Money[cents=1999]

$ ingot why example.com/you/money   # which requirement chose this version
example.com/you/money 1.0.0 (54296f2)
selected by MVS: the highest version any requirement names

root
└── example.com/you/money 1.0.0  ingot.toml:6  <- decisive

$ (cd ../money && git commit -q --allow-empty -m "rewrite history" && git tag -f v1.0.0)
$ ingot lock --refresh              # someone moved the tag: Ingot refuses it
error: tag v1.0.0 of example.com/you/money moved: ingot.lock has commit 54296f2..., the repository now has efd14b6...
```

### 2. Add it to your build: nothing to install

The Gradle plugin and the Maven extension come from Maven Central with the Ingot core inside.
An `ingot.toml` next to them lists your git dependencies; on a real host the path is enough, read
as `https://github.com/your-org/your-lib.git` with your git credentials (`your-org/your-lib` is
a placeholder for a repository with an `ingot.toml` and a `v1.0.0` tag):

```toml
[package]
name = "billing"

[dependencies]
"github.com/your-org/your-lib" = "1.0.0"
```

```kotlin
// Gradle, settings.gradle.kts (mavenCentral() until the Plugin Portal lists the plugin)
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
plugins { id("br.com.febasi.ingot") version "0.9.1" }
// build.gradle.kts
dependencies { implementation(ingot("github.com/your-org/your-lib")) }
```

```xml
<!-- Maven, .mvn/extensions.xml; then a <dependency> on github.com.your-org:your-lib in pom.xml -->
<extensions><extension>
  <groupId>br.com.febasi.ingot</groupId><artifactId>ingot-maven-extension</artifactId><version>0.9.1</version>
</extension></extensions>
```

The first `./gradlew build` or `mvn verify` writes `ingot.lock`; commit it with `ingot.toml`, and
run CI with `-Pingot.locked=true` or `-Dingot.locked=true` so a build fails instead of changing it.
Every file, lane by lane: [first use](docs/first-use.md) ([Maven](docs/first-use.md#bridge-maven),
[Gradle](docs/first-use.md#hybrid-gradle), [no build tool](docs/first-use.md#standalone-no-build-tool)).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/first-use/first-use-dark.svg">
  <img src="docs/assets/first-use/first-use-light.svg" width="880" alt="First pour: write ingot.toml, then the Maven lane (mvn verify), the Gradle lane (./gradlew build) or the standalone lane (ingot build) writes ingot.lock; commit both. Described in docs/first-use.md.">
</picture>

### 3. Or let the CLI set it up

From the next release, `ingot init` detects Gradle, Maven or standalone and shows the setup as a
diff (`--yes` applies it); `ingot doctor` checks git, the JDK, the build tool and the lock
([first use](docs/first-use.md#with-the-cli-ingot-init-and-ingot-doctor)). In v0.10.0 `ingot init`
writes `ingot.toml` only. Gradle and Maven need no CLI ([do I need it?](docs/install.md#do-i-need-the-ingot-cli)).

## What you can do

- **Use private libraries without tokens.** git reads them with the SSH key, `gh auth` or
  credential helper you have; Ingot never reads, stores or prints a credential ([security](docs/security.md#what-ingot-guarantees)).
- **Ship a fix from your fork without republishing.** `provides = ["maven:group:artifact"]`
  replaces the published artifact everywhere in the graph ([forks](docs/manifest.md#forks-and-provides)).
- **Catch a moved tag.** Builds use the commit and content hash in `ingot.lock`, or fail; when
  Ingot asks the host (`ingot lock --refresh`, `ingot outdated`), a moved tag is an error, never
  an update ([what the lock proves, and what not](docs/security.md#what-ingot-guarantees)).
- **Build pull requests without the libraries' git credentials**, with `ingot vendor` or a
  trusted export. The limit: the exporting worker stays authenticated and pull request code can
  read the imported sources ([trusted export](docs/trusted-export.md), [vendoring](docs/vendor.md)).
- **Require signed tags.** A trust policy names the SSH or OpenPGP keys per package; the signer
  is recorded in the lock and a new signer needs explicit acceptance ([trust](docs/trust.md)).
- **Skip compiling with prebuilt jars**, used only when a signed tag you trust states the jar's
  SHA-256; anything else compiles from source ([prebuilt](docs/prebuilt.md)).
- **Explain any version** with `ingot why` and `ingot why-not` ([why](docs/why.md)).
- **Hand over an SBOM and a license report**: CycloneDX or SPDX from the lock, and
  `ingot licenses --policy` fails CI on a forbidden license ([SBOM](docs/sbom.md)).
- **Release with checked semver.** `ingot release` refuses a version that does not match the
  API change; `ingot api-diff` shows it ([releases](docs/release.md)).
- **Step into dependency sources in any IDE** through the bridges, `ingot ide sync` or `ingot lsp`;
  the [IntelliJ plugin](docs/intellij-plugin.md) (not on the Marketplace yet) draws the graph
  ([IDE integration](docs/ide-integration.md)).

Also: `ingot outdated` and `update` ([freshness](docs/freshness.md)), builds without Gradle or
Maven ([standalone](docs/standalone.md)), no network when the lock answers
([benchmarks](docs/benchmarks.md), [cache](docs/cache.md)). Windows: `ingot.exe` is built and
tested in CI for v1.0.0 ([ADR-0028](docs/adr/0028-windows-support.md)). All commands: [commands](docs/commands.md).

## Use cases

**An internal SDK shared across teams.** The platform team tags `v2.3.0` in its private
repository; each service adds `"github.com/acme/platform-sdk" = "2.3.0"` and git authenticates
with the access people and CI already have. No artifact repository, no deploy token.

**Fix a bug in an open-source library through a fork.** Add an `ingot.toml` with
`provides = ["maven:org.example:parser"]` to the fork, tag the fix and depend on the fork: every
request for the original artifact, transitive ones included, gets the fork until upstream ships.

**A monorepo of packages.** Each subdirectory with an `ingot.toml` is a package with its own
tags (`ledger/v0.3.0`); consumers add `path = "ledger"` to the requirement, and a `[workspace]`
builds the packages together ([subdirectories](docs/manifest.md#packages-in-subdirectories)).

**A supply-chain audit.** Require [signed tags](docs/trust.md), then produce the evidence from the
lock (what was built, from which commit, signed by whom, under which licenses) with `ingot lock --refresh`,
`ingot sbom --output sbom.cdx.json` and `ingot licenses --policy license-policy.toml`.

## Where Ingot fits

It fits Java libraries in git with the standard `src/main/java` layout, consumed from Gradle, Maven or
the standalone CLI, next to Maven Central artifacts (`maven:` coordinates go to your build tool
as they are). It needs adaptation, or is the wrong tool, when:

- **the library's build does work.** Ingot never runs a package's build, so code generation,
  Kotlin or Scala sources and unusual layouts need adapting ([build customization](docs/build-customization.md));
- **the libraries already live in a private Maven repository.** Keep them there, with Maven;
- **the repository may disappear.** A deleted repository cannot be fetched; vendor what is
  critical ([security model](docs/security.md#what-ingot-does-not-guarantee)).

Against JitPack, Gradle source dependencies and others: [comparison](docs/comparison.md).

## How it works

The repository path is the name, semver tags are the versions, and
[minimal version selection](docs/adr/0003-minimal-version-selection.md) picks the highest minimum
any manifest asks for, so the same manifest resolves the same way next year. `ingot.lock` stamps
each package with tag, commit and a SHA-256 of the source tree ([the hallmark](docs/lockfile.md#the-hallmark));
every integration reads [`ingot.model/1`](docs/model.md) ([architecture](docs/architecture.md)).

<p align="center"><img src="docs/assets/brand/hallmark-copper.svg" width="400" alt="Ingot hallmark: tag 1.4.2, commit a91f3c0, sha256 41d79b"></p>

## Roadmap

| Version | Theme | Status |
| :-- | :-- | :-- |
| v0.10.0 | Prebuilt jars bound to signed tags, IntelliJ plugin | Released |
| v1.0.0 | Stable contracts, public organization, Windows, guided setup (`ingot init`, `ingot doctor`) | Next |
| v1.1.0 | Agents and everyday fixes: `ingot mcp`, local patches | Planned |
| v1.2.0 | Organization scale: dependency index, verified binaries | Planned |

Issue by issue: [ROADMAP.md](ROADMAP.md). What changed: [CHANGELOG.md](CHANGELOG.md).

## Documentation and contributing

Every guide is in [docs/README.md](docs/README.md): start with [first use](docs/first-use.md),
[install](docs/install.md), the [manifest](docs/manifest.md) and the [lockfile](docs/lockfile.md); design
decisions are [ADRs](docs/adr/index.md); show that your library is an Ingot package with a [badge](docs/brand.md#badges).
To contribute you need JDK 25 and git; `./gradlew check` runs every test ([CONTRIBUTING.md](CONTRIBUTING.md)).
Bugs and ideas: [open an issue](https://github.com/romulofebasi/ingot/issues/new/choose). Questions:
[SUPPORT.md](SUPPORT.md). Vulnerabilities: [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE), copyright Febasi. Contributions are welcome under the
[Developer Certificate of Origin](CONTRIBUTING.md#developer-certificate-of-origin); how the
project is run is in [GOVERNANCE.md](GOVERNANCE.md). The Ingot name and marks are trademarks
of Febasi: use them freely to point at the project, as [TRADEMARKS.md](TRADEMARKS.md) describes.

---

<p align="center"><img src="docs/assets/brand/assay-stamp-copper.svg" width="120" alt="Ingot assay stamp: cast from git, pinned by tag, sealed by hash"><br>
<sub>Cast from git. Pinned by tag. Sealed by hash. A <a href="https://febasi.com.br/products/ingot">Febasi Labs</a> project.</sub></p>
