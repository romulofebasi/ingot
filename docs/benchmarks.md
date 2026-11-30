# Benchmarks

Speed is one of Ingot's claims, so it is measured from the first version
([ADR-0011](adr/0011-performance-budgets-and-benchmarking.md)). This page describes the
harness in `ingot-bench`, how to run it, the pull request gate and the recorded history
(ING-26), the v0.2.0 baseline and a first run on a later `main`.

Comparisons with Maven and Gradle (ING-25) build on this harness and are not part of it yet.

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

## Pull request gate

ADR-0011 rule 3 fails a pull request that makes the `no-op` or `warm` scenario more than
10% slower. The `Bench gate` workflow (`.github/workflows/bench-gate.yml`) runs
`scripts/bench-gate.sh`:

1. It builds `ingot` from the pull request (the merge commit GitHub tests) and from its base
   commit (exported with `git archive`, no worktree), in the same job.
2. It measures both with the head's harness on **the same runner, interleaved**: round 1
   runs base then head, round 2 head then base, and so on for 5 rounds. Each round is one
   `ingot-bench` invocation: `warm` and `no-op`, 10 packages, 0 ms latency, 1 discarded
   warmup and 3 measured runs per cell.
3. `Compare` (`ingot-bench`, `br.com.febasi.ingot.bench.report.Compare`) pools the 15
   measured runs of each side per cell and compares the **medians**. A cell is a regression
   only when the head median is **more than 10% and more than 25 ms** above the base median.
4. When the first comparison fails, 4 more interleaved rounds run and the comparison is
   repeated over all 9 rounds (27 runs per side). Only that result fails the check.

The report is written to the job summary, and the raw `ingot.bench/1` files of every round
are uploaded as the `bench-gate-<attempt>` artifact. The check always reports: when a pull request
changes nothing that can affect the measured command (runtime sources of `ingot-core`,
`ingot-cli` and `ingot-bench`, the build, `scripts/bench*` or the gate workflow itself), it
passes without building, like the CI gate does for documentation. It takes about 3 to 5
minutes on a hosted runner, most of it the two builds.

Run it locally with `sh scripts/bench-gate.sh` (against `origin/main`) or
`sh scripts/bench-gate.sh --base <rev>`; passing the current commit as the base measures the
noise of the machine (an A/A run). From the Actions tab, the workflow's `base` input does
the same on a hosted runner.

### Noise and the two limits

GitHub-hosted runners are shared virtual machines: CPU model, neighbours and disk vary
between jobs and over the length of a job. ADR-0011 asked for a stable runner; there is no
self-hosted runner (it is paid infrastructure without an owner decision), so the gate
removes the runner from the comparison instead of trusting it:

- **Same job, same machine.** Base and head never run on different runners, so a slow
  runner slows both sides.
- **Interleaved rounds.** Drift during the job (thermal state, a neighbour starting, the
  page cache filling) spreads over both sides instead of landing on whichever ran second.
- **Medians of pooled runs.** One run that hits a pause cannot move the median; it takes
  half of the runs.
- **A minimum absolute delta.** `no-op` is dominated by the start of a JVM: about 100 ms
  on a laptop, 150 to 260 ms on hosted runners. A 10% threshold alone would fail a pull
  request on 15 to 26 ms there, which single rounds exceed routinely (below). Requiring more
  than 25 ms as well keeps a percentage rule meaningful for short scenarios. For `warm`
  (600 to 850 ms on hosted runners), 10% is well above 25 ms and the threshold decides.
- **Confirmation rounds.** A failure must survive more data before it blocks.

A/A data from the first runs of this gate (pull request #56, which changes neither
`ingot-core` nor `ingot-cli`, so both sides build the same command), 10 packages at 0 ms:

| Run | `no-op` base | `no-op` head | Change | `warm` base | `warm` head | Change |
| :-- | --: | --: | --: | --: | --: | --: |
| 1 | 255.2 ms | 253.0 ms | -0.9% | 818.5 ms | 840.2 ms | +2.7% |
| 2 | 156.4 ms | 152.3 ms | -2.6% | 594.3 ms | 586.2 ms | -1.4% |
| 3 | 252.8 ms | 248.6 ms | -1.7% | 821.3 ms | 827.3 ms | +0.7% |
| 4 | 197.8 ms | 196.1 ms | -0.9% | 715.5 ms | 707.5 ms | -1.1% |

- Between runners, the same build differs by up to 63% (`no-op` 156 against 255 ms): a
  comparison across jobs, or against a stored baseline, could not hold a 10% rule.
