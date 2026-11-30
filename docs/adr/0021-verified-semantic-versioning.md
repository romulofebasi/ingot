# ADR 0021: Verified semantic versioning at release

## Status

Proposed

## Date

2026-11-30

## Context

Minimal version selection (ADR-0003) assumes that a minor or patch release is compatible. On the JVM that assumption fails often: libraries remove or change public members in minor releases, and consumers find out at link time. The lockfile guarantees the same code, not compatible code. Tools such as japicmp and cargo-semver-checks show that a binary API comparison catches most breaks mechanically.

## Decision

1. Ingot extracts the public API of a package from its compiled classes: public and protected types and members, signatures, modifiers, inheritance and module exports. The extraction uses only the JDK (class files read through the JDK's class-file API), keeping ADR-0005.
2. `ingot release` compares the API of the working tree with the latest release tag of the package and classifies the change: removal or incompatible change is major, addition is minor, no API change is patch.
3. A tag whose version does not match the classification is refused. An override exists for documented exceptions; its reason is recorded in the tag message, so consumers can see it.
4. `ingot api-diff <from> <to>` exposes the same comparison for reviews, update pull requests (ING-41) and agents (ADR-0024).
5. Behavioral compatibility is out of scope: only what the compiler and linker can see.

## Consequences

### Positive

- MVS rests on a checked contract instead of trust.
- Update pull requests show exactly what changed in the API.

### Negative

- Releasing requires compiled classes, so a release builds the package first.

### Risks

- False positives on unusual bytecode. Mitigation: the override with a recorded reason, and tests over real libraries before enforcement becomes the default.

## Alternatives Considered

- Trust maintainers: the status quo that breaks consumers.
- Source-level comparison: misses binary breaks and needs a parser for every language on the JVM.

## References

- Tracking: [ING-51](https://github.com/romulofebasi/ingot/issues/96), [ING-41](https://github.com/romulofebasi/ingot/issues/65)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
