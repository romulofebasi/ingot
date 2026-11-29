# ADR 0008: Private libraries in CI: vendor or trusted export

## Status

Proposed

## Date

2026-11-29

## Context

febasi-standards ADR-0004 forbids library credentials in pull-request code and defines two transports: vendoring the tagged source with a provenance record, and a trusted worker on the protected branch that exports the pinned commit to a credentialless job. Both are manual procedures today (Soma ADR-0075).

## Decision

1. `ingot vendor` writes the locked sources into `vendor/ingot/` with a provenance record per package: repository, tag, commit, path and SHA-256 per file. Resolution prefers vendored trees, and `ingot vendor --verify` runs in the gate.
2. `ingot fetch --export <dir>` produces a bundle with the same record; `ingot fetch --import <dir>` verifies it against `ingot.lock` before use. A protected, dispatch-only worker holds the read-only credential.
3. The consumer's own ADR names the transport per library, as ADR-0004 requires.

## Consequences

### Positive

- The febasi-standards rule becomes two commands and one check.
- The same content hash verifies vendored, exported and fetched sources.

### Negative

- Vendored trees grow repositories.

### Risks

- A stale vendored tree. Mitigation: `vendor --verify` compares with the lock in the gate.

## Alternatives Considered

- Credentials in pull-request CI: readable by modified workflows.
- A private registry: another service and still a credential.

## References

- Tracking: [ING-14](https://github.com/romulofebasi/ingot/issues/14), [ING-15](https://github.com/romulofebasi/ingot/issues/15)
- [Architecture](../architecture.md)