- Inside a job, pooled over 15 runs per side, identical builds stayed within 2.7% and
  22 ms. That is the margin the limits leave: about 4 times on `warm` and on `no-op`.
- Single rounds of 3 runs (runs 1 and 4, 10 round pairs) ranged from -35.9% to +11.4% on
  `no-op` and -4.0% to +5.3% on `warm`; one `no-op` round was 11.4% and 29 ms slower, a
  false failure if the gate compared one round. Pooling and interleaving are what make the
  gate usable on hosted runners.

The same pull request carried a deliberate slowdown in one commit, reverted in the next:
`Main.main` spun for 50 ms before doing anything. The gate failed it, and the
confirmation rounds kept the failure:

| Rounds | `no-op` base | `no-op` head | Change | `warm` base | `warm` head | Change |
| :-- | --: | --: | --: | --: | --: | --: |
| 5 | 206.1 ms | 241.0 ms | +16.9%, regression | 703.1 ms | 745.3 ms | +6.0%, within noise |
| 9 | 199.1 ms | 241.2 ms | +21.1%, regression | 703.1 ms | 740.5 ms | +5.3%, within noise |

The 50 ms showed as 35 to 42 ms: part of the spin overlaps work the JVM does on other
threads at start-up. On `warm` the same slowdown is 5% to 6% and passes, as the 10%
rule intends.

The trade-off, stated plainly:

- **False positives** (a pull request blocked by noise) need the medians of 15 runs per
  side to drift apart by more than 10% and 25 ms, and then still by that much over 27 runs.
  The A/A data above puts that at about four times the largest difference observed. It
  is not impossible: a runner whose neighbour starts a heavy job halfway through can still
  do it, and rerunning the job is then the remedy.
- **False negatives** (a real regression that passes): a slowdown of 10% or less, or of
  25 ms or less, passes by design. On `no-op` at 150 to 260 ms that means a regression of
  up to 25 ms (10% to 17%) passes the gate. Larger graphs and real latency are not in the gate,
  so a change that is slow only with many packages or with round trips passes too. Those
  are caught by the history (below): its weekly runs give a trend, and the budgets in
  ADR-0011 are checked against it, not against the gate.
- Changing the limits is a trade between the two: a lower minimum delta catches smaller
  `no-op` regressions and fails more pull requests on noise. The A/A data decides; change
  the limits by amending ADR-0011 with new data.

## History

The `Bench history` workflow (`.github/workflows/bench-history.yml`) runs
`scripts/bench.sh` with sizes 10 and 50, latencies 0 and 50 ms, every scenario, 5 runs and
1 warmup per cell, and the JMH suite (one fork, 2 warmup and 3 measured iterations of 1 s),
on a hosted runner:

- **nightly**, skipped when the commit on `main` is already recorded;
- **weekly**, always, so repeated runs of one commit show the noise of the runner;
- on every **version tag**;
- **manually**, as a dry run by default: it builds the page and uploads it as an artifact
  without pushing.

`scripts/bench-publish.sh` records each run on the **`bench-results`** branch, which holds
data only and shares no history with `main` (nothing is ever committed to `main`). Only
this job has `contents: write`, with the default `GITHUB_TOKEN`.

```text
bench-results
  runs/<UTC stamp>-<short commit>/scenarios.json   ingot.bench/1
  runs/<UTC stamp>-<short commit>/jmh.json         JMH's JSON
  runs/<UTC stamp>-<short commit>/meta.json        trigger, ref, commit, workflow run
  index.html                                       history page
  README.md                                        latest change per cell
```

`HistoryPage` (`ingot-bench`) rebuilds `index.html` and `README.md` from every recorded run
on each push. The page is one self-contained HTML file: inline CSS and SVG, no script and no
external resource, one small chart of the median per scenario cell and one per JMH
benchmark, with each point's commit in its tooltip. GitHub renders `README.md` when you
open the branch; download `index.html` (or the `bench-history-<attempt>` artifact of a run) to see
the charts. Once the repository is public, the branch can be served by GitHub Pages as is.

Hosted runners differ between runs, so the history shows trends, not exact comparisons:
read a step in a chart together with the weekly same-commit runs around it, and confirm a
suspected regression with `scripts/bench-gate.sh --base <older commit>`, which measures
both commits on one machine.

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

## Content-addressed store (ING-31)

Before is `main` at `2ce0e13`; after is the same plus the store ([store.md](store.md)). Same
laptop on 2026-11-30, JDK 25.0.5.1, APFS. Every number below includes the start of a JVM per
command.

