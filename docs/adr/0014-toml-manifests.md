# ADR 0014: Manifests are TOML; manifests are never executable

## Status

Accepted

## Date

2026-11-29

## Context

SwiftPM uses an executable manifest (`Package.swift`) and Gradle uses Kotlin or Groovy scripts. Executable manifests need a runtime to read, cannot be analyzed without running them, and run code from dependencies during resolution, which SwiftPM sandboxes for that reason. Data formats considered: YAML (indentation and implicit typing pitfalls), JSON (no comments, poor for hand editing), Pkl (typed but heavy and niche), KDL (little tooling), TOML (Cargo, uv and Poetry precedent).

## Decision

1. `ingot.toml` and `ingot.lock` are TOML, parsed by the core's subset parser (ADR-0005).
2. No manifest form is ever executable. Computed values, conditions and plugins are out of scope for manifests.
3. Editing support comes from a JSON Schema (ING-10) and `ingot lsp` (ING-12).

## Consequences

### Positive

- Resolution never runs third-party code.
- Readable diffs and familiar syntax for users of Cargo and uv.

### Negative

- Nested structures are verbose in TOML; manifests are kept flat on purpose.

### Risks

- Users expect full TOML. Mitigation: documented subset with precise errors.

## Alternatives Considered

- `Package.java`: needs a JVM to read and executes dependency code.
- YAML, JSON, Pkl, KDL: see Context.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-2](https://github.com/romulofebasi/ingot/issues/2)
- [Architecture](../architecture.md)
