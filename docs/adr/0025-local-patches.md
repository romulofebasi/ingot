# ADR 0025: Local patches of dependencies

## Status

Proposed

## Date

2026-11-30

## Context

Fixing a bug in a dependency today means a fork, new coordinates (or `provides`) and a release. pnpm patch and Cargo's [patch] show a lighter path that keeps the original package.

## Decision

1. `ingot patch <path>` opens an editable copy of the locked tree; committing it writes `patches/<path>@<version>.patch` in the repository.
2. Patches are data, never scripts (ADR-0014). The patched tree's content hash and the patch's hash are recorded in the lock.
3. A patch that no longer applies after an update fails with a message naming the patch and the package.
4. Bridges, standalone builds and IDE sync consume the patched tree.

## Consequences

### Positive

- Fixes ship the same day without a fork.

### Negative

- Patches can outlive their reason. Mitigation: `ingot outdated` lists patched packages and the upstream link.

### Risks

- A patch can hide a malicious change in review. Mitigation: patches are plain diffs in the repository, reviewed like code, with CODEOWNERS.

## Alternatives Considered

- Always fork: the status quo cost.
- Overlay directories: harder to review than diffs.

## References

- Tracking: [ING-53](https://github.com/romulofebasi/ingot/issues/98)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
