# ADR 0010: Java with native image now; review Rust against the budgets at v0.7.0

## Status

Accepted

## Date

2026-11-29

## Context

Rust tools such as uv showed large speedups, and a Rust CLI starts in milliseconds. The question is where Ingot spends time: cold resolution is bound by network round trips, fetch by git, hashing by disk and SHA-256 (hardware accelerated in the JDK), compilation by javac (a JVM in any case), and only CLI start-up by the runtime. pnpm, written in JavaScript, is fast because of its architecture: a content-addressed store, links instead of copies, parallelism, and not repeating work. The bridges (Gradle plugin, Maven extension, IntelliJ plugin) and the compiler must run on the JVM.

## Decision

1. Ingot stays in Java. The CLI ships as a GraalVM native image (ING-17), which removes JVM start-up from commands, hooks and the language server.
2. Performance work targets architecture first: the lock fast path, parallelism, minimal fetch, verify once, the global store (ING-27 to ING-31).
3. At v0.7.0 the CLI and store are measured against the ADR-0011 budgets (ING-35). If a budget is missed and a prototype shows a Rust frontend meets it, a superseding ADR moves the CLI and store to Rust. The bridges stay on the JVM and talk to it through `ingot.model/1` (ADR-0006), which is already a process-level contract.

## Consequences

### Positive

- One language for core, bridges and plugins; the contributor base is Java developers.
- The core runs in process inside Gradle and Maven.

### Negative

- Native image builds add CI time and reflection configuration.
- A later move to Rust would rewrite the CLI and store.

### Risks

- Deferring the decision too long. Mitigation: a fixed review point and objective budgets.

## Alternatives Considered

- Rust now: optimizes start-up, which native image already addresses, and splits the codebase before data justifies it.
- Kotlin: no performance benefit, adds a runtime library to a JDK-only core.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-35](https://github.com/romulofebasi/ingot/issues/37), [ING-17](https://github.com/romulofebasi/ingot/issues/17)
- [Architecture](../architecture.md)
