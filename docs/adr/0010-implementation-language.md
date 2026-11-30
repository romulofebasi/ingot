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
3. At v0.7.0 the CLI and store are measured against the ADR-0011 budgets (ING-35). If a budget is missed and a prototype shows a Rust frontend meets it, a superseding ADR moves the CLI and store to Rust. The bridges stay on the JVM and talk to it through `ingot.model/1` (ADR-0006), which is already a process-level contract. Done: Amendment 1 below.

### Amendment 1 (2026-11-30, ING-35): reviewed at v0.7.0

Every ADR-0011 budget was measured on `main` at `175c77d`, JVM launcher and native image, on
a developer laptop under load, not the reference machine
([benchmarks.md](../benchmarks.md#language-review-ing-35)). Medians:

| Budget | Target | JVM | Native | Met |
| :-- | :-- | --: | --: | :-- |
| `ingot --version` | 50 ms native | 55.7 ms | 5.3 ms | Yes |
| No-op, 50 packages, warm, 0 and 50 ms | 100 ms native, 400 ms JVM | 111 to 209 ms | 11 to 26 ms | Yes |
| One dependency changed, 50 packages, 50 ms | 1 s | 888 ms to 1.29 s | 716 to 983 ms | Yes, narrowly; the JVM missed it under heavy load |
| Cold, 100 packages, depth 5, 100 ms | 3 s | 12.52 s | 12.06 s | No |
| Three projects sharing dependencies, disk | 1.2 times one project | 1.029 | 1.029 | Yes |

The missed budget is not spent in Ingot's code. A cold run starts 906 git processes and waits
for 15 waves of fetches (5 levels, 8 jobs), each fetch about 3.6 round trips; Ingot's own
process uses 1.8 s of CPU native and 2.6 s on the JVM out of 12 to 13 s, and the two runtimes
differ by 0.46 s. Without added latency the same scenario already takes 5.3 s on this machine,
spent in concurrent git processes. A Rust frontend that runs system git (ADR-0005) would start
the same processes and wait for the same round trips, so rule 3's condition for a prototype
(Ingot's own start-up or CPU dominating a missed budget) is not met and none was built.

The decision stands: Ingot stays in Java with a native image. The remedies for the cold
budget are architectural (fewer git processes per package, avoiding the macOS `xcrun` shim
per process, fewer round trips on the critical path) and are tracked as follow-up issues. A
later review reopens the language question only if new measurements show Ingot's own code
dominating a missed budget.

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
- [Benchmarks: language review](../benchmarks.md#language-review-ing-35)
