# ADR 0023: SBOM and license policy from the lock

## Status

Accepted (2026-12-02, ING-49), with the adjustments below.

## Date

2026-11-30

## Context

Regulation (the EU Cyber Resilience Act) and procurement increasingly require software bills of materials. The lock already records commit and content hash for git packages and SHA-256 for Maven artifacts (ADR-0018).

## Decision

1. `ingot sbom` writes CycloneDX and SPDX documents from ingot.lock: git packages with purls carrying commit, content hash and, once ADR-0022 lands, signer; Maven artifacts with their coordinates and hashes.
2. `ingot licenses` reports licenses from manifests (SPDX expressions) and POMs, flagging unknown ones.
3. A declarative policy file (allow and deny lists, exceptions per package with a reason) makes `ingot licenses --policy` fail in CI on a violation.
4. Generated documents are validated against the official schemas in tests.

### Adjustments (2026-12-02, ING-49)

The implementation ([docs/sbom.md](../sbom.md)) settles what the decision left open:

5. Formats: CycloneDX 1.6 JSON (ECMA-424, the version most consumers read; 1.7 exists) and
   SPDX 2.3 JSON (SPDX 3.0 is JSON-LD with little tool support yet). The schemas are pinned in
   the tests (CycloneDX 1.6.2 release, SPDX spec v2.3).
6. Package URLs: `pkg:github` for github.com, `pkg:generic` with a `vcs_url` naming source and
   commit for other hosts, the repository subdirectory as the purl subpath, `pkg:maven` for
   Maven artifacts. Git packages carry their content hash as a SHA-256 hash and their commit as a
   property; the ADR-0022 signer will be one more property.
7. Dependency kinds (ADR-0017) become CycloneDX scopes from the root's class paths and SPDX
   relationship types; processor jars (ADR-0020) are build-time components (`excluded`,
   `BUILD_TOOL_OF`).
8. Bridge and hybrid modes: `maven:` coordinates the lock does not pin are listed as declared,
   with their declared version and no hash. Their transitive graph belongs to the build tool's
   own SBOM.
9. Output is reproducible: sorted, with UUIDs derived from the content and the time from
   `--timestamp` or `SOURCE_DATE_EPOCH` (the lock records no time).
10. Nothing is downloaded: licenses come from manifests at their locked commits (verified by the
    lock) and from POMs already in local caches (information, not verified). `--refresh` reads
    the git hosts but does not fetch POMs, because the native CLI does not include
    ingot-maven-resolver.
11. The policy also takes `unknown = "deny" | "allow"` (deny by default) and `skip-scopes`.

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
