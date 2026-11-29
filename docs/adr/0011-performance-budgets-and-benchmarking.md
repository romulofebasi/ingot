# ADR 0011: Performance budgets and continuous benchmarking

## Status

Accepted

## Date

2026-11-29

## Context

Speed and simplicity are Ingot's main claims against Maven and Gradle. Claims need numbers, numbers need a fair method, and a trend needs measurements from the first version.

## Decision

1. Benchmarks live in the repository (`ingot-bench`, ING-24): JMH for engine hot paths, and scenarios over generated git graphs served with 0, 50 and 150 ms of added latency. Scenarios: cold, warm, no-op, add one, update one, clean CI checkout, projects sharing dependencies.
2. Comparisons with Maven and Gradle (ING-25) measure the same task with the same JDK and machine, Gradle daemon cold and warm separately, and also the **setup cost**: steps, files and configuration lines touched, and secrets needed to consume a private library and to release one. Methodology and raw data are published.
3. A scheduled workflow (ING-26) records results on a stable runner, publishes the history, and fails a pull request that is more than 10% slower on the no-op or warm scenarios.
4. Budgets to validate, on the reference machine:

| Scenario | Budget |
| :-- | :-- |
| `ingot --version`, native image | 50 ms |
| No-op `ingot lock --locked`, 50 packages, warm | 100 ms native, 400 ms on the JVM |
| One dependency changed, 50 packages, 50 ms latency | 1 s |
| Cold, 100 packages, depth 5, 100 ms latency | 3 s |
| Three projects sharing their dependencies, disk | 1.2 times one project |

Budgets are revised by amending this ADR with data, never silently.

## Consequences

### Positive

- Every optimization and regression is visible.
- Marketing claims are backed by reproducible data.

### Negative

- Benchmark infrastructure costs time and runner minutes.

### Risks

- Noisy shared runners create false regressions. Mitigation: gate only on the stable runner and on medians of repeated runs.

## Alternatives Considered

- Ad hoc measurements before releases: no trend and easy to bias.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-24](https://github.com/romulofebasi/ingot/issues/26), [ING-25](https://github.com/romulofebasi/ingot/issues/27), [ING-26](https://github.com/romulofebasi/ingot/issues/28), [ING-27](https://github.com/romulofebasi/ingot/issues/29), [ING-28](https://github.com/romulofebasi/ingot/issues/30), [ING-29](https://github.com/romulofebasi/ingot/issues/31), [ING-30](https://github.com/romulofebasi/ingot/issues/32)
- [Architecture](../architecture.md)
