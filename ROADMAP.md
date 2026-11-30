# Roadmap

> Forward-looking plan by version. Each GitHub milestone is a version with a
> theme; each issue carries an `ING-<n>` task id and links its scoping ADR.

Last updated: 2026-11-30

## Versions

| Version | Theme | Status |
| :-- | :-- | :-- |
| **v0.1.0** | Baseline | Tagged |
| **v0.2.0** | Core resolution | Tagged |
| **v0.3.0** | Gradle bridge and performance | Shipped in v0.5.0 |
| **v0.4.0** | IDE experience | Shipped in v0.5.0 |
| **v0.5.0** | Maven bridge, vendoring and trusted export | Tagged |
| **v0.6.0** | Private libraries in CI and freshness | In progress |
| **v0.7.0** | Standalone build and native distribution | In progress |
| **v1.0.0** | Stable contracts and public organization | Planned |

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

### v1.0.0 - Stable contracts and public organization

- `ING-18` License, organization and namespace.
- `ING-19` Prebuilt binary release assets.
- `ING-20` IntelliJ plugin.
- `ING-21` Subdirectory packages and workspaces.
