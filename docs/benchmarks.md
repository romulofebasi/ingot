# Benchmarks

Speed is one of Ingot's claims, so it is measured from the first version
([ADR-0011](adr/0011-performance-budgets-and-benchmarking.md)). This page describes the
harness in `ingot-bench`, how to run it, the v0.2.0 baseline and a first run on a later
`main`.

Comparisons with Maven and Gradle (ING-25) and the scheduled runs on a stable runner
(ING-26) build on this harness and are not part of it yet.

## What is measured

### Microbenchmarks (JMH)

| Benchmark | Measures | Parameters |
| :-- | :-- | :-- |
| `ManifestBenchmark.toml` | `TomlParser.parse` of a root manifest | 5, 50, 500 dependencies |
| `ManifestBenchmark.manifest` | `ManifestParser.parse` of the same text (TOML plus validation) | 5, 50, 500 dependencies |
| `ResolveBenchmark.resolve` | Minimal version selection over a scenario graph, in memory, without git or parsing | 10, 100, 500 packages |
| `ContentHashBenchmark.hash` | `ContentHash` of files held in memory, sorting included | 10, 100, 1000 files of 4 KiB |

Each benchmark runs in one fork, 3 warmup and 5 measured iterations of 1 s, average time.

### Scenarios

The scenario runner measures the installed `ingot` command (`build/install/ingot/bin/ingot`),
started in a fresh JVM for every run, exactly as a user runs it. Setup steps are never timed.

| Scenario | Command | Starting state |
| :-- | :-- | :-- |
| `cold` | `ingot lock` | Empty cache, no lock file |
| `warm` | `ingot lock` | Every mirror and source tree cached, no lock file |
| `no-op` | `ingot lock --locked` | Warm cache, lock file up to date |
| `add-one` | `ingot lock` | Warm cache and lock; the root manifest gains one dependency that is not cached |
| `update-one` | `ingot lock` | Warm cache and lock; one direct dependency is raised to a version nobody required before |
| `clean-ci` | `ingot lock --locked` | Empty cache, lock file committed, as a fresh CI job |
| `shared-3` | `ingot lock` in three projects | One empty cache shared by three projects: the base graph, the base graph with one update, and the base graph plus one dependency. Wall clock is the sum of the three runs |

Before every run of a warm scenario the cache is put back into its primed state: mirrors
and source trees added by the previous run are deleted.

### Graphs

The generator (`Graph`, `GitGraphWriter`) builds `N` bare repositories with
`git fast-import` and fixed timestamps, so the same seed always gives the same commits:

- `N` packages in 5 layers; the root requires every package of the first layer.
- Each package requires up to 3 packages of the next layer. Every package is reachable, and
  random extra edges create diamonds.
- Requirements mix `1.0.0` and `1.1.0`, so MVS has to compare minimums and reads two
  manifests of most packages. Every package has the tags `v1.0.0`, `v1.1.0` and `v1.2.0`.
- Each version holds an `ingot.toml` and 8 Java source files of about 1.7 KiB.

### Server and latency

The repositories are served by `git daemon` on 127.0.0.1 (the `git://` protocol). A small
TCP proxy in front of it (`LatencyProxy`) adds a fixed **round-trip** latency, half in each
direction, and counts the bytes it carries. Chunks are delayed, not serialized, so the
proxy adds latency without limiting bandwidth. Manifests name the invalid host
`bench.ingot.invalid`; a per-run global git config rewrites it to the proxy with
`url.<base>.insteadOf`, so nothing leaves the machine.

### Metrics

| Metric | How |
| :-- | :-- |
| Wall clock | `System.nanoTime` around the process, JVM start included; median and p95 (nearest rank) over `n` runs, after optional discarded warmup runs |
| Bytes transferred | Bytes the proxy delivered in both directions during the run |
| Connections | TCP connections the proxy accepted, one per `ls-remote` or `fetch` |
| Cache disk usage | Sum of the sizes of regular files under `INGOT_HOME` after the run |
| Peak RSS | `ru_maxrss` from `/usr/bin/time -l` (macOS) or `/usr/bin/time -v` (GNU time on Linux); it is the largest single process of the tree, the JVM in practice. Reported as unavailable when neither works |

