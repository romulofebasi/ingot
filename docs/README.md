# Ingot documentation

Start with the [README](../README.md) for the five-minute tour. The guides below go deeper,
grouped by what you are doing.

## Get started

| Guide | For |
| :-- | :-- |
| [First use](first-use.md) | Adopting Ingot in an existing project: the Maven, Gradle and standalone lanes, file by file |
| [Install](install.md) | The native binary, the Gradle plugin, the Maven extension, checking signatures, building from source |
| [Commands](commands.md) | Every `ingot` command, the shared options and the environment variables |
| [Manifest reference](manifest.md) | Every key of `ingot.toml`, packages in repository subdirectories and workspaces |
| [Which libraries Ingot can build](eligibility.md) | The eligibility matrix (works, works with adaptation, not supported) and the corpus of real libraries behind it |

## Use it with your build

| Guide | For |
| :-- | :-- |
| [Gradle settings plugin](gradle-plugin.md) | Setup, `ingot(...)`, binary and source modes, locked mode, IDE check |
| [Maven core extension](maven-extension.md) | Setup, coordinates, locked mode, IDE check |
| [Standalone mode](standalone.md) | `ingot build`, `test`, `run` and `package` without Gradle or Maven |
| [Maven artifacts in standalone mode](maven-artifacts.md) | `ingot-maven-resolver`, mediation, `provides`, repositories, credentials, the `[[maven]]` lock section |
| [Build customization](build-customization.md) | Where scopes, exclusions, shading, ProGuard, signing and other build steps live in each mode |
| [IDE integration](ide-integration.md) | IntelliJ, Eclipse, VS Code and others: bridges, `ingot ide sync`, `ingot lsp` |
| [IntelliJ plugin](intellij-plugin.md) | The dependency graph tool window, lock notifications and Add Dependency from Git |

## Lock, verify and trust

| Guide | For |
| :-- | :-- |
| [Lockfile](lockfile.md) | The `ingot.lock` format, the hallmark and the verification rules |
| [Guarantees](guarantees.md) | One table per property: what Ingot guarantees, under which condition, and what it does not |
| [Security model](security.md) | What Ingot protects against, what it does not, and the git binary it runs |
| [Signed tags](trust.md) | The trust policy, recorded signers and signer changes |
| [Prebuilt binaries](prebuilt.md) | Jars published with signed release tags, used instead of compiling when your trust policy vouches for them |
| [Freshness](freshness.md) | `ingot outdated`, `ingot update` and update hints |
| [Why](why.md) | `ingot why` and `why-not`: the requirement chain behind each version |
| [SBOM and licenses](sbom.md) | `ingot sbom` (CycloneDX, SPDX), `ingot licenses` and license policies |
| [Releases and API diffs](release.md) | `ingot release`, `ingot api-diff`, the API model and the classification rules |

## CI and teams

| Guide | For |
| :-- | :-- |
| [CI recipes](ci.md) | First the choice for private libraries in pull requests, then locked builds, the moved-tag watch and update pull requests |
| [Cache directories](cache.md) | `ingot store export` and `import` for CI and team caches, with a GitHub Actions example |
| [Vendoring](vendor.md) | `ingot vendor`, builds without credentials |
| [Pull request builds](pr-builds.md) | Pull request builds without the libraries' git credentials: vendoring, trusted export or caches, the limits, and the end-to-end run |
| [Trusted export](trusted-export.md) | The worker, the import and the pre-merge export, with GitHub Actions workflows |
| [Bundles and `ingot.provenance`](bundle.md) | The bundle format and its verification |
| [The store](store.md) | The content-addressed store, link modes and `ingot store prune` |

## How it works

| Guide | For |
| :-- | :-- |
| [Architecture](architecture.md) | Components, resolution, caches, trust boundaries |
| [`ingot.model/1`](model.md) | The contract every integration consumes |
| [Native image](native-image.md) | Building the native CLI and its reachability metadata |
| [Benchmarks](benchmarks.md) | Method, budgets, results and the comparison with Maven and Gradle |
| [Comparison with existing tools](comparison.md) | Maven, Gradle source dependencies, JitPack, Bazel, Go modules, SwiftPM, Cargo and others |
| [Architecture decision records](adr/index.md) | Every design decision, with its context and status |

## Project

| Document | For |
| :-- | :-- |
| [Roadmap](../ROADMAP.md) | Releases, issue by issue; [ideas and reasoning](roadmap-ideas.md) behind the later ones |
| [Changelog](../CHANGELOG.md) | What changed in each release |
| [Contributing](../CONTRIBUTING.md) | Setup, workflow, tests, DCO and using a local build |
| [Releasing](../RELEASING.md) | How a release is cut, published and verified |
| [Brand and badges](brand.md) | The marks, colors and the badges for your repository |
| [Governance](../GOVERNANCE.md), [Support](../SUPPORT.md), [Security policy](../SECURITY.md) | How the project is run, where to ask, how to report a vulnerability |
