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
| [ADR-0008](./0008-private-libraries-vendor-and-export.md) | Private libraries in CI: vendor or trusted export | Proposed | 2026-11-29 |

## Conventions

- File name: `NNNN-short-title.md` (be consistent with the repo's digit padding).
- Template: [`0000-template.md`](./0000-template.md).
- Issues cite the ADR that scopes them; ADRs link the tracking issue (ING-N).
