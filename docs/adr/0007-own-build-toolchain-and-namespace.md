# ADR 0007: Ingot is built with Gradle on Java 25 under br.com.febasi.ingot

## Status

Accepted

## Date

2026-11-29

## Context

Ingot needs a build for itself before it can build itself. The Gradle plugin module requires the Gradle API, which is simplest from a Gradle build. febasi-standards requires the current Active LTS (TOOLCHAIN.md); for Java that is 25. A Java namespace and a Maven groupId should be a domain the project controls. The repository is private under romulofebasi and may move to a public organization.

## Decision

1. The build is Gradle with the Kotlin DSL and the wrapper. One job named `Gate` runs `./gradlew check`.
2. Sources compile on a Java 25 toolchain that Gradle provisions (foojay resolver), independent of the JDK running the daemon. The pin is repeated in `.java-version`, `.tool-versions`, `gradle.properties` and `ci.yml`, and `scripts/check-versions.sh` fails when they disagree.
3. The Java package and Maven groupId are `br.com.febasi.ingot`; the Gradle plugin id is `br.com.febasi.ingot`. ING-18 revisits this before the first public release, when changing it is still cheap.
4. When the standalone build exists (v0.7.0), Ingot builds itself as a release criterion.

## Consequences

### Positive

- Conventional, IDE-friendly build for contributors.
- A namespace backed by a domain Febasi controls.

### Negative

- The namespace may change if the project moves to an organization with its own domain.

### Risks

- A late namespace change breaks early adopters. Mitigation: decide in ING-18, before any public artifact.

## Alternatives Considered

- Maven for the build: the Gradle plugin module would need extra tooling.
- Java 21: no longer the newest LTS.

## References

- Tracking: [ING-1](https://github.com/romulofebasi/ingot/issues/1), [ING-17](https://github.com/romulofebasi/ingot/issues/17), [ING-18](https://github.com/romulofebasi/ingot/issues/18)
- [Architecture](../architecture.md)
