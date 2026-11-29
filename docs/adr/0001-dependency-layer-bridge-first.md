# ADR 0001: Ingot is a dependency layer, delivered through Gradle and Maven first

## Status

Accepted

## Date

2026-11-29

## Context

Java has two established build tools and a long tail of alternatives (bld, JeKa, Amper, Garvel, ym) that try to replace them. Each new build tool asks teams to migrate builds, CI and IDE setup at once, and most stall. The problem Ingot addresses is narrower: consuming libraries from git, including private repositories, with integrity. Experience from SwiftPM and Go modules shows that the dependency layer is what makes those ecosystems pleasant, not the build layer.

## Decision

1. Ingot is a dependency layer first. Its product promise is "git-native dependencies for the JVM, drop-in for Gradle and Maven".
2. The first integrations are a Gradle settings plugin (v0.3.0) and a Maven core extension (v0.5.0). Teams keep their build tool, CI and IDE import.
3. A standalone build (`ingot build`, v0.7.0) comes only after the bridges prove demand. It compiles declared sources with `javax.tools` and has no plugin system and no build scripts.
4. Maven Central is not replaced. Maven coordinates are passed through to the host tool.

## Consequences

### Positive

- Adoption costs one plugin line, not a migration.
- IDE support comes from the bridges with no IDE-specific work.
- No build scripts means dependencies cannot run code at build time.

### Negative

- Two bridges to maintain against two evolving host APIs.
- Projects that need custom build logic cannot be Ingot-built standalone; they keep using a bridge.

### Risks

- The bridges could be seen as just another plugin. Mitigation: the README and docs lead with the dependency problem and a one-line setup.

## Alternatives Considered

- A new build tool from day one: repeats the adoption problem of every alternative.
- A JitPack-style hosted builder: needs a service, credentials on a third party and builds that fail on unusual setups.

## References

- Tracking: [ING-1](https://github.com/romulofebasi/ingot/issues/1), [ING-6](https://github.com/romulofebasi/ingot/issues/6), [ING-8](https://github.com/romulofebasi/ingot/issues/8), [ING-13](https://github.com/romulofebasi/ingot/issues/13), [ING-16](https://github.com/romulofebasi/ingot/issues/16)
- [Architecture](../architecture.md)
