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
3. A scheduled workflow (ING-26) records results on a stable runner, publishes the history, and fails a pull request that is more than 10% slower on the no-op or warm scenarios. How it measures without a stable runner: Amendment 1 below.
4. Budgets to validate, on the reference machine:

| Scenario | Budget |
| :-- | :-- |
| `ingot --version`, native image | 50 ms |
| No-op `ingot lock --locked`, 50 packages, warm | 100 ms native, 400 ms on the JVM |
| One dependency changed, 50 packages, 50 ms latency | 1 s |
| Cold, 100 packages, depth 5, 100 ms latency | 3 s |
| Three projects sharing their dependencies, disk | 1.2 times one project |

Budgets are revised by amending this ADR with data, never silently.

### Amendment 1 (2026-11-30, ING-26): how rule 3 measures

Rule 3 assumed a stable runner. There is none: a self-hosted runner is paid infrastructure
without an owner decision, and GitHub-hosted runners are not stable. In four A/A runs of
the pull request gate (base and head built from identical `ingot-core` and `ingot-cli`), the
`no-op` median on 10 packages was 156, 198, 253 and 255 ms depending on the runner, so two
runners can differ by more than 60%. Inside one job the picture is different: comparing
single rounds of 3 runs, identical builds differed by -35.9% to +11.4% on `no-op`, but
pooling 5 interleaved rounds (15 runs per side) brought every A/A difference to within
2.7% and 22 ms on both `no-op` and `warm`.

Rule 3 is therefore applied as follows (docs/benchmarks.md#pull-request-gate):

- Base and head are built and measured **in the same job on the same runner**, in
  interleaved rounds (5 rounds of 1 warmup and 3 measured runs, 10 packages, 0 ms), and
  the medians of all measured runs of each side are compared.
- A pull request fails when the head median of `no-op` or `warm` is **more than 10% and
  more than 25 ms** slower. The absolute minimum keeps the 10% rule from failing on JVM
  start-up jitter in the short `no-op` scenario; with `no-op` at 150 to 260 ms on hosted
  runners, it makes the effective limit for `no-op` 10% to 17%.
- A failing comparison is repeated over 4 more rounds before it fails the check.
- The scheduled runs record the trend on hosted runners and are read as a trend, not
  compared run to run.

A regression of at most 25 ms, or one that only appears with larger graphs or added
latency, passes the gate; the recorded history and the budgets above are what catch it.
Revisit the limits with the gate's A/A data, or move the gate to a stable runner if one is
funded.

## Consequences

### Positive

- Every optimization and regression is visible.
- Marketing claims are backed by reproducible data.

### Negative

- Benchmark infrastructure costs time and runner minutes.

### Risks

- Noisy shared runners create false regressions. Mitigation: gate only on the stable runner and on medians of repeated runs. Amended: base and head on the same runner, interleaved, with a minimum absolute delta (Amendment 1).

## Alternatives Considered

- Ad hoc measurements before releases: no trend and easy to bias.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-24](https://github.com/romulofebasi/ingot/issues/26), [ING-25](https://github.com/romulofebasi/ingot/issues/27), [ING-26](https://github.com/romulofebasi/ingot/issues/28), [ING-27](https://github.com/romulofebasi/ingot/issues/29), [ING-28](https://github.com/romulofebasi/ingot/issues/30), [ING-29](https://github.com/romulofebasi/ingot/issues/31), [ING-30](https://github.com/romulofebasi/ingot/issues/32)
- [Architecture](../architecture.md)
