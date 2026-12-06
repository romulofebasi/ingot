# Roadmap

> Forward-looking plan by version. Each GitHub milestone is a version with a
> theme; each issue carries an `ING-<n>` task id and links its scoping ADR.

Last updated: 2026-12-06

## Versions

| Version | Theme | Status |
| :-- | :-- | :-- |
| **v0.1.0** | Baseline | Tagged |
| **v0.2.0** | Core resolution | Tagged |
| **v0.3.0** | Gradle bridge and performance | Shipped in v0.5.0 |
| **v0.4.0** | IDE experience | Shipped in v0.5.0 |
| **v0.5.0** | Maven bridge, vendoring and trusted export | Tagged |
| **v0.6.0** | Private libraries in CI and freshness | Tagged |
| **v0.7.0** | Standalone build and native distribution | Tagged (GitHub only; Maven Central and the Plugin Portal on going public) |
| **v0.8.0** | Explain and account: `ingot why`, SBOM and licenses | Tagged (GitHub only) |
| **v0.9.0** | Supply chain trust: signed tags, trust policy, verified semver | Tagged (GitHub only) |
| **v0.10.0** | Prebuilt jars, the IntelliJ plugin, signature binding, git URL safety | Tagged (Maven Central) |
| **v0.11.x** | Windows CLI, `ingot init` and `ingot doctor`, credential-safe git URLs | Tagged (Maven Central; the Plugin Portal is reviewing the plugin) |
| **v0.12.0** | Windows across the bridges, a read-only store on Windows, guarantees, a public reference package, a correct shared cache | In progress (most of it on `main`) |
| **v1.0.0** | Stable contracts: the bridges on Java 17 and Gradle 8.8, a compatibility corpus, pull request builds without library credentials | Next |
| **v1.1.0** | Agents and everyday fixes: `ingot mcp`, local patches, help, error codes, completions, a library publishing kit | Planned |
| **v1.2.0** | Organization scale: dependency index, verified binaries; `ingot setup`; the CLI in pt-BR, then zh-CN and ja-JP | Planned |

The v0.3.0, v0.4.0 and v0.5.0 milestones were developed together on `main`, so they ship
as one release, v0.5.0, rather than as three tags whose contents would not match their
themes. Their milestones close with that tag.

---

### v0.2.0 - Core resolution

The engine every integration shares: parse manifests, resolve with MVS over git,
lock with integrity and describe the result as `ingot.model/1`.

- `ING-1` Adopt febasi-standards with a Gradle gate.
- `ING-2` Manifest format and parser.
- `ING-3` Semantic versions and minimal version selection.
- `ING-4` Git source: tags, mirror cache, manifests at a revision.
- `ING-5` Lockfile with commit and content hash.
- `ING-6` CLI: init, resolve, lock, fetch, tree, model.
- `ING-7` `ingot.model/1` integration contract.

### v0.3.0 - Gradle bridge and performance (shipped in v0.5.0)

The adoption wedge: one plugin line in `settings.gradle.kts`, and the measurements and
architecture that back the speed claims ([ADR-0011](docs/adr/0011-performance-budgets-and-benchmarking.md)).

- `ING-8` Gradle settings plugin.
- `ING-9` Maven passthrough and `provides` unification.
- `ING-22` Visual identity and badges.
- `ING-23` ADRs for usage modes, language, performance, store, modules and manifests.
- `ING-24` Benchmark harness.
- `ING-25` Comparison suite with Maven and Gradle, including setup cost.
- `ING-26` Continuous benchmarks and the pull request regression gate.
- `ING-27` Lock fast path.
- `ING-28` Parallel resolution and fetch.
- `ING-29` Minimal fetch.
- `ING-30` Verify once.
- `ING-31` Global content-addressed store.
- `ING-32` Gradle binary mode and machine-wide compile cache.
- `ING-36` Labs page and hosted badges.
- `ING-37` Public issue forms and community health files.

### v0.4.0 - IDE experience (shipped in v0.5.0)

- `ING-10` JSON Schema for `ingot.toml`.
- `ING-11` `ingot ide sync` for jdt.ls and IntelliJ.
- `ING-12` `ingot lsp`.

### v0.5.0 - Maven bridge, vendoring and trusted export

- `ING-13` Maven core extension.
- `ING-14` `ingot vendor` with provenance.
- `ING-15` Trusted export for credentialless pull-request CI.
- `ING-39` Hard links by default on Linux file systems.
- `ING-40` Skip host reads for packages the lock already settles.

### v0.6.0 - Private libraries in CI and freshness

febasi-standards ADR-0004 as commands, and update information without slower builds.

- `ING-33` Shared cache transport for CI and teams.
- `ING-38` Verification on FAT volumes with AppleDouble files.
- `ING-41` Freshness watch: `ingot outdated`, update hints, moved-tag watch and update pull requests.

### v0.7.0 - Standalone build and native distribution

- `ING-16` `ingot build`, `test`, `run`.
- `ING-17` Native image and installer.
- `ING-34` Maven Central artifacts in standalone mode.
- `ING-35` Implementation language review against the budgets.
- `ING-42` Dependency kinds: compile-only, runtime-only and optional.
- `ING-21` Subdirectory packages and workspaces.
- `ING-43` Annotation processors by explicit opt-in.
- `ING-44` Build customization across bridge and standalone modes.
- `ING-46` Publication to Maven Central and the Gradle Plugin Portal.

### v0.8.0 - Explain and account

Answers people and auditors ask every week, from the record the lock already keeps
(ideas and reasoning: [docs/roadmap-ideas.md](docs/roadmap-ideas.md)).

