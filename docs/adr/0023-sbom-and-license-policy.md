# ADR 0023: SBOM and license policy from the lock

## Status

Proposed

## Date

2026-11-30

## Context

Regulation (the EU Cyber Resilience Act) and procurement increasingly require software bills of materials. The lock already records commit and content hash for git packages and SHA-256 for Maven artifacts (ADR-0018).

## Decision

1. `ingot sbom` writes CycloneDX and SPDX documents from ingot.lock: git packages with purls carrying commit, content hash and, once ADR-0022 lands, signer; Maven artifacts with their coordinates and hashes.
2. `ingot licenses` reports licenses from manifests (SPDX expressions) and POMs, flagging unknown ones.
3. A declarative policy file (allow and deny lists, exceptions per package with a reason) makes `ingot licenses --policy` fail in CI on a violation.
4. Generated documents are validated against the official schemas in tests.

## Consequences

### Positive

- SBOMs come from the same record that secures the build, not from a separate scan.

### Negative

- License data is only as good as manifests and POMs; unknowns need people.

### Risks

- Schema drift in CycloneDX and SPDX. Mitigation: pin schema versions and test against them.

## Alternatives Considered

- Leave SBOMs to external scanners: they rebuild what the lock already knows, less precisely.

## References

- Tracking: [ING-49](https://github.com/romulofebasi/ingot/issues/94)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
