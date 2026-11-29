# Roadmap

> Forward-looking plan by version. Each GitHub milestone is a version with a
> theme; each issue carries an `ING-<n>` task id and links its scoping ADR.

Last updated: 2026-11-29

## Versions

| Version | Theme | Status |
| :-- | :-- | :-- |
| **v0.1.0** | Baseline | Tagged |
| **v0.2.0** | Core resolution | In progress |
| **v0.3.0** | Gradle bridge | Planned |
| **v0.4.0** | IDE experience | Planned |
| **v0.5.0** | Maven bridge | Planned |
| **v0.6.0** | Private libraries in CI | Planned |
| **v0.7.0** | Standalone build and native distribution | Planned |
| **v1.0.0** | Stable contracts and public organization | Planned |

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

### v0.3.0 - Gradle bridge

The adoption wedge: one plugin line in `settings.gradle.kts`, and git dependencies
become source modules in every IDE.

- `ING-8` Gradle settings plugin.
- `ING-9` Maven passthrough and `provides` unification.

### v0.4.0 - IDE experience

- `ING-10` JSON Schema for `ingot.toml`.
- `ING-11` `ingot ide sync` for jdt.ls and IntelliJ.
- `ING-12` `ingot lsp`.

### v0.5.0 - Maven bridge

- `ING-13` Maven core extension.

### v0.6.0 - Private libraries in CI

febasi-standards ADR-0004 as commands.

- `ING-14` `ingot vendor` with provenance.
- `ING-15` Trusted export for credentialless CI.

### v0.7.0 - Standalone build and native distribution

- `ING-16` `ingot build`, `test`, `run`.
- `ING-17` Native image and installer.

### v1.0.0 - Stable contracts and public organization

- `ING-18` License, organization and namespace.
- `ING-19` Prebuilt binary release assets.
- `ING-20` IntelliJ plugin.
- `ING-21` Subdirectory packages and workspaces.