## How to run

Requirements: JDK 25 provisioned by Gradle (as for the build), git 2.30 or newer with
`git daemon` (shipped with git on macOS, Debian and Ubuntu).

```console
$ sh scripts/bench.sh --quick                  # a few minutes: 3 runs, 10 packages, 0 and 50 ms
$ sh scripts/bench.sh                          # everything with the defaults: hours, see below
$ sh scripts/bench.sh --jmh-only
$ sh scripts/bench.sh --scenarios-only --sizes 10,100 --latencies 0,150 --scenarios cold,no-op --runs 10
$ JMH_ARGS="-f 2 ResolveBenchmark" sh scripts/bench.sh --jmh-only
```

The script builds `ingot-cli` and `ingot-bench`, then runs both outside Gradle with the
toolchain JDK, and writes `build/bench/jmh-<time>.json` (JMH's own format) and
`build/bench/scenarios-<time>.json`. The scenario runner also prints a Markdown table like
the ones below. Scenario options: `--runs` (default 10), `--warmup` (default 1), `--sizes`
(default `10,100,500`), `--latencies` in ms (default `0,50,150`), `--scenarios`,
`--depth`, `--fanout`, `--seed`, `--work`.

Benchmarks are not part of `./gradlew check`. The check runs two quick smoke tests: the
generated repositories resolve like the in-memory graph, and the proxy adds latency and
counts bytes.

### Results file

`scenarios-<time>.json` has the schema id `ingot.bench/1`:

```json
{
  "schema": "ingot.bench/1",
  "environment": { "os": "...", "arch": "...", "cpu": "...", "cores": 11, "memoryBytes": 0,
                   "jdk": "...", "git": "...", "ingotVersion": "...", "commit": "...", "dirty": false,
                   "peakRss": "...", "timestamp": "..." },
  "config": { "runs": 10, "warmup": 1, "sizes": [10], "latenciesMs": [0], "...": "..." },
  "results": [
    { "scenario": "cold", "packages": 10, "depth": 5, "latencyMs": 0, "runs": 10,
      "wallMs": { "median": 0, "p95": 0, "min": 0, "max": 0, "mean": 0, "samples": [] },
      "bytesTransferred": { "...": "..." }, "connections": { "...": "..." },
      "cacheBytes": { "...": "..." }, "peakRssBytes": { "...": "..." } }
  ]
}
```

`shared-3` results also carry `diskRatioThreeToOne`: cache size after the three projects
divided by the cache size after the first one.

## Baseline: v0.2.0

**These numbers come from a developer laptop, not from the ADR-0011 reference machine.**
They are a starting point for trends on this machine, not a published claim.

| | |
| :-- | :-- |
| Machine | Apple M3 Pro, 11 cores, 36 GiB, macOS 26.5.1, internal SSD, on AC power, normal desktop load |
| JDK | Eclipse Adoptium 25.0.5.1+2 (the Gradle toolchain), default JVM flags of the start script |
| git | 2.50.1 (Apple Git-155) |
| Ingot | 0.2.0. The measured `ingot-core` and `ingot-cli` are identical to the `v0.2.0` tag (`5c048b7`); the harness ran from branch `feat/ING-24/benchmark-harness` (`d6fc47d`, `f474708`) with uncommitted documentation changes only |
| Date | 2026-11-29 and 2026-11-30 |

### Microbenchmarks

JMH 1.37, one fork, 3 x 1 s warmup, 5 x 1 s measurement, average time per operation.
The error column is JMH's 99.9% confidence interval.

| Benchmark | Parameter | Time per op | Error |
| :-- | --: | --: | --: |
| `toml` | 5 dependencies | 2.96 us | 0.04 us |
| `toml` | 50 dependencies | 27.3 us | 0.3 us |
| `toml` | 500 dependencies | 272 us | 4 us |
| `manifest` | 5 dependencies | 6.09 us | 0.15 us |
| `manifest` | 50 dependencies | 55.7 us | 0.5 us |
| `manifest` | 500 dependencies | 548 us | 12 us |
| `resolve` | 10 packages | 5.85 us | 0.12 us |
| `resolve` | 100 packages | 94.4 us | 1.7 us |
| `resolve` | 500 packages | 522 us | 4 us |
| `hash` | 10 files | 16.2 us | 0.1 us |
| `hash` | 100 files | 165 us | 6 us |
| `hash` | 1000 files | 1.70 ms | 0.07 ms |

The engine itself is not where the time goes: resolving 500 packages in memory takes about
half a millisecond, and parsing a 500-entry manifest about the same.

### Scenarios

Medians and p95 of the wall clock; transferred bytes, cache size and peak RSS are medians.
Cells with 10 runs had one discarded warmup run before them; cells with 3 runs had none
and were reduced to fit the time and disk available. With fewer than 20 runs the
nearest-rank p95 is the slowest run.

**10 packages** (10 runs per cell)

| Scenario | Latency | Median | p95 | Transferred | Cache | Peak RSS |
| :-- | --: | --: | --: | --: | --: | --: |
| cold | 0 ms | 1.77 s | 1.83 s | 53.5 KiB | 483.1 KiB | 67.2 MiB |
| warm | 0 ms | 1.14 s | 1.19 s | 11.5 KiB | 483.1 KiB | 67.7 MiB |
| no-op | 0 ms | 1.13 s | 1.18 s | 11.5 KiB | 483.1 KiB | 68.4 MiB |
| add-one | 0 ms | 1.29 s | 1.30 s | 16.8 KiB | 531.4 KiB | 69.1 MiB |
| update-one | 0 ms | 1.13 s | 1.33 s | 11.5 KiB | 497.0 KiB | 68.5 MiB |
| clean-ci | 0 ms | 1.70 s | 1.79 s | 53.5 KiB | 483.1 KiB | 67.9 MiB |
| shared-3 | 0 ms | 4.27 s | 5.13 s | 81.8 KiB | 545.3 KiB | 68.5 MiB |
| cold | 50 ms | 5.11 s | 5.22 s | 53.5 KiB | 483.1 KiB | 67.4 MiB |
| warm | 50 ms | 3.83 s | 3.90 s | 11.5 KiB | 483.1 KiB | 67.8 MiB |
| no-op | 50 ms | 3.85 s | 3.99 s | 11.5 KiB | 483.1 KiB | 68.6 MiB |
| add-one | 50 ms | 4.31 s | 4.47 s | 16.8 KiB | 531.4 KiB | 69.3 MiB |
| update-one | 50 ms | 3.87 s | 4.18 s | 11.5 KiB | 497.0 KiB | 68.6 MiB |
| clean-ci | 50 ms | 5.12 s | 6.14 s | 53.5 KiB | 483.1 KiB | 68.1 MiB |
| shared-3 | 50 ms | 13.22 s | 14.12 s | 81.8 KiB | 545.3 KiB | 68.6 MiB |
| cold | 150 ms | 9.94 s | 10.18 s | 53.5 KiB | 483.1 KiB | 67.4 MiB |
| warm | 150 ms | 7.71 s | 8.04 s | 11.5 KiB | 483.1 KiB | 68.0 MiB |
| no-op | 150 ms | 8.08 s | 8.19 s | 11.5 KiB | 483.1 KiB | 68.6 MiB |
| add-one | 150 ms | 9.30 s | 9.42 s | 16.8 KiB | 531.4 KiB | 69.4 MiB |
| update-one | 150 ms | 7.94 s | 8.12 s | 11.5 KiB | 497.0 KiB | 68.7 MiB |
| clean-ci | 150 ms | 10.36 s | 10.64 s | 53.5 KiB | 483.1 KiB | 68.0 MiB |
| shared-3 | 150 ms | 27.06 s | 28.20 s | 81.8 KiB | 545.3 KiB | 68.6 MiB |

**50 packages** (10 runs per cell; only the cells the budgets need)

| Scenario | Latency | Median | p95 | Transferred | Cache | Peak RSS |
| :-- | --: | --: | --: | --: | --: | --: |
| no-op | 0 ms | 6.94 s | 8.50 s | 57.6 KiB | 2.4 MiB | 95.3 MiB |
| warm | 50 ms | 18.26 s | 20.62 s | 57.6 KiB | 2.4 MiB | 94.6 MiB |
| no-op | 50 ms | 17.55 s | 17.97 s | 57.6 KiB | 2.4 MiB | 95.1 MiB |
| update-one | 50 ms | 18.03 s | 18.63 s | 57.6 KiB | 2.4 MiB | 95.6 MiB |

**100 packages** (10 runs per cell at 0 and 100 ms, 3 runs at 50 and 150 ms)

| Scenario | Latency | Runs | Median | p95 | Transferred | Cache | Peak RSS |
| :-- | --: | --: | --: | --: | --: | --: | --: |
| cold | 0 ms | 10 | 17.68 s | 21.00 s | 537.0 KiB | 4.7 MiB | 109.1 MiB |
| warm | 0 ms | 10 | 11.02 s | 12.69 s | 115.2 KiB | 4.7 MiB | 112.7 MiB |
| no-op | 0 ms | 10 | 11.05 s | 15.25 s | 115.2 KiB | 4.7 MiB | 113.5 MiB |
| add-one | 0 ms | 10 | 12.62 s | 14.55 s | 120.6 KiB | 4.8 MiB | 113.7 MiB |
| update-one | 0 ms | 10 | 12.71 s | 13.05 s | 115.2 KiB | 4.8 MiB | 113.8 MiB |
| clean-ci | 0 ms | 10 | 18.14 s | 23.93 s | 537.0 KiB | 4.7 MiB | 108.8 MiB |
| shared-3 | 0 ms | 10 | 44.07 s | 48.08 s | 772.8 KiB | 4.8 MiB | 113.4 MiB |
| cold | 50 ms | 3 | 57.54 s | 58.80 s | 537.0 KiB | 4.7 MiB | 109.2 MiB |
| warm | 50 ms | 3 | 34.32 s | 36.52 s | 115.2 KiB | 4.7 MiB | 113.1 MiB |
| no-op | 50 ms | 3 | 34.98 s | 37.55 s | 115.2 KiB | 4.7 MiB | 113.2 MiB |
| add-one | 50 ms | 3 | 35.47 s | 35.90 s | 120.6 KiB | 4.8 MiB | 113.6 MiB |
| update-one | 50 ms | 3 | 33.42 s | 34.09 s | 115.2 KiB | 4.8 MiB | 112.4 MiB |
| clean-ci | 50 ms | 3 | 46.59 s | 46.99 s | 537.0 KiB | 4.7 MiB | 109.7 MiB |
| shared-3 | 50 ms | 3 | 121.25 s | 124.68 s | 772.8 KiB | 4.8 MiB | 113.2 MiB |
| cold | 100 ms | 10 | 74.24 s | 77.19 s | 537.0 KiB | 4.7 MiB | 109.2 MiB |
| cold | 150 ms | 3 | 121.48 s | 133.58 s | 537.0 KiB | 4.7 MiB | 109.2 MiB |
| warm | 150 ms | 3 | 73.71 s | 77.30 s | 115.2 KiB | 4.7 MiB | 113.2 MiB |
| no-op | 150 ms | 3 | 74.34 s | 78.04 s | 115.2 KiB | 4.7 MiB | 113.9 MiB |
| add-one | 150 ms | 3 | 89.75 s | 102.76 s | 120.6 KiB | 4.8 MiB | 114.0 MiB |
| update-one | 150 ms | 3 | 94.83 s | 115.90 s | 115.2 KiB | 4.8 MiB | 114.4 MiB |
| clean-ci | 150 ms | 3 | 102.40 s | 107.58 s | 537.0 KiB | 4.7 MiB | 109.5 MiB |
| shared-3 | 150 ms | 3 | 263.31 s | 270.42 s | 772.8 KiB | 4.8 MiB | 113.5 MiB |

**500 packages** (3 runs per cell, 0 ms only)

| Scenario | Latency | Median | p95 | Transferred | Cache | Peak RSS |
| :-- | --: | --: | --: | --: | --: | --: |
| cold | 0 ms | 77.25 s | 77.63 s | 2.6 MiB | 23.8 MiB | 323.7 MiB |
| warm | 0 ms | 46.13 s | 47.53 s | 576.2 KiB | 23.8 MiB | 308.1 MiB |
| no-op | 0 ms | 46.19 s | 46.51 s | 576.2 KiB | 23.8 MiB | 309.1 MiB |
| add-one | 0 ms | 46.61 s | 47.41 s | 581.5 KiB | 23.9 MiB | 311.7 MiB |
| update-one | 0 ms | 55.10 s | 113.78 s | 576.2 KiB | 23.8 MiB | 312.4 MiB |
| clean-ci | 0 ms | 82.56 s | 87.13 s | 2.6 MiB | 23.8 MiB | 325.3 MiB |

`shared-3` at 500 packages and every 500-package cell with latency were not measured:
the machine ran out of disk space during that stage (other work shared the disk), and at
the observed cost per package the cells with latency would take hours each.

In `shared-3`, the cache after the three projects is **1.013 times** the cache after the
first one, at 10 and 100 packages and every latency.

### What the numbers say

- **Every command contacts the server for every package.** v0.2.0 runs `git ls-remote`
  and `git fetch` once per package per command, so 100 packages mean 200 connections even
  for `lock --locked` with an up-to-date lock. That is why `warm`, `no-op` and
  `update-one` cost the same.
- **Time is round trips and processes, not bytes and not the engine.** At 0 ms the cost
  is about 110 ms per package, spent starting git processes and re-hashing cached source
  trees; MVS and parsing take under a millisecond in total (JMH). Each 50 ms of round
  trip adds roughly 0.25 s per package, about five round trips. The bytes moved are small
  (5 KiB per package cold).
- **The engine is sequential.** Nothing overlaps the per-package round trips.
- **The global cache already shares well.** Sources are stored once per
  (package, version, commit), so three projects cost 1.3% more disk than one.

## Main at `1ba82da` (after v0.2.0)

A reduced run on `main` at `439632e` (this branch rebased onto `1ba82da`), which includes
the no-op fast path (ING-27) and hash-once verification (ING-30). The reported version is
still 0.2.0. Parallel resolution (ING-28, `fbc3bc6`) landed after this run and is **not**
measured here. Same laptop on 2026-11-30, 3 runs per cell (5 for 50 packages, with one
warmup), and less trustworthy than the baseline: free disk was low, another job was
running on the machine, and the `0 ms` cells at 10 packages overlapped with a
`./gradlew check` run.

| Scenario | Packages | Latency | Median | p95 | Connections | v0.2.0 median |
| :-- | --: | --: | --: | --: | --: | --: |
| cold | 10 | 0 ms | 2.11 s | 2.27 s | 20 | 1.77 s |
| warm | 10 | 0 ms | 1.39 s | 1.41 s | 20 | 1.14 s |
| no-op | 10 | 0 ms | 96 ms | 105 ms | 0 | 1.13 s |
| add-one | 10 | 0 ms | 1.24 s | 1.26 s | 22 | 1.29 s |
| update-one | 10 | 0 ms | 1.22 s | 1.29 s | 20 | 1.13 s |
| clean-ci | 10 | 0 ms | 2.31 s | 2.48 s | 20 | 1.70 s |
| shared-3 | 10 | 0 ms | 4.74 s | 5.09 s | 62 | 4.27 s |
| cold | 10 | 50 ms | 4.96 s | 5.99 s | 20 | 5.11 s |
| warm | 10 | 50 ms | 3.67 s | 4.09 s | 20 | 3.83 s |
| no-op | 10 | 50 ms | 92 ms | 95 ms | 0 | 3.85 s |
| add-one | 10 | 50 ms | 3.74 s | 3.76 s | 22 | 4.31 s |
| update-one | 10 | 50 ms | 3.35 s | 3.36 s | 20 | 3.87 s |
| clean-ci | 10 | 50 ms | 4.86 s | 5.24 s | 20 | 5.12 s |
| shared-3 | 10 | 50 ms | 14.43 s | 15.13 s | 62 | 13.22 s |
| cold | 10 | 150 ms | 9.93 s | 10.00 s | 20 | 9.94 s |
| warm | 10 | 150 ms | 7.66 s | 7.76 s | 20 | 7.71 s |
| no-op | 10 | 150 ms | 81 ms | 89 ms | 0 | 8.08 s |
| add-one | 10 | 150 ms | 8.32 s | 8.90 s | 22 | 9.30 s |
| update-one | 10 | 150 ms | 7.60 s | 7.72 s | 20 | 7.94 s |
| clean-ci | 10 | 150 ms | 10.19 s | 10.21 s | 20 | 10.36 s |
| shared-3 | 10 | 150 ms | 27.08 s | 28.89 s | 62 | 27.06 s |
| no-op | 50 | 0 ms | 109 ms | 150 ms | 0 | 6.94 s |
| update-one | 50 | 0 ms | 7.00 s | 8.58 s | 100 | not measured |
| no-op | 50 | 50 ms | 127 ms | 429 ms | 0 | 17.55 s |
| update-one | 50 | 50 ms | 27.27 s | 34.05 s | 100 | 18.03 s |
| cold | 100 | 100 ms | 87.50 s | 129.90 s | 200 | 74.24 s |
| shared-3 | 100 | 100 ms | 198.15 s | 206.24 s | 602 | not measured |

The no-op fast path works: `lock --locked` with an up-to-date lock and cache opens no
connection and takes about 0.1 s at any latency and size measured. Everything that has to
resolve still contacts every package, so `warm`, `add-one`, `update-one` and the cold
scenarios are unchanged within the noise of this run. The slower `update-one` at 50 ms and
`cold` at 100 ms are within that noise (one `cold` run took 130 s); they need a quiet
rerun before anyone reads them as a regression. In `shared-3`, the disk ratio is 1.129 at
10 packages and 1.013 at 100 packages: the second figure matches v0.2.0, and the first
is still within the 1.2 budget.

## Minimal fetch (ING-29)

Before is `main` at `b676453` (with parallel resolution, ING-28); after is the same plus
ING-29 ([minimal fetch](architecture.md#minimal-fetch)). Same laptop on 2026-11-30, 3 runs
per cell after one warmup, both builds measured in the same session and alternated,
default `INGOT_JOBS` (8). `add-one` at 50 packages is the median of a second, alternated rerun; the first run gave 2.49 s and 2.81 s, which the rerun did not reproduce.

| Scenario | Packages | Latency | Before | After | Connections before / after | Transferred before / after |
| :-- | --: | --: | --: | --: | --: | --: |
| cold | 10 | 50 ms | 2.69 s | 2.04 s | 20 / 10 | 53.5 / 48.4 KiB |
| warm | 10 | 50 ms | 1.64 s | 1.21 s | 10 / 10 | 5.2 / 5.2 KiB |
| update-one | 10 | 50 ms | 1.27 s | 1.13 s | 10 / 10 | 5.2 / 5.2 KiB |
| add-one | 10 | 50 ms | 1.48 s | 1.29 s | 12 / 11 | 10.5 / 10.0 KiB |
| clean-ci | 10 | 50 ms | 2.58 s | 2.05 s | 20 / 10 | 53.5 / 48.4 KiB |
| warm | 50 | 50 ms | 2.86 s | 2.89 s | 50 / 50 | 26.0 / 26.0 KiB |
| update-one | 50 | 50 ms | 2.21 s | 2.35 s | 50 / 50 | 26.0 / 26.0 KiB |
| add-one | 50 | 50 ms | 2.44 s | 2.34 s | 52 / 51 | 31.3 / 30.8 KiB |
| cold | 100 | 100 ms | 15.84 s | 12.95 s | 200 / 100 | 537.0 / 485.9 KiB |
| clean-ci | 100 | 100 ms | 15.84 s | 12.72 s | 200 / 100 | 537.0 / 485.9 KiB |

A cold cache now opens one connection per repository instead of two. Scenarios with every
mirror in place (`warm`, `update-one`) still list the tags of every package with
`ls-remote`, so they are unchanged within the noise; at 50 packages their time is the five
levels of the graph, each a round of listings. The generated graphs have one commit per
version, so the bytes barely move here.

A separate run measured the history a mirror no longer receives: one package with 300
commits and 10 releases (8.2 MiB of objects upstream), served at 50 ms through the same
kind of proxy, the cache size measured with `du`.

| Step | Before | After |
| :-- | --: | --: |
| Cold `ingot lock`, mirror size | 8.3 MiB | 5.7 MiB |
| Cold `ingot lock`, wall clock | 0.76 s | 0.55 s |
| 30 more commits and a release upstream, project raised to it: mirror growth | 756 KiB | 156 KiB |
| Same, wall clock | 0.72 s | 0.63 s |

A cold mirror still receives the snapshot of every tag; with many releases whose trees
differ a lot, that is most of the repository. A commit fetched later is only its snapshot.

## ADR-0011 budgets

| Budget | Target | v0.2.0 | Main at `1ba82da` | Status |
| :-- | :-- | :-- | :-- | :-- |
| `ingot --version`, native image | 50 ms | No native image yet. On the JVM, `--version` takes 38 ms (median of 10, informal timing outside the harness) | Not measured | Not measurable |
| No-op `lock --locked`, 50 packages, warm | 100 ms native, 400 ms JVM | 6.94 s at 0 ms, 17.55 s at 50 ms | 109 ms at 0 ms, 127 ms at 50 ms (p95 429 ms) | JVM budget met on main, not in v0.2.0; native not measurable |
| One dependency changed, 50 packages, 50 ms | 1 s | `update-one` 18.03 s | 27.27 s (noisy run); 2.21 s with ING-28, 2.35 s with ING-29 | Not met |
| Cold, 100 packages, depth 5, 100 ms | 3 s | 74.24 s | 87.50 s (noisy run); 15.84 s with ING-28, 12.95 s with ING-29 | Not met |
| Three projects sharing dependencies, disk | 1.2 times one project | 1.013 | 1.013 at 100 packages, 1.129 at 10 | Met |

The remaining time budgets need the rest of the planned architecture work. Parallel
resolution (ING-28) and minimal fetch (ING-29) are measured above. What is left is that a
command which has to resolve still lists the tags of every package, one level of the graph
after another, so that a change to one dependency contacts every other package.

## Noise and limits

- **Developer laptop.** Other applications were running; there is no CPU pinning,
  frequency control or isolation. Part of the baseline ran while another job was writing
  to the same disk, which likely explains outliers such as `update-one` at 500 packages
  (p95 113.78 s against a median of 55.10 s). Medians are more trustworthy than p95 here.
- **Few runs.** Cells with 3 runs show a range, not a distribution. Cells with 10 runs give
  a stable median; their p95 is the slowest run.
- **Two sessions.** The baseline ran in two sessions on 2026-11-29 and 2026-11-30 with the
  same measured code; the second session only added the clean-up of each graph after its
  runs.
- **Loopback `git://`.** Real hosts add TLS and authentication round trips per connection,
  and bandwidth limits. With the same round trip, real numbers would be higher, not lower.
- **Peak RSS** is the largest single process (the JVM); git child processes are not added.
- **Cache size** is the sum of file sizes, not allocated blocks.
- The raw JSON files were local and are not in the repository; rerun `scripts/bench.sh` to
  produce new ones.