**What the harness can and cannot show.** In `shared-3`, three projects already share their
trees through `$INGOT_HOME/src` (1.013 times one project at 100 packages, 1.129 at 10), so the
store has little left to save there. The generated graphs also write the version into every
source file, so no two versions share a file. And the cache size the harness reports is the
sum of file sizes: since ING-31 it counts a hard-linked inode once, but a copy-on-write clone
cannot be told from a copy through the JDK, so on APFS a cloned tree counts in full on top of
its store entries. Physical use was therefore measured with a separate script on a
dedicated APFS volume (a 200 MiB sparse disk image), reading `df` before and after.

**Disk, ten versions of one package.** One package of 200 Java files of 2.3 KiB plus
`ingot.toml`; each release changes 10 files (5%). Ten projects in one home, each locking a
different version. Physical use of the volume after the ten locks, without the mirror
(224 KiB), median of two runs:

| `INGOT_STORE_LINK` | Physical | First version alone | `du -sk src` |
| :-- | --: | --: | --: |
| before (0.2 layout) | 8.8 MiB | 0.9 MiB | 7.9 MiB |
| `copy` | 8.8 MiB | 0.9 MiB | 7.9 MiB |
| `clone` (`auto` on APFS) | 2.2 MiB | 1.1 MiB | 7.9 MiB |
| `hardlink` | 2.0 MiB | 1.1 MiB | 1.1 MiB |

Ten versions take a quarter of the disk. The store itself holds 1.1 MiB, one copy of the first
tree and 9 times 10 changed files at one 4 KiB block each; a clone adds about 0.5 KiB of
metadata per file, which is the difference between `clone` and `hardlink`. A single version
costs about 20% more than before, the entry plus the clone's metadata. `du` sees a hard link
once but cannot see a clone, so it reports the full size of a cloned tree.

**Time to write a tree.** One package of 1,001 files, `ingot lock --locked` with the mirror
in place and the tree deleted, so the tree is extracted and hashed; 7 runs, median:

| `INGOT_STORE_LINK` | Store empty | Store holds every file | No-op afterwards |
| :-- | --: | --: | --: |
| before | 338 ms | 311 ms | 105 ms |
| `copy` | 287 ms | 314 ms | 95 ms |
| `clone` | 562 ms | 381 ms | 94 ms |
| `hardlink` | 670 ms | 519 ms | 94 ms |

Before and with `copy` there is no store, so the middle column is just a second extraction.

Per file on APFS (2.3 KiB, 2,000 files, Java): creating a file and setting its mode takes
about 90 us, a clone with its mode about 170 us, a hard link about 260 us, reading a file
back about 30 us. A clone is not cheaper than writing a small file, and a new file now costs
an entry and a clone, so writing a tree of new files takes about 0.25 ms more per file. A tree
whose files are already in the store costs about 0.07 ms more per file (each reused entry is
read and compared before it is cloned). `copy` creates files with their final mode instead of
setting it afterwards, which is why it is not slower than before. The no-op path does not
touch the store.

**The scenarios, before and after.** `scripts/bench-gate.sh` with `cold`, `warm`, `no-op` and
`shared-3`, 10 packages, 0 ms, 3 interleaved rounds of 3 runs after one warmup, on APFS
(`auto` clones):

| Scenario | Before | After | Change |
| :-- | --: | --: | --: |
| cold | 1193 ms | 1254 ms | +5.1% |
| warm | 642 ms | 694 ms | +8.1% |
| no-op | 86.9 ms | 90.5 ms | +4.1% |
| shared-3 | 2512 ms | 2697 ms | +7.3% |

All within the gate's limits. `warm` and `no-op` do not write trees, so their difference is
within what 9 runs per side resolve. On the Linux runners of the gate, `auto` copies and the
store is not used. The `shared-3` disk ratio went from 1.129 to 1.145 in logical bytes (clones
counted in full); the ADR-0011 budget of 1.2 is still met by that upper bound.

**Fallback.** On a FAT32 volume (no hard links), `INGOT_STORE_LINK=hardlink` printed one
warning, `cannot hard-link files from the store ... Operation not supported; Ingot copies
them instead`, and copied every file. (On FAT, macOS adds `._` files next to every file Ingot
writes, so `--verify` fails there with and without the store; that predates ING-31.)

## Binary mode (ING-32)

