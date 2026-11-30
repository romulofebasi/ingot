# ADR 0026: An organization dependency index, shown in Eved

## Status

Proposed

## Date

2026-11-30

## Context

Questions such as "which services use money-java below 1.4.3" span hundreds of repositories. Each repository already produces `ingot.model/1`. Eved is the Febasi developer operations hub.

## Decision

1. `ingot index publish` writes the model and a lock summary of a repository to an index the organization owns: a git repository or an object store. Metadata only, never source.
2. `ingot index query` answers users of a package and version range, drift, and outdated packages per service.
3. Eved reads the same index for a graph across services and batch update pull requests (ING-41).
4. There is no Febasi-hosted index; the format is documented so other tools can read it.

## Consequences

### Positive

- Organization-wide answers without a SaaS dependency.

### Negative

- The index is as fresh as its last publish; CI publishes on every main build.

### Risks

- The index reveals the internal service landscape. Mitigation: it lives in the organization's own storage with its access controls.

## Alternatives Considered

- A hosted Febasi index: contradicts the data-stays-with-you principle (ADR-0015).

## References

- Tracking: [ING-54](https://github.com/romulofebasi/ingot/issues/99)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
