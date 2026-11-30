# ADR 0003: Resolve with minimal version selection

## Status

Accepted

## Date

2026-11-29

## Context

The JVM class path holds one version of each class. Maven picks the nearest declaration in the tree, which surprises people and depends on declaration order. Gradle picks the highest version, but resolves against "latest" ranges and needs a lockfile for reproducibility. SAT-based resolvers are complex and give hard-to-explain failures. Go's minimal version selection (MVS) is simple, deterministic and reproducible without a lockfile.

## Decision

1. A requirement `"1.4.0"` means: at least 1.4.0, within major 1.
2. The build list contains, for each package, the highest version required by any manifest reached from the root, traversing every required version.
3. Resolution never selects a version nobody asked for. Upgrades are explicit edits of a manifest (`ingot update`, planned).
4. Two majors of one package in the graph is an error that shows a requirement path to each.
5. Pre-releases are selected only when a manifest requires one explicitly.

Amended 2026-11-30 (ING-42): rule 2 traverses every dependency of a reached manifest whatever its kind (`compile-only`, `runtime-only`, `optional`), and every such requirement takes part in selection, because each package of the build list is compiled in the build that consumes it. Kinds only decide which class paths a selected package is on ([ADR-0017](./0017-dependency-kinds.md)).

## Consequences

### Positive

- The same manifests give the same versions forever, with or without network changes upstream.
- Easy to explain: every selected version has a manifest that asked for it.
- Linear time in the size of the graph.

### Negative

- Consumers do not get bug fixes automatically; they must raise minimums.
- Reading old versions' manifests costs fetches. The mirror cache makes repeated runs cheap.

### Risks

- Major conflicts with no workaround. Mitigation: a future `[replace]` table and `provides` substitution.

## Alternatives Considered

- Nearest-wins (Maven): order-dependent.
- Highest available (Gradle with ranges): not reproducible without a lock.
- SAT solving (Cargo, npm): powerful but opaque failures and large implementation cost.

## References

- Tracking: [ING-3](https://github.com/romulofebasi/ingot/issues/3)
- [Architecture](../architecture.md)
