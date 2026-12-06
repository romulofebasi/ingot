# Architecture Decision Records

> Why decisions were made, so we can onboard, revisit, and avoid re-litigating.

| Status | Meaning |
| :-- | :-- |
| Proposed | Under discussion |
| Accepted | Active |
| Deprecated | No longer applies |
| Superseded | Replaced by a newer ADR (linked) |

## Decision log

| ID | Title | Status | Date |
| :-- | :-- | :-- | :-- |
| [ADR-0001](./0001-dependency-layer-bridge-first.md) | Ingot is a dependency layer, delivered through Gradle and Maven first | Accepted | 2026-11-29 |
| [ADR-0002](./0002-package-identity-and-versions.md) | Package identity is the repository path, versions are semver tags | Accepted | 2026-11-29 |
| [ADR-0003](./0003-minimal-version-selection.md) | Resolve with minimal version selection | Accepted | 2026-11-29 |
| [ADR-0004](./0004-lockfile-as-integrity-record.md) | The lockfile is an integrity record | Accepted | 2026-11-29 |
| [ADR-0005](./0005-jdk-only-core-and-system-git.md) | The core depends only on the JDK and drives the system git | Accepted | 2026-11-29 |
| [ADR-0006](./0006-ingot-model-integration-contract.md) | ingot.model/1 is the single integration contract | Accepted | 2026-11-29 |
| [ADR-0007](./0007-own-build-toolchain-and-namespace.md) | Ingot is built with Gradle on Java 25 under br.com.febasi.ingot | Accepted | 2026-11-29 |
| [ADR-0008](./0008-private-libraries-vendor-and-export.md) | Private libraries in CI: vendor or trusted export | Accepted | 2026-11-29 |
| [ADR-0009](./0009-usage-modes.md) | Three usage modes: bridge, hybrid and standalone | Accepted | 2026-11-29 |
| [ADR-0010](./0010-implementation-language.md) | Java with native image now; review Rust against the budgets at v0.7.0 | Accepted | 2026-11-29 |
| [ADR-0011](./0011-performance-budgets-and-benchmarking.md) | Performance budgets and continuous benchmarking | Accepted | 2026-11-29 |
| [ADR-0012](./0012-global-content-addressed-store.md) | A global content-addressed store, uncompressed locally | Accepted | 2026-11-29 |
| [ADR-0013](./0013-module-boundaries.md) | Split modules when a second consumer needs the boundary | Accepted | 2026-11-29 |
| [ADR-0014](./0014-toml-manifests.md) | Manifests are TOML; manifests are never executable | Accepted | 2026-11-29 |
| [ADR-0015](./0015-freshness-without-phoning-home.md) | Freshness without phoning home: outdated, update hints and drift watch | Accepted | 2026-11-30 |
| [ADR-0016](./0016-subdirectory-packages-and-workspaces.md) | Packages in repository subdirectories and workspaces | Accepted | 2026-11-30 |
| [ADR-0017](./0017-dependency-kinds.md) | Dependency kinds: compile-only, runtime-only and optional | Accepted | 2026-11-30 |
| [ADR-0018](./0018-maven-artifacts-in-standalone-mode.md) | Maven artifacts in standalone mode: Maven Resolver in its own module, pinned by SHA-256 | Accepted | 2026-11-30 |
| [ADR-0019](./0019-license-ownership-and-open-source-governance.md) | Apache 2.0, owned by Febasi, with DCO contributions and a trademark policy | Accepted | 2026-11-30 |
| [ADR-0020](./0020-annotation-processors.md) | Annotation processors: declared by packages, allowed by the consumer, pinned in the lock | Accepted | 2026-11-30 |
| [ADR-0021](./0021-verified-semantic-versioning.md) | Verified semantic versioning at release | Accepted | 2026-11-30 |
| [ADR-0022](./0022-signed-tags-and-trust-policy.md) | Signed tags, a trust policy and verified binaries | Accepted (signed tags; verified binaries proposed) | 2026-12-04 |
| [ADR-0023](./0023-sbom-and-license-policy.md) | SBOM and license policy from the lock | Accepted | 2026-11-30 |
| [ADR-0024](./0024-dependency-context-for-agents.md) | Dependency context for agents through MCP | Proposed | 2026-11-30 |
| [ADR-0025](./0025-local-patches.md) | Local patches of dependencies | Proposed | 2026-11-30 |
| [ADR-0026](./0026-organization-dependency-index.md) | An organization dependency index, shown in Eved | Proposed | 2026-11-30 |
| [ADR-0027](./0027-prebuilt-binaries-bound-to-signed-tags.md) | Prebuilt binaries, bound to signed tags | Accepted | 2026-12-04 |
| [ADR-0028](./0028-windows-support.md) | Windows support: tested bridges first, then a native CLI | Accepted, amended by ING-88 | 2026-12-04 |
| [ADR-0029](./0029-guided-adoption.md) | Guided adoption with `ingot init` and `ingot doctor` | Proposed | 2026-12-04 |
| [ADR-0030](./0030-public-reference-package.md) | A public reference package proves the public path | Accepted | 2026-12-05 |
| [ADR-0031](./0031-bridge-runtime-baseline.md) | The bridges run on Java 17; the CLI and the toolchain stay on 25 | Accepted | 2026-12-05 |
| [ADR-0032](./0032-outputs-keyed-by-the-effective-class-path.md) | Compiled outputs keyed by the effective class path | Accepted | 2026-12-05 |
| [ADR-0033](./0033-localised-guided-cli.md) | A localised, guided CLI | Accepted | 2026-12-05 |
| [ADR-0034](./0034-pre-merge-export.md) | Pre-merge export of a pull request's lock, under an export policy and a maintainer gate | Accepted | 2026-12-06 |
| [ADR-0035](./0035-consumer-side-overlays.md) | Consumer-side overlays for libraries without `ingot.toml` | Proposed | 2026-12-06 |


## Conventions

- File name: `NNNN-short-title.md` (be consistent with the repo's digit padding).
- Template: [`0000-template.md`](./0000-template.md).
- Issues cite the ADR that scopes them; ADRs link the tracking issue (ING-N).
