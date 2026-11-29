# ADR 0005: The core depends only on the JDK and drives the system git

## Status

Accepted

## Date

2026-11-29

## Context

`ingot-core` runs inside Gradle and Maven class loaders. Third-party libraries in the core (a TOML parser, a JSON library, JGit) could clash with the versions the host already loads, and shading adds size and confusion. Credentials are the hardest part of private dependencies; JGit reimplements SSH and credential handling and does not honor every git configuration (credential helpers, `insteadOf`, SSH config, proxies).

## Decision

1. `ingot-core` has no runtime dependency outside the JDK. It contains a TOML subset parser and a JSON writer of its own.
2. Git operations run the system `git` through `ProcessBuilder`, with `GIT_TERMINAL_PROMPT=0` and no credential arguments.
3. Required git version: 2.30 or newer.
4. Test-only dependencies (JUnit) are allowed.

## Consequences

### Positive

- No class loader conflicts in bridges.
- Every git credential mechanism the developer already uses works unchanged.
- Small artifacts and fast start-up.

### Negative

- A TOML subset parser to maintain.
- A runtime requirement on an installed git.
- Process spawning cost per git call.

### Risks

- TOML subset rejects valid TOML users try. Mitigation: documented subset and precise errors.

## Alternatives Considered

- JGit: credential behavior differs from the developer's git.
- A shaded TOML library: size and duplicated classes in hosts.

## References

- Tracking: [ING-2](https://github.com/romulofebasi/ingot/issues/2), [ING-4](https://github.com/romulofebasi/ingot/issues/4)
- [Architecture](../architecture.md)
