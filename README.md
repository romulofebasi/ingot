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
> Pre-release. Latest release: [v0.11.1](https://github.com/romulofebasi/ingot/releases/tag/v0.11.1) (CLI for macOS, Linux and Windows x64).
> The Gradle plugin and the Maven extension are on Maven Central at 0.11.1; the Gradle Plugin Portal has not listed the plugin yet.

## Quick start

<details>
<summary><b>See it in two minutes</b>: tag a library in a local repository, run an app that uses it, then watch Ingot refuse a moved tag.</summary>

```console
$ curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | sh
$ ingot run                          # in the demo app: resolves, locks, compiles, runs
Money[cents=1999]
$ ingot why example.com/you/money    # the requirement that chose 1.0.0, file and line
$ ingot lock --refresh               # after someone moved the v1.0.0 tag
error: tag v1.0.0 of example.com/you/money moved: ingot.lock has commit 54296f2..., the repository now has efd14b6...
```

The script that creates the library and the app: [try it locally](docs/first-use.md#try-it-locally).
Other ways to install the CLI: [install](docs/install.md).
</details>

**In your build, with nothing to install.** List git dependencies in `ingot.toml` (here
[touchstone](https://github.com/romulofebasi/ingot-touchstone), Ingot's public reference
package, so the lines run as written), then add the plugin or the extension from Maven Central:

```toml
[dependencies]
"github.com/romulofebasi/ingot-touchstone" = "1.0.0"
```

```kotlin
// Gradle, settings.gradle.kts: mavenCentral() until the Plugin Portal lists the plugin
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
plugins { id("br.com.febasi.ingot") version "0.11.1" }
// build.gradle.kts
dependencies { implementation(ingot("github.com/romulofebasi/ingot-touchstone")) }
```

```xml
<!-- Maven, .mvn/extensions.xml; then a <dependency> on github.com.romulofebasi:ingot-touchstone in pom.xml -->
<extensions><extension>
  <groupId>br.com.febasi.ingot</groupId><artifactId>ingot-maven-extension</artifactId><version>0.11.1</version>
</extension></extensions>
```

The first `./gradlew build` or `mvn verify` writes `ingot.lock`: commit it, and pass
`-Pingot.locked=true` or `-Dingot.locked=true` in CI. Every lane, file by file:
[first use](docs/first-use.md). With the CLI, `ingot init` writes this setup as a diff
you apply with `--yes`, and `ingot doctor` checks the machine
([guided setup](docs/first-use.md#with-the-cli-ingot-init-and-ingot-doctor)).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/first-use/first-use-dark.svg">
  <img src="docs/assets/first-use/first-use-light.svg" width="880" alt="First pour: write ingot.toml, then the Maven lane (mvn verify), the Gradle lane (./gradlew build) or the standalone lane (ingot build) writes ingot.lock; commit both. Described in docs/first-use.md.">
</picture>

## What you can do

| Outcome | How | Guide |
| :-- | :-- | :-- |
| Use private libraries without tokens | git's SSH key, `gh auth` or credential helper; Ingot never handles credentials | [Security](docs/security.md#what-ingot-guarantees) |
| Ship a fix from your fork, no republishing | `provides = ["maven:group:artifact"]` in the fork | [Forks](docs/manifest.md#forks-and-provides) |
| Catch a moved tag | The lock pins commit and content hash; `ingot lock --refresh` | [Lockfile](docs/lockfile.md#the-hallmark) |
| Build pull requests without the libraries' git credentials | `ingot vendor` or a trusted export; the exporting worker keeps the credential and PR code can read the sources | [Trusted export](docs/trusted-export.md) |
| Accept only signed tags | A trust policy of SSH or OpenPGP keys; the signer is locked | [Trust](docs/trust.md) |
| Skip compiling | Prebuilt jars that a trusted signed tag vouches for | [Prebuilt](docs/prebuilt.md) |
| Explain any version | `ingot why`, `ingot why-not` | [Why](docs/why.md) |
| Ship an SBOM and a license gate | `ingot sbom`, `ingot licenses --policy` | [SBOM](docs/sbom.md) |
| Release with checked semver | `ingot release`, `ingot api-diff` | [Releases](docs/release.md) |
| Stay current | `ingot outdated`, `ingot update` | [Freshness](docs/freshness.md) |
| Step into dependency sources | Bridges, `ingot ide sync`, `ingot lsp`, the [IntelliJ plugin](docs/intellij-plugin.md) | [IDEs](docs/ide-integration.md) |
| Build without Gradle or Maven | `ingot build`, `test`, `run`, `package` | [Standalone](docs/standalone.md) |

Windows x64: `ingot.exe` from v0.11.1, with `install.ps1` ([install](docs/install.md); [ADR-0028](docs/adr/0028-windows-support.md)).
Every command: [commands](docs/commands.md).

## Use cases

| Case | What you do | Key line |
| :-- | :-- | :-- |
| An internal SDK across teams | Tag the private repository; services depend on its path, and git authenticates them | `"github.com/acme/platform-sdk" = "2.3.0"` |
| A bug fix in an open-source library | Fork it, tag the fix, depend on the fork: it replaces the artifact, transitively too | `provides = ["maven:org.example:parser"]` |
| A monorepo of packages | Each subdirectory is a package with its own prefixed tags | `git tag ledger/v0.3.0` ([how](docs/manifest.md#packages-in-subdirectories)) |
| A supply-chain audit | Require signed tags, then export what was built, from which commit, signed by whom | `ingot sbom --output sbom.cdx.json` |

## Where Ingot fits

- Java libraries in git with the standard `src/main/java` layout, next to Maven Central artifacts.
- Ingot never runs a library's build: code generation, Kotlin or Scala sources and unusual
  layouts need adapting ([build customization](docs/build-customization.md)).
- Libraries already in a private Maven repository stay there, with Maven.
- A deleted repository cannot be fetched: vendor what is critical ([limits](docs/security.md#what-ingot-does-not-guarantee),
  [comparison](docs/comparison.md)).

## How it works

The repository path is the name, semver tags are the versions, and
[minimal version selection](docs/adr/0003-minimal-version-selection.md) resolves the same
manifest the same way next year. `ingot.lock` stamps each package with tag, commit and a
SHA-256 of its source tree; every integration reads [`ingot.model/1`](docs/model.md)
([architecture](docs/architecture.md)).

<p align="center"><img src="docs/assets/brand/hallmark-copper.svg" width="400" alt="Ingot hallmark: tag 1.4.2, commit a91f3c0, sha256 41d79b"></p>

## Roadmap

| Version | Theme | Status |
| :-- | :-- | :-- |
| v0.11.1 | Prebuilt jars bound to signed tags, IntelliJ plugin, `ingot init` and `ingot doctor`, Windows CLI | Released |
| v1.0.0 | Stable contracts, Windows bridges, compatibility corpus, guarantees | Next |
| v1.1.0 | Agents and everyday fixes: `ingot mcp`, local patches | Planned |
| v1.2.0 | Organization scale: dependency index, verified binaries | Planned |

Issue by issue: [ROADMAP.md](ROADMAP.md). What changed: [CHANGELOG.md](CHANGELOG.md).

## Documentation and contributing

All guides: [docs/README.md](docs/README.md); design decisions: [ADRs](docs/adr/index.md);
a [badge](docs/brand.md#badges) for your package. Contributing needs JDK 25 and git
(`./gradlew check`, [CONTRIBUTING.md](CONTRIBUTING.md)). [Open an issue](https://github.com/romulofebasi/ingot/issues/new/choose),
ask in [SUPPORT.md](SUPPORT.md), report vulnerabilities through [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE), copyright Febasi. Contributions are welcome under the
[Developer Certificate of Origin](CONTRIBUTING.md#developer-certificate-of-origin); how the
project is run is in [GOVERNANCE.md](GOVERNANCE.md). The Ingot name and marks are trademarks
of Febasi: use them freely to point at the project, as [TRADEMARKS.md](TRADEMARKS.md) describes.

---

<p align="center"><img src="docs/assets/brand/assay-stamp-copper.svg" width="120" alt="Ingot assay stamp: cast from git, pinned by tag, sealed by hash"><br>
<sub>Cast from git. Pinned by tag. Sealed by hash. A <a href="https://febasi.com.br/products/ingot">Febasi Labs</a> project.</sub></p>