- `ING-48` `ingot why` and `why-not`.
- `ING-49` SBOM (CycloneDX, SPDX) and license policy ([ADR-0023](docs/adr/0023-sbom-and-license-policy.md)).
- `ING-56` Cold resolution: fewer git processes, pipelined levels, per-host job defaults.
- `ING-57` Avoid the macOS git shim.
- `ING-47` Schema validator migration and the gradle/actions v6 decision.

### v0.9.0 - Supply chain trust

From "the same code" to "code from the people you trust, with the compatibility it claims".

- `ING-50` Signed tags and a trust policy ([ADR-0022](docs/adr/0022-signed-tags-and-trust-policy.md)).
- `ING-51` `ingot release`: verified semantic versioning ([ADR-0021](docs/adr/0021-verified-semantic-versioning.md)).
- `ING-59` A README for people who use Ingot, with install, commands and index guides.

### v0.10.0 - Prebuilt jars and the IntelliJ plugin

- `ING-19` Prebuilt binary release assets bound to signed tags ([ADR-0027](docs/adr/0027-prebuilt-binaries-bound-to-signed-tags.md)).
- `ING-20` IntelliJ plugin ([guide](docs/intellij-plugin.md)).
- `ING-60` Bind tag signatures to the package ([ADR-0022](docs/adr/0022-signed-tags-and-trust-policy.md)).
- `ING-71` Refuse git URLs that git can read as options or unsafe transports ([GHSA-j27x-56gq-rvvw](https://github.com/romulofebasi/ingot/security/advisories/GHSA-j27x-56gq-rvvw)).
- `ING-61`, `ING-70` A visual first-use guide; nothing to install for Gradle and Maven.
- `ING-46` The bridges published to Maven Central.

### v0.11.x - Windows CLI and guided setup

- `ING-66` Windows CLI distribution: `ingot.exe`, `install.ps1` and Scoop ([ADR-0028](docs/adr/0028-windows-support.md)).
- `ING-67` `ingot init` detects Gradle, Maven or standalone and configures the project ([ADR-0029](docs/adr/0029-guided-adoption.md)).
- `ING-68` `ingot doctor`: check the machine and the project ([ADR-0029](docs/adr/0029-guided-adoption.md)).
- `ING-72`, `ING-73` Credentials refused in git URLs and redacted in diagnostics; encoded ssh hosts refused.
- `ING-75` `Automatic-Module-Name` from `[package] module`.
- `ING-80` A deterministic tag-verifier timeout test.
- `ING-84` (part 1) The Plugin Portal first, Central confirmed off the critical path.
- `ING-85` A shorter README with a runnable quick start.

### v0.12.0 - Windows everywhere, honest guarantees, a correct shared cache

On `main` unless marked otherwise.

- `ING-65` Windows CI and core fixes for the Gradle plugin and the Maven extension ([ADR-0028](docs/adr/0028-windows-support.md)).
- `ING-88` Store entries, tree files and outputs read-only on Windows ([ADR-0028](docs/adr/0028-windows-support.md)).
- `ING-86` touchstone, a public reference package, and a weekly check of the public path ([ADR-0030](docs/adr/0030-public-reference-package.md)).
- `ING-77` Guarantees and non-guarantees, with their conditions ([guarantees](docs/guarantees.md)).
- `ING-81` README and site wording aligned with the published state; a linear quick start.
- `ING-18` Public since 2026-12-04 under `romulofebasi/ingot`; the organization move is deferred.
- `ING-74` Shared compiled outputs keyed by the effective class path (in review).
- `ING-84` (part 2) Staging in parallel with the native builds (in review).

### v1.0.0 - Stable contracts

- `ING-98` to `ING-103` The bridges on Java 17 and Gradle 8.8; default package release 17 ([ADR-0031](docs/adr/0031-bridge-runtime-baseline.md)).
- `ING-78` Eligibility matrix and a compatibility corpus of real libraries.
- `ING-82` Pre-merge bundles for pull requests that change `ingot.lock`.
- `ING-83` A guide and an end-to-end run for pull request builds without library credentials.
- `ING-87` The Windows tests as a required check.
- `ING-89`, `ING-104` Windows follow-ups: copies of read-only outputs, the tag-verifier test.

### v1.1.0 - Agents and everyday fixes

- `ING-52` `ingot mcp`: dependency context for agents, with Soma and Synapse ([ADR-0024](docs/adr/0024-dependency-context-for-agents.md)).
- `ING-53` `ingot patch`: fix a dependency without a fork ([ADR-0025](docs/adr/0025-local-patches.md)).
- `ING-69` Migrate JitPack and Gradle source dependencies ([ADR-0029](docs/adr/0029-guided-adoption.md)).
- `ING-90` Help per command, topics and did-you-mean ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-97` Shell completions from the command table ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-92` A library publishing kit, `ingot init --library` ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-93` Stable error codes in English and `docs/errors.md` ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).

### v1.2.0 - Organization scale

- `ING-54` Organization dependency index, shown in Eved ([ADR-0026](docs/adr/0026-organization-dependency-index.md)).
- `ING-55` Verify published binaries against locked sources ([ADR-0022](docs/adr/0022-signed-tags-and-trust-policy.md)).
- `ING-95` Localisation loader, pt-BR for help, usage errors and the top 50 errors ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-91` `ingot setup` and a first-run hint ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-96` The remaining messages, area by area, with pt-BR ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
- `ING-94` zh-CN and ja-JP after native-speaker review ([ADR-0033](docs/adr/0033-localised-guided-cli.md)).
