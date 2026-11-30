# ADR 0006: ingot.model/1 is the single integration contract

## Status

Accepted

## Date

2026-11-29

## Context

Ingot will be consumed by a CLI, a Gradle plugin, a Maven extension, editor tooling and third-party tools. If each re-implemented resolution or read the lockfile its own way, they would drift. Alloy uses versioned protocols (`alloy.preview/1`) for the same reason.

## Decision

1. The resolved graph is described by `ingot.model/1`: root, packages, versions, commits, hashes, source directories, Maven passthrough and `provides`.
2. In-process consumers (bridges, LSP) use the core's Java model; external consumers run `ingot model` and read JSON validated by `schemas/ingot.model-1.schema.json`.
3. Within `/1` fields are only added. A breaking change publishes `/2` alongside `/1` for at least one minor release.
4. IDE integration is ordered by cost: bridges, schema, generated project files, LSP, then a native plugin.

Amended 2026-11-30 (ING-42): the model describes the kind of each edge (`dependencyKinds`, and `kind` and `optional` on `maven[]` entries), written only when it is not a plain compile dependency, so earlier documents keep their meaning ([ADR-0017](./0017-dependency-kinds.md)). The class paths those kinds give are computed once in the core (`Classpaths`); integrations map kinds to their own scopes and never re-resolve.

## Consequences

### Positive

- One resolver, consistent answers in every tool.
- Third parties can integrate without Java.

### Negative

- The model must anticipate the needs of very different consumers.

### Risks

- Premature schema freezing. Mitigation: additive evolution and a JSON Schema tested in the core suite.

## Alternatives Considered

- Each integration reads `ingot.lock` directly: duplicates resolution rules.
- Build Server Protocol as the only contract: uneven editor support.

## References

- Tracking: [ING-7](https://github.com/romulofebasi/ingot/issues/7), [ING-8](https://github.com/romulofebasi/ingot/issues/8), [ING-11](https://github.com/romulofebasi/ingot/issues/11), [ING-12](https://github.com/romulofebasi/ingot/issues/12), [ING-13](https://github.com/romulofebasi/ingot/issues/13), [ING-20](https://github.com/romulofebasi/ingot/issues/20)
- [Architecture](../architecture.md)
