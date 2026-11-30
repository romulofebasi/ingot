# ADR 0022: Signed tags, a trust policy and verified binaries

## Status

Proposed

## Date

2026-11-30

## Context

The lock (ADR-0004) proves that the content of a package is the content that was first locked. It does not prove who published the tag: a compromised account or host can publish a malicious tag that is locked on first use. Git supports signed tags (OpenPGP and SSH), and Sigstore's gitsign adds keyless signatures with a transparency log. Separately, nothing checks that a jar published to Maven Central for a coordinate a package provides was built from the source it claims.

## Decision

1. Ingot verifies tag signatures through `git verify-tag` (via GitRunner) for OpenPGP and SSH signatures, and gitsign where configured.
2. A trust policy says whom to trust: `trust` per dependency in the manifest, and an optional organization policy file pinned by hash. Rules match signers per host or path prefix.
3. The lock records the signer fingerprint of each package. A change of signer is a visible lock diff and is accepted only with `--refresh` and an explicit acknowledgment, never silently.
4. Policies have a report mode for adoption and an enforce mode where unsigned or untrusted tags fail.
5. For packages that provide Maven coordinates, `ingot verify-binary` rebuilds the locked source with the reproducible recipe (ING-32) and compares the result with the published artifact.

## Consequences

### Positive

- The hallmark gains a fourth stamp: who signed.
- Published binaries can be checked against their source.

### Negative

- Signing becomes part of releasing a package; unsigned ecosystems adopt it gradually.

### Risks

- Key loss and rotation. Mitigation: signer changes are explicit lock diffs and the policy supports several signers.

## Alternatives Considered

- Trust on first use only: does not stop a malicious first publication.
- A Febasi-run signing service: contradicts running in the user's environment.

## References

- Tracking: [ING-50](https://github.com/romulofebasi/ingot/issues/95), [ING-55](https://github.com/romulofebasi/ingot/issues/100)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
