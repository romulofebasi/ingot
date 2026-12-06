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

### 1. Install the CLI

```sh
# macOS and Linux
curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | sh
# Windows x64, in PowerShell
irm https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.ps1 | iex
```

It installs the latest release, checked against its `SHA256SUMS`. Gradle and Maven builds can
skip the CLI ([setup by hand](docs/first-use.md#every-lane-starts-the-same)).

### 2. See it work (example)

> [!TIP]
> **This step is an example.** `hello-ingot` is a throwaway app and
> [touchstone](https://github.com/romulofebasi/ingot-touchstone) is Ingot's public demo
> package. Your own dependencies go in [step 3](#3-add-ingot-to-your-project).

```sh
mkdir -p hello-ingot/src/main/java/app && cd hello-ingot
cat > ingot.toml <<'EOF'
[package]
name = "hello-ingot"
main = "app.Main"

[dependencies]
"github.com/romulofebasi/ingot-touchstone" = "1.0.0"
EOF
echo 'package app; public class Main { public static void main(String[] a) { System.out.println(br.com.febasi.touchstone.Fineness.parse("18K")); } }' > src/main/java/app/Main.java
```

```console
$ ingot run      # fetches touchstone from GitHub, writes ingot.lock, compiles, runs
compiled github.com/romulofebasi/ingot-touchstone 1.0.0 into the output cache
compiled hello-ingot (1 source) in 0.06s
750 (18K)
$ ingot why github.com/romulofebasi/ingot-touchstone      # which line chose 1.0.0
...
└── github.com/romulofebasi/ingot-touchstone 1.0.0  ingot.toml:6  <- decisive
$ ingot outdated                                          # a newer release on GitHub
package                                   locked              compatible          latest
github.com/romulofebasi/ingot-touchstone  1.0.0 (2026-12-05)  1.1.0 (2026-12-05)  -
...
```

No account, token or registry: the repository path is the name, its tags are the versions, and
`ingot.lock` stamps the tag, the commit and a SHA-256 of the sources
([how it works](docs/architecture.md)).

<p align="center"><img src="docs/assets/brand/hallmark-copper.svg" width="400" alt="Ingot hallmark: tag 1.4.2, commit a91f3c0, sha256 41d79b"></p>

### 3. Add Ingot to your project

At the root of your build, `ingot init` detects Gradle, Maven or a standalone project and sets
Ingot up for it:

```sh
cd your-project
ingot init         # prints the changes as a diff, writes nothing
ingot init --yes   # applies them
```

Your dependencies go in the `[dependencies]` table of the new `ingot.toml`: a git repository
path and a version tagged there as `v1.0.0` ([package paths](docs/manifest.md#package-paths)).

```toml
[dependencies]
"github.com/<your-org>/<your-library>" = "1.0.0"   # replace with your library
```

Then use it and build ([every lane, file by file](docs/first-use.md)). The first build writes
`ingot.lock`: commit it with `ingot.toml`.

| Your build | Use the dependency | Build |
| :-- | :-- | :-- |
| Gradle | `implementation(ingot("github.com/<your-org>/<your-library>"))` in `build.gradle.kts` | `./gradlew build` |
| Maven | A `<dependency>` on `github.com.<your-org>:<your-library>:1.0.0` in `pom.xml` | `mvn verify` |
| Standalone ([more](docs/standalone.md)) | Nothing more | `ingot build` |

A library? `ingot init --library` adds a release workflow with the API diff gate, a locked CI job, a `TRUST.md` for consumers and the badge ([publishing a library](docs/release.md#publishing-a-library)).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/assets/first-use/first-use-dark.svg">
  <img src="docs/assets/first-use/first-use-light.svg" width="880" alt="First pour: write ingot.toml, then the Maven lane (mvn verify), the Gradle lane (./gradlew build) or the standalone lane (ingot build) writes ingot.lock; commit both. Described in docs/first-use.md.">
</picture>

## Everyday commands

| Command | What it does |
| :-- | :-- |
| `ingot why <path>` | The requirement, file and line that chose a version |
| `ingot outdated`, `ingot update <path>` | Newer releases and moved tags; raise a requirement |
| `ingot doctor` | Checks git, the JDK, the build tool and the lock, with fixes |
| `ingot sbom` | A CycloneDX or SPDX SBOM of `ingot.lock` |
| `ingot lock --locked` | In CI: fails if `ingot.lock` is stale (builds: `-Pingot.locked=true`, `-Dingot.locked=true`) |

Every command: [commands](docs/commands.md).

## What you can do

| Outcome | How | Guide |
| :-- | :-- | :-- |
| Use private libraries without tokens | git's own credentials; Ingot never handles your git credentials | [Security](docs/security.md#what-ingot-guarantees) |
| Ship a fix from your fork | `provides = ["maven:group:artifact"]` in the fork | [Forks](docs/manifest.md#forks-and-provides) |
| Catch a moved tag | The lock pins commit and content hash; a moved tag fails when the host is read (`ingot lock --refresh`, scheduled in CI) | [Lockfile](docs/lockfile.md#the-hallmark) |
| Build pull requests without the libraries' git credentials | `ingot vendor` or a trusted export; the exporting worker keeps the credential and PR code still reads the sources | [Trusted export](docs/trusted-export.md) |
| Accept only signed tags | A trust policy of SSH or OpenPGP keys | [Trust](docs/trust.md) |
| Skip compiling | Prebuilt jars vouched for by a signed tag | [Prebuilt](docs/prebuilt.md) |
| Ship an SBOM and a license gate | `ingot sbom`, `ingot licenses --policy` | [SBOM](docs/sbom.md) |
| Release with checked semver | `ingot release`, `ingot api-diff` | [Releases](docs/release.md) |
| Step into dependency sources | `ingot ide sync`, `ingot lsp`, the [IntelliJ plugin](docs/intellij-plugin.md) | [IDEs](docs/ide-integration.md) |

What each guarantee depends on, and what Ingot does not guarantee: [guarantees](docs/guarantees.md).

## Use cases

| Case | What you do | Key line |
| :-- | :-- | :-- |
| An internal SDK across teams | Tag the private repository; services depend on its path | `"github.com/acme/platform-sdk" = "2.3.0"` |
| A bug fix in an open-source library | Fork it, tag the fix: it replaces the artifact, transitively too | `provides = ["maven:org.example:parser"]` |
| A monorepo of packages | Each subdirectory is a package with prefixed tags | `git tag ledger/v0.3.0` ([how](docs/manifest.md#packages-in-subdirectories)) |
| A supply-chain audit | Require signed tags, export what was built and who signed it | `ingot sbom --output sbom.cdx.json` |

## Where Ingot fits

- Java libraries in git with the standard `src/main/java` layout, next to Maven Central artifacts.
- Ingot never runs a library's build: code generation, Kotlin or Scala sources and unusual
  layouts need adapting ([build customization](docs/build-customization.md)).
- A dependency runs no code while it is resolved; annotation processors run only when the root
  manifest allows them ([processors](docs/manifest.md#annotation-processors)).
- Libraries already in a private Maven repository stay there, with Maven.
- A deleted repository cannot be fetched: vendor what is critical ([limits](docs/security.md#what-ingot-does-not-guarantee),
  [comparison](docs/comparison.md)).

## Roadmap

| Version | Theme | Status |
| :-- | :-- | :-- |
| v0.11.1 | Windows CLI, `ingot init` and `ingot doctor`, prebuilt jars, IntelliJ plugin | Released |
| v0.12.0 | Windows across the Gradle plugin and the Maven extension, guarantees, a correct shared cache | In progress |
| v1.0.0 | Stable contracts: the bridges on Java 17 and Gradle 8.8, a compatibility corpus, pull request builds without library credentials | Next |
| v1.1.0 | `ingot mcp`, local patches, help and error codes, completions, `ingot init --library` | Planned |
| v1.2.0 | Dependency index, verified binaries, `ingot setup`, the CLI in pt-BR, zh-CN and ja-JP | Planned |

Issue by issue: [ROADMAP.md](ROADMAP.md); what changed: [CHANGELOG.md](CHANGELOG.md).

## Documentation and contributing

All guides: [docs/README.md](docs/README.md); design decisions: [ADRs](docs/adr/index.md);
a [badge](docs/brand.md#badges) for your package. Contributing needs JDK 25 and git
(`./gradlew check`, [CONTRIBUTING.md](CONTRIBUTING.md)). [Open an issue](https://github.com/romulofebasi/ingot/issues/new/choose),
ask in [SUPPORT.md](SUPPORT.md), report vulnerabilities through [SECURITY.md](SECURITY.md).

## Notes

- **Gradle Plugin Portal.** Until it lists the plugin, `settings.gradle.kts` needs `mavenCentral()`
  in `pluginManagement`, which `ingot init` adds ([details](docs/install.md#the-gradle-plugin)).
- **Versions.** CLI, plugin and extension share a version. `INGOT_VERSION=0.11.1` pins the script,
  also when the GitHub API rate-limits it ([other installs](docs/install.md#with-the-install-script)).
- **Windows.** `ingot.exe` for x64 from v0.11.1 ([ADR-0028](docs/adr/0028-windows-support.md)).
- **Offline demo.** A local repository, and Ingot refusing a moved tag: [try it locally](docs/first-use.md#try-it-locally).

## License

[Apache License 2.0](LICENSE), copyright Febasi. Contributions are welcome under the
[Developer Certificate of Origin](CONTRIBUTING.md#developer-certificate-of-origin); how the
project is run is in [GOVERNANCE.md](GOVERNANCE.md). The Ingot name and marks are trademarks
of Febasi: use them freely to point at the project, as [TRADEMARKS.md](TRADEMARKS.md) describes.

---

<p align="center"><img src="docs/assets/brand/assay-stamp-copper.svg" width="120" alt="Ingot assay stamp: cast from git, pinned by tag, sealed by hash"><br>
<sub>Cast from git. Pinned by tag. Sealed by hash. A <a href="https://febasi.com.br/products/ingot">Febasi Labs</a> project.</sub></p>