Gradle builds of a generated graph in source and binary mode
([gradle-plugin.md](gradle-plugin.md#binary-mode)), measured by
`BinaryModeMeasurement` in `ingot-gradle-plugin`, which is skipped unless `INGOT_MEASURE=1`:

```console
$ INGOT_MEASURE=1 INGOT_MEASURE_PACKAGES=30 INGOT_MEASURE_CLASSES=40 \
    ./gradlew :ingot-gradle-plugin:test --tests '*BinaryModeMeasurement' --rerun --no-configuration-cache -i
```

(`--no-configuration-cache` makes the outer build pass the `INGOT_MEASURE_*` variables of
this invocation to the test JVM instead of the ones its cached configuration recorded.)

The graph: package `i` requires `i+1` and `i+2`, so it has diamonds; each package holds
`INGOT_MEASURE_CLASSES` classes of ten small methods, one of which calls the next package.
A consumer requires `p0` and so the whole graph. Each run uses a fresh Ingot home whose
mirrors and trees a first project already fetched (in source mode, without compiling), so
the scenarios differ only in compiling and configuring. Gradle TestKit with a warm daemon,
the configuration cache on and the build cache off:

| Scenario | What runs |
| :-- | :-- |
| cold | `compileJava`, the first build of a project |
| warm | `clean compileJava` in the same project afterwards |
| second project | `compileJava`, the first build of another project with the same dependencies |

Laptop (Apple M3 Pro, 11 cores, JDK 25.0.5.1 for the daemon), 2026-11-30, median of 3 runs,
milliseconds:

| Graph | Mode | cold | warm | second project |
| :-- | :-- | --: | --: | --: |
| 12 packages, 20 classes each | source | 1578 | 507 | 1542 |
| 12 packages, 20 classes each | binary | 1436 | 91 | 1159 |
| 30 packages, 40 classes each | source | 4592 | 1496 | 4204 |
| 30 packages, 40 classes each | binary | 3916 | 103 | 2686 |

What the numbers say:

- **A second project compiles nothing.** Its first build in binary mode takes 2.7 s against
  4.2 s in source mode at 30 packages; what is left is resolution (a new project has no lock,
  so every repository is asked for its tags) and configuring the build. The acceptance check
  itself, that no package is compiled again, is the functional test
  `BinaryModeTest.aSecondProjectReusingADependencyDoesNotCompileItAgain`, which compares the
  jars' inodes and times.
- **A warm rebuild is flat.** `clean compileJava` costs about 0.1 s whatever the graph size,
  because `clean` no longer removes the dependencies' classes: they are not in the project.
  In source mode it grows with the graph (1.5 s at 30 packages).
- **Cold is a little faster too** (15% at 30 packages), most likely because one in-process
  `javac` call per package replaces configuring and scheduling a Gradle project and its tasks
  per package; this was not broken down further.
- These numbers come from small generated sources on one machine, with the noise described
  below; they show the shape, not what a real graph gains.

## ADR-0011 budgets

| Budget | Target | v0.2.0 | Main at `1ba82da` | Status |
| :-- | :-- | :-- | :-- | :-- |
| `ingot --version`, native image | 50 ms | No native image yet. On the JVM, `--version` takes 38 ms (median of 10, informal timing outside the harness) | Not measured | Not measurable |
| No-op `lock --locked`, 50 packages, warm | 100 ms native, 400 ms JVM | 6.94 s at 0 ms, 17.55 s at 50 ms | 109 ms at 0 ms, 127 ms at 50 ms (p95 429 ms) | JVM budget met on main, not in v0.2.0; native not measurable |
| One dependency changed, 50 packages, 50 ms | 1 s | `update-one` 18.03 s | 27.27 s (noisy run); 2.21 s with ING-28, 2.35 s with ING-29 | Not met |
| Cold, 100 packages, depth 5, 100 ms | 3 s | 74.24 s | 87.50 s (noisy run); 15.84 s with ING-28, 12.95 s with ING-29 | Not met |
| Three projects sharing dependencies, disk | 1.2 times one project | 1.013 | 1.013 at 100 packages, 1.129 at 10; 1.145 at 10 with the store (ING-31), logical bytes | Met |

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
- **Cache size** is the sum of file sizes, not allocated blocks. Since ING-31 a hard-linked
  file counts once; a copy-on-write clone counts in full, so on APFS the reported size of a
  store-backed cache is an upper bound ([content-addressed store](#content-addressed-store-ing-31)).
- The raw JSON files were local and are not in the repository; rerun `scripts/bench.sh` to
  produce new ones.
