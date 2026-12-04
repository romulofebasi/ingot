# Benchmarks

Speed is one of Ingot's claims, so it is measured from the first version
([ADR-0011](adr/0011-performance-budgets-and-benchmarking.md)). This page describes the
harness in `ingot-bench`, how to run it, the pull request gate and the recorded history
(ING-26), the v0.2.0 baseline and a first run on a later `main`, and the
[comparison with Maven and Gradle](#comparison-with-maven-and-gradle) (ING-25), speed and
setup cost, and the [language review](#language-review-ing-35) against the budgets (ING-35).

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

## Cache directories (ING-33)

A clean CI run in binary mode, with an empty Ingot home, cold and with the
[cache directory](cache.md) of an earlier run, measured by `CacheTransportMeasurement` in
`ingot-gradle-plugin` on the graph of [binary mode](#binary-mode-ing-32), skipped unless
`INGOT_MEASURE=1`:

```console
$ INGOT_MEASURE=1 INGOT_MEASURE_PACKAGES=30 INGOT_MEASURE_CLASSES=40 \
    ./gradlew :ingot-gradle-plugin:test --tests '*CacheTransportMeasurement' --rerun --no-configuration-cache -i
```

| Scenario | What runs |
| :-- | :-- |
| cold | `compileJava -Pingot.locked=true` in a fresh checkout with an empty home: every package is fetched from its repository and compiled |
| warm cache directory | `store import --trust-outputs` of a cache directory exported (with `--prune`) by an earlier run, with the default check (one output drawn at random compiled again, with the imported packages it compiles against), then the same build with the repositories moved away, so nothing can be fetched |

The import runs in the test JVM through the core API, so the CLI's JVM start (about 0.2 s) is
not included. Laptop (Apple M3 Pro), 2026-11-30, warm Gradle daemon, median of 3 runs,
milliseconds:

| Graph | Cache directory | cold | warm: import | warm: build | warm: total |
| :-- | --: | --: | --: | --: | --: |
| 12 packages, 20 classes each | 727 KiB | 2409 | 487 | 138 | 601 |
| 30 packages, 40 classes each | 3455 KiB | 6778 | 1789 | 185 | 1974 |

- **The acceptance holds**: with the warm cache directory the build asks no git host (the
  repositories are gone) and compiles no package. The functional test
  `CacheTransportBuildTest` checks the same with the jars' inodes and times.
- **Import is hashing and the check.** Every source file is hashed when its entry is verified
  and again as it is written into the store. The default check compiles one package drawn at
  random and, so that no compile reads a jar from the cache, every imported package it compiles
  against. In this graph package `i` compiles against every package after it, so the check
  compiles half the graph on average; that is most of the import time at 30 packages. A graph
  with a flatter closure costs less; `--check-outputs 0` leaves only the hashing. Before the
  security review the check compiled the sample against the cache's jars, and the import took
  244 ms and 783 ms.
- The build is the configuration and the consumer's own compile.
- Exporting took 154 ms and 347 ms. The compression of the archive is the CI cache's; Ingot's
  choice not to compress is measured in [cache.md](cache.md#compression).

## Settled packages (ING-40)

Before is `main` at `487b21a`; after is the same plus ING-40
([settled packages](lockfile.md#settled-packages)). Same laptop (Apple M3 Pro, 11 cores,
JDK 25.0.5, git 2.50.1) on 2026-11-30, 3 runs per cell after one warmup, default
`INGOT_JOBS` (8), both builds measured back to back in one session with the same harness.
`update-one` raises one direct dependency to a version nobody required before; `add-one`
adds one dependency that is not cached.

| Scenario | Packages | Latency | Before | After | Connections before / after | Transferred before / after |
| :-- | --: | --: | --: | --: | --: | --: |
| update-one | 10 | 0 ms | 537 ms | 452 ms | 10 / 1 | 5.2 KiB / 533 B |
| add-one | 10 | 0 ms | 638 ms | 526 ms | 11 / 1 | 10.0 / 4.8 KiB |
| update-one | 10 | 50 ms | 1.15 s | 556 ms | 10 / 1 | 5.2 KiB / 533 B |
| add-one | 10 | 50 ms | 1.30 s | 724 ms | 11 / 1 | 10.0 / 4.8 KiB |
| update-one | 50 | 0 ms | 999 ms | 828 ms | 50 / 1 | 26.0 KiB / 533 B |
| add-one | 50 | 0 ms | 1.04 s | 1.10 s | 51 / 1 | 30.8 / 4.8 KiB |
| update-one | 50 | 50 ms | 2.20 s | 893 ms | 50 / 1 | 26.0 KiB / 533 B |
| add-one | 50 | 50 ms | 2.34 s | 1.11 s | 51 / 1 | 30.8 / 4.8 KiB |

A first baseline run earlier the same day gave the same before numbers within 8%
(`update-one` at 50 packages and 50 ms: 2.19 s).

- **One connection instead of one per package.** Only the changed package is read from its
  host: one `ls-remote` for `update-one` (the new version's commit is already in the mirror,
  which holds every tag it was created with), and the one `fetch` that creates the mirror
  for `add-one`. Every other package is answered from the lock and its mirror.
- **Latency no longer multiplies.** Before, each of the five graph levels waited for a round
  of listings, so 50 ms of latency added 1.2 s at 50 packages. After, it adds 65 ms to
  `update-one` and 15 ms to `add-one`.
- **What is left is local.** At 50 packages the command still runs about 180 local git
  processes: per settled repository a `for-each-ref` and a `cat-file --batch-check` to read
  and check its cached tags, and one `cat-file` per manifest read (most packages have two
  required versions), level after level, plus the JVM start. That is why `update-one` takes
  828 ms even at 0 ms, against about 110 ms for the no-op fast path, and why `add-one` at 0
  ms did not improve (the 50 `ls-remote` calls it saves are cheap on loopback; it creates
  and materializes one new mirror on the critical path). Reading every manifest of one
  repository and level in one `cat-file --batch` process is the next lever; it is not part
  of this change.

## ADR-0011 budgets

| Budget | Target | v0.2.0 | Main at `1ba82da` | Status |
| :-- | :-- | :-- | :-- | :-- |
| `ingot --version`, native image | 50 ms | No native image yet. On the JVM, `--version` takes 38 ms (median of 10, informal timing outside the harness) | Not measured | Not measurable |
| No-op `lock --locked`, 50 packages, warm | 100 ms native, 400 ms JVM | 6.94 s at 0 ms, 17.55 s at 50 ms | 109 ms at 0 ms, 127 ms at 50 ms (p95 429 ms) | JVM budget met on main, not in v0.2.0; native not measurable |
| One dependency changed, 50 packages, 50 ms | 1 s | `update-one` 18.03 s | 27.27 s (noisy run); 2.21 s with ING-28, 2.35 s with ING-29; 893 ms with ING-40 | Met with ING-40 (3 runs, one laptop) |
| Cold, 100 packages, depth 5, 100 ms | 3 s | 74.24 s | 87.50 s (noisy run); 15.84 s with ING-28, 12.95 s with ING-29; 9.87 s with ING-56 (4.84 s at `INGOT_JOBS=32`) | Not met ([cold budget](#the-cold-budget)) |
| Three projects sharing dependencies, disk | 1.2 times one project | 1.013 | 1.013 at 100 packages, 1.129 at 10; 1.145 at 10 with the store (ING-31), logical bytes | Met |

Parallel resolution (ING-28), minimal fetch (ING-29) and settled packages (ING-40) are
measured above. Since ING-40 a change to one dependency reads only that package's host;
the remaining cost of that scenario is local git processes. The cold budget still needs one
connection per repository and level of the graph, which ING-40 does not change: a cold
cache has no lock entries or mirrors to answer from.

Every budget was measured again for v0.7.0, on the JVM and as a native image, in the
[language review](#language-review-ing-35) below.

## Language review (ING-35)

[ADR-0010](adr/0010-implementation-language.md) keeps Ingot in Java with a native image and
asks, at v0.7.0, whether a budget is missed and whether another language would meet it. This
section measures every ADR-0011 budget on `main` at `175c77d` (reported version 0.6.0, clean
tree) with the JVM launcher and the native binary, takes apart the budget that is missed, and
records the decision.

**These numbers come from a developer laptop, not from the ADR-0011 reference machine.**

| | |
| :-- | :-- |
| Machine | Apple M3 Pro, 11 cores, 36 GiB, macOS 26.5.1, internal SSD, on AC power |
| Load | Other agents' builds ran on the same machine: load average 4 to 22 during the runs. Rounds measured back to back are compared; numbers from different moments are not |
| JVM | Eclipse Adoptium 25.0.5.1+2 (the Gradle toolchain), for the JVM launcher and the harness |
| Native | GraalVM CE 25.6.5.1+2.1 (Java 25.0.5.1), `./gradlew :ingot-cli:nativeCompile` with default flags (no `-march=compatibility`), 27.6 MiB |
| git | 2.50.1 (Apple Git-155), `/usr/bin/git` unless stated |
| Date | 2026-11-30 |

The scenarios ran through `ingot-bench`, once with `--ingot ingot-cli/build/install/ingot/bin/ingot`
and once with `--ingot ingot-cli/build/native/nativeCompile/ingot`, default `INGOT_JOBS` (8)
unless stated. `ingot --version` was timed outside the harness (3 discarded runs, then n runs).
Three extra instruments, used only to take the cold scenario apart and never for the budget
numbers: a `git` wrapper first on `PATH` that logs every git process Ingot starts (start, end,
subcommand, CPU), which makes a run slower, so traced runs give counts and shapes, not times;
`/usr/bin/time -p` around `ingot`, for the CPU of Ingot and its git children together; and `ps`
sampled every 20 ms, for the CPU of the Ingot process alone.

### Budgets

Median (p95, the slowest run when n is below 20), n runs after one discarded warmup.

| Budget | Target | JVM launcher | Native | Met |
| :-- | :-- | --: | --: | :-- |
| `ingot --version` | 50 ms native | 55.7 ms (63.9 ms), n = 50 | 5.3 ms (6.4 ms), n = 100 | Yes |
| No-op `lock --locked`, 50 packages, warm, 0 ms | 100 ms native, 400 ms JVM | 114 ms (144 ms), n = 10 | 26 ms (49 ms), n = 10 | Yes |
| Same, 50 ms | 100 ms native, 400 ms JVM | 209 ms (1.40 s), n = 10; 111 ms (112 ms), n = 5, twice | 17 ms (52 ms), n = 10; 11 and 13 ms (13 ms), n = 5 | Yes |
| One dependency changed (`update-one`), 50 packages, 50 ms | 1 s | 1.29 s (1.50 s), n = 10; 888 ms (902 ms) and 901 ms (941 ms), n = 5 | 983 ms (1.07 s), n = 10; 716 ms (738 ms) and 757 ms (850 ms), n = 5 | Yes, with little margin; the JVM missed it in the busiest session |
| Cold, 100 packages, depth 5, 100 ms | 3 s | 12.52 s (12.66 s), n = 5 | 12.06 s (12.34 s), n = 5 | No, by a factor of 4 |
| Three projects sharing their dependencies (`shared-3`, 50 packages), disk | 1.2 times one project | 1.029, n = 3 | 1.029, n = 3 | Yes |

The first figure of each 50 ms row comes from a session at load average 17 to 20; the
others from two alternated JVM and native rounds at load average 10 to 12. The no-op p95 of
1.40 s on the JVM is one run of ten during the busy session; the other nine took 160 to
512 ms, seven of them under 240 ms. `update-one` opens one connection, the no-op none, as with ING-40. The 50 ms rows
are the noisiest cells of the review: their spread between sessions (888 ms to 1.29 s on
the JVM) is larger than the margin to the budget.

### Where the time goes

**Start-up is not the problem any more.** The native binary starts in 5 ms and runs the
no-op in 11 to 26 ms, against 56 ms and about 110 ms on the JVM. Both meet their budgets.

**`update-one` is local git processes.** The traced run starts 180 git processes (129
`cat-file`, 49 `for-each-ref`, 1 `ls-tree`, 1 `ls-remote`) and makes one connection. Git
processes are running for all but about 0.1 s between the first and the last, with 4 at
once on average. Ingot's own process uses 0.21 s of CPU per run native and 0.65 s on the JVM
(the JIT), and at 0 ms the native and JVM medians are the same within the noise (913 ms and
886 ms). What changes the result is the cost of starting git:

| `git --version`, median of 50 | |
| :-- | --: |
| `/usr/bin/git` (the Xcode command line shim, which runs `xcrun` to find git) | 13.8 ms |
| The same git binary run directly (`$(xcrun -f git)`) | 3.4 ms |

| Native `update-one`, 50 packages, n = 10, back to back | 0 ms | 50 ms | CPU of Ingot and git, per run |
| :-- | --: | --: | --: |
| git through `/usr/bin/git` | 630 ms | 711 ms | 1.18 s user, 1.90 s sys |
| git run directly | 250 ms | 354 ms | 0.50 s user, 0.65 s sys |

On macOS with Apple's git, about 60% of `update-one` is the shim. A git from Homebrew or on
Linux has no shim; that setup was not measured here.

**Cold is git processes and round trips, level by level.** A cold resolution of 100 packages
starts 906 git processes: per repository one `init --bare`, one `fetch` (one connection, 100
in total), one `for-each-ref`, one `ls-tree` and about five `cat-file` (manifests, the
commit checks and the `--batch` read of the tree). The fetches go level by level: 5 levels of
20 packages, and with 8 jobs each level is 3 waves of fetches (8, 8 and 4), 15 waves in all.
The traced native run (12.85 s, slower than untraced because of the wrapper):

| Part | Time | Evidence |
| :-- | --: | :-- |
| Resolution: 15 waves of `init` and `fetch`, then the level's `for-each-ref` and manifest reads | 11.3 s | Fetch starts at 0, 0.8, 1.6, 2.2, 3.0 s and so on, 0.6 to 0.8 s apart; last fetch ends at 11.3 s |
| Materialization: `ls-tree` and `cat-file --batch` per package, files written and hashed | 1.2 s | First `ls-tree` at 11.6 s, last git process at 12.8 s |
| Time with no git process running | 0.14 s | Gaps between the first and last git process |

A fetch costs about 3.6 round trips in this harness: sequentially (`INGOT_JOBS=1`, 10
packages), its median is 69 ms at 0 ms and 425 ms at 100 ms. The proxy delays the git
protocol exchanges but not the TCP handshake. With 8 jobs the median fetch takes 702 ms at
100 ms, and with 32 jobs 1.17 s: concurrent fetches slow each other down on this machine.

| Cold, 100 packages, native | 0 ms | 100 ms |
| :-- | --: | --: |
| 8 jobs, `/usr/bin/git` (the budget row) | | 12.06 s (12.34 s), n = 5 |
| 8 jobs, git run directly | 5.32 s (5.39 s), n = 3 | 10.61 s (10.68 s), n = 3 |
| 1 job, git run directly | 10.85 s (10.86 s), n = 3 | |
| 32 jobs, `/usr/bin/git` | | 8.30 s (8.35 s), n = 3 |
| 32 jobs, git run directly | 5.97 s (6.13 s), n = 3 | 7.17 s (7.30 s), n = 3 |

The CPU of Ingot and its git children, git run directly, at 0 ms: 2.7 s user and 5.7 s
system with 1 job, 3.6 s user and 31 s system with 8 jobs. At 100 ms with 8 jobs it is
3.9 s user and 31 s system. Running git processes concurrently multiplies their kernel time
on this machine, so even with no added latency the scenario takes 5.3 s, above the budget,
and 32 jobs do not beat 8 at 0 ms. Turning git's `fsync` off changed nothing (5.70 s against
5.66 s); where the kernel time goes was not taken further. The `git daemon` that serves the
harness runs on the same machine, so its processes compete for the same cores.

Ingot's own process, the part a different language could change, used 1.8 s of CPU per cold
run native and 2.6 s on the JVM (12 to 13 s of wall clock), much of it starting 906
processes. The whole difference between the two runtimes is 0.46 s of wall clock (12.52 s
against 12.06 s).

**The floor.** Resolution cannot read a level's manifests before the previous level is
fetched, so depth 5 means at least 5 fetches in a row: at 3.6 round trips each, 1.8 s of the
3 s at 100 ms in this harness, before any local work. Against a real HTTPS host each fetch
also pays the TCP and TLS handshakes and the smart HTTP requests, at least two more round
trips (an estimate, not measured), so the floor would be about 2.8 s and the budget out of
reach for a level-by-level resolution with one connection per repository and level.

### Decision

Ingot stays in Java with a native image; no Rust prototype was built and ADR-0010 is amended,
not superseded.

- The budgets that depend on the runtime (`--version`, the no-op) are met by the native image
  with a factor of 4 to 9 to spare, and the no-op by the JVM too.
- The missed budget, cold, is spent in git processes and round trips. Ingot's own code is
  1.8 s of CPU out of more than 30 s for the process tree, and changing the runtime from the
  JVM to native moved the wall clock by 4%. A Rust frontend that still runs system git
  (ADR-0005) starts the same 906 processes and waits for the same 15 waves of fetches.
- ADR-0010 asks for a prototype only if the data shows Ingot's own start-up or CPU dominating
  a missed budget. It does not.

What would move the cold scenario is architectural: fewer git processes per package, not
paying the `xcrun` shim per process, and fewer round trips on the critical path. Those are
proposed as follow-up issues in the pull request of ING-35, along with a proposed
clarification of the cold budget in ADR-0011; neither is decided here.

## The macOS git shim (ING-57)

Since ING-57, when the git on `PATH` is the `/usr/bin/git` shim, Ingot runs the git the shim
would run, found once per process and checked ([security.md](security.md#the-git-binary)).
Measured on the machine of the [language review](#language-review-ing-35) (Apple M3 Pro, macOS
26.5.1, git 2.50.1 Apple Git-155 from Xcode), on 2026-12-02, `main` at `858986f` plus this
change, with the JVM launcher. Load average 2 to 12 during the runs; other builds ran on the
same machine.

| Process, median of 50 after 3 discarded, two rounds | |
| :-- | --: |
| `/usr/bin/git --version` (the shim) | 11.1 and 10.8 ms |
| The same git run directly | 3.6 and 3.4 ms |
| `/usr/bin/xcrun --find git`, once per process | 6.9 and 7.0 ms |
| `/usr/bin/xcode-select -p`, once per process | 2.5 and 2.5 ms |

So the choice costs about 10 ms once, paid on the first git process of a command, and saves
about 7.5 ms on every git process after it.

`sh scripts/bench.sh --scenarios-only --runs 10 --warmup 1 --sizes 10,50 --latencies 0,50
--scenarios no-op,update-one`, once with `INGOT_GIT=path` (the shim, the behavior before) and
once without (the git behind it), alternated in two rounds. Medians, n = 10:

| Scenario | Packages | Latency | Shim, round 1 | Direct, round 1 | Shim, round 2 | Direct, round 2 |
| :-- | --: | --: | --: | --: | --: | --: |
| `update-one` | 10 | 0 ms | 443 ms | 283 ms | 479 ms | 287 ms |
| `update-one` | 10 | 50 ms | 567 ms | 423 ms | 747 ms | 513 ms |
| `update-one` | 50 | 0 ms | 810 ms | 438 ms | 857 ms | 543 ms |
| `update-one` | 50 | 50 ms | 900 ms | 655 ms | 1.17 s | 558 ms |
| `no-op` | 10 | 0 ms | 100 ms | 102 ms | 101 ms | 106 ms |
| `no-op` | 10 | 50 ms | 100 ms | 100 ms | 101 ms | 106 ms |
| `no-op` | 50 | 0 ms | 112 ms | 130 ms | 144 ms | 137 ms |
| `no-op` | 50 | 50 ms | 109 ms | 130 ms | 136 ms | 118 ms |

`update-one` at 50 packages and 0 ms takes 37% to 46% less time, in line with the 630 to 250 ms
measured natively in the language review. The no-op starts few git processes, and its
differences go both ways between rounds: within the noise of this machine. Linux and a git
that is not the shim are unchanged: the choice stops at the operating system or at the `PATH`
lookup and starts no process, so the pull request gate, which runs on Linux, measures no
difference.

## Cold resolution (ING-56)

ING-56 takes the cold budget apart the way the [language review](#language-review-ing-35)
proposed: fewer git processes per repository, fewer waits on the critical path. Each step was
measured against the one before it with the same harness, on the machine of the language
review (Apple M3 Pro, 11 cores, macOS 26.5.1, git 2.50.1 Apple Git-155 run directly since
ING-57, JVM launcher, JDK 25.0.5.1) on 2026-12-03. Other agents' builds ran on the same
machine: load average 10 to 34 during the runs. Each comparison ran the two builds in two
interleaved rounds (A then B, then B then A) of `--runs 5 --warmup 1`; the tables give the
median of the 10 pooled runs per cell, default `INGOT_JOBS` (8).

**Git processes per repository.** Counted with a `git` wrapper (`INGOT_GIT`) that logs every
subcommand Ingot starts, one cold `ingot lock` of the harness graph (the processes git itself
starts, such as `index-pack` and the server side, are not counted):

| | `init` | `fetch` | `for-each-ref` | `ls-tree` | `cat-file` | Per repository |
| :-- | --: | --: | --: | --: | --: | --: |
| Before (`main` at `8754392`), 50 packages | 50 | 50 | 50 | 50 | 254 | 9.1 |
| One reader per mirror | 50 | 50 | 50 | 0 | 50 | 4 |
| One process to create a mirror | 1 per home | 50 | 0 | 0 | 50 | 2 |

**Step 1a, one `git cat-file --batch` per mirror** ([reading mirrors](architecture.md#reading-mirrors)):
commit checks, manifests, trees and files of a mirror go through one long-lived reader per
command instead of a process each.

| Scenario | Packages | Latency | Before | After | Change |
| :-- | --: | --: | --: | --: | --: |
| cold | 10 | 0 ms | 974 ms | 719 ms | -26% |
| cold | 10 | 50 ms | 1.96 s | 1.71 s | -13% |
| cold | 50 | 0 ms | 3.03 s | 2.63 s | -13% |
| cold | 50 | 50 ms | 4.80 s | 4.60 s | -4% |
| warm | 10 | 0 ms | 557 ms | 296 ms | -47% |
| warm | 10 | 50 ms | 1.09 s | 946 ms | -13% |
| warm | 50 | 0 ms | 947 ms | 626 ms | -34% |
| warm | 50 | 50 ms | 2.09 s | 1.94 s | -7% |
| no-op | 10 | 0 ms | 123 ms | 108 ms | -12% |
| no-op | 10 | 50 ms | 136 ms | 107 ms | -21% |
| no-op | 50 | 0 ms | 125 ms | 119 ms | -4% |
| no-op | 50 | 50 ms | 125 ms | 144 ms | +15% |

The no-op starts no git process at all, so its differences, both ways, are the noise of a
busy machine; the gate's interleaved hosted runs decide it. `warm` lists every host and reads
every manifest from the mirrors, so it gains the most at 0 ms.

**Step 1b, one process to create a mirror** ([minimal fetch](architecture.md#minimal-fetch)):
the mirror is copied from an empty repository made once per home, the creating fetch reports
its tags (`--porcelain`) and skips automatic maintenance.

| Scenario | Packages | Latency | Step 1a | Step 1b | Change |
| :-- | --: | --: | --: | --: | --: |
| cold | 10 | 0 ms | 692 ms | 594 ms | -14% |
| cold | 10 | 50 ms | 1.80 s | 1.71 s | -5% |
| cold | 50 | 0 ms | 2.53 s | 2.25 s | -11% |
| cold | 50 | 50 ms | 4.56 s | 4.29 s | -6% |

Both steps are kept. Clone was tried first to create a mirror in one command: `git clone
--bare --depth=1` either fetches only the default branch and the tags that point into it
(`--single-branch`, which ignores an extra `remote.origin.fetch` refspec), or every branch
tip (`--no-single-branch`, which a negative refspec does not narrow), so it cannot fetch
exactly every tag without branches, as [minimal fetch](architecture.md#minimal-fetch) requires.

**Step 2, pipelined resolution** ([parallel resolution](architecture.md#parallel-resolution)):
without a lock, a package's dependencies are listed as soon as its manifest is read, not
after the slowest fetch of its level. Same session and method as step 1b; load average 14 to
19 for `cold`, 5 to 7 for `warm` and `no-op`.

| Scenario | Packages | Latency | Step 1b | Step 2 | Change |
| :-- | --: | --: | --: | --: | --: |
| cold | 10 | 0 ms | 600 ms | 598 ms | 0% |
| cold | 10 | 50 ms | 1.72 s | 1.71 s | 0% |
| cold | 50 | 0 ms | 2.19 s | 2.11 s | -3% |
| cold | 50 | 50 ms | 4.30 s | 3.42 s | -21% |
| warm | 10 | 0 ms | 279 ms | 279 ms | 0% |
| warm | 10 | 50 ms | 903 ms | 915 ms | +1% |
| warm | 50 | 0 ms | 624 ms | 438 ms | -30% |
| warm | 50 | 50 ms | 1.66 s | 1.11 s | -33% |
| no-op | 10 / 50 | 0 ms | 103 / 115 ms | 105 / 116 ms | within 2% |
| no-op | 10 / 50 | 50 ms | 103 / 114 ms | 103 / 115 ms | within 1% |

With 10 packages each level of the graph is 2 packages, all fetched in one wave, so there is
no level barrier to remove. `warm` has no lock either, so it is pipelined too: its listings
(`ls-remote`) no longer wait for the level. The no-op reads the lock and is unchanged.

**The budget scenario.** `cold`, 100 packages, depth 5, 100 ms, n = 3 after the priming run,
load average 8 to 12:

| Build | `INGOT_JOBS` | Median |
| :-- | --: | --: |
| `main` at `8754392` (before ING-56) | 8 | 11.16 s |
| After ING-56 | 8 | 9.87 s |
| After ING-56 | 16 | 6.57 s |
| After ING-56 | 32 | 4.84 s |

### Per-host jobs

`cold`, 50 packages, after ING-56, n = 3 per cell after one warmup, load average 4 to 12:

| `INGOT_JOBS` | 50 ms | 100 ms |
| --: | --: | --: |
| 4 | 4.21 s | 6.44 s |
| 8 | 3.84 s | 5.03 s |
| 16 | 3.57 s | 4.38 s |
| 32 | 3.54 s | 4.50 s |

On this harness more jobs keep helping up to 16 at 50 packages and up to 32 at 100 packages:
a cold resolution is latency bound, about 3 round trips per fetch (below), and the harness
host accepts 32 connections. The default stays 8, because the data is from one loopback
`git daemon` and the limit protects real hosts:

- OpenSSH, the server of most self-hosted git over SSH, drops new unauthenticated
  connections beyond `MaxStartups 10:30:100`; 8 stays below it. GitHub, GitLab.com and
  Bitbucket do not publish a concurrency limit for git over HTTPS or SSH, and abuse
  protection on shared hosts is not something to probe from a laptop.
- A higher default per scheme (HTTPS) would need measurements against real hosts, with
  credentials, that this change could not make. `INGOT_JOBS=16` or `32` is the documented
  lever for a host the user knows accepts it.

### Round trips per fetch

Counted with `GIT_TRACE_PACKET` on the fetch that creates a mirror (protocol v2): the
server's capability advertisement on connect, `command=ls-refs` (one round trip), then
`command=fetch` with `deepen 1` and `done` in the same request (one round trip, the pack
comes back in the answer). That is the minimum for fetching every tag without knowing their
names: `ls-refs` cannot be skipped. A fetch by id into an existing mirror skips `ls-refs` but
negotiates (no `done` in the first request), so it also costs two.

- `fetch --negotiation-tip` limits the commits a fetch offers as common; a new mirror has
  none, and a fetch by id of a tagged commit offers few, so it saves nothing here. Not used.
- `transfer.bundleURI`: not used (the host would have to publish bundles).
- HTTPS: git keeps one connection per process across the requests of one fetch; separate
  processes cannot share one, so there is nothing for Ingot to change.
- SSH: each fetch pays the TCP and SSH handshakes and authentication, several round trips
  before the git protocol starts. OpenSSH connection sharing removes them after the first
  connection to a host. Ingot never changes the user's SSH configuration; a user who wants
  it can add, for their own host:

  ```text
  Host git.example.com
      ControlMaster auto
      ControlPath ~/.ssh/cm-%C
      ControlPersist 60s
  ```

  The server's `MaxSessions` (10 by default in OpenSSH) then bounds the fetches sharing one
  connection, so keep `INGOT_JOBS` at or below it. Hosts that run their own SSH server may
  not allow sessions to be shared; check with the host before relying on it.

### Kernel time on macOS

CPU of `ingot` and every git process it starts (`/usr/bin/time -p` around the command),
`cold`, 50 packages, 0 ms, n = 3, load average 5 to 8. The `git daemon` serving the harness
runs outside the measured tree but on the same cores.

| Build | Jobs | Wall | User | System |
| :-- | --: | --: | --: | --: |
| Before ING-56 | 1 | 6.06 s | 2.20 s | 3.07 s |
| After ING-56 | 1 | 3.95 s | 1.17 s | 2.22 s |
| Before ING-56 | 8 | 3.00 s | 2.96 s | 15.22 s |
| After ING-56 | 8 | 2.43 s | 1.97 s | 13.94 s |

Sequentially, system time falls with the number of processes (a third of them are gone).
At 8 jobs it stays near 14 s for a run that takes 2.4 s: the kernel time of concurrent git
processes on macOS is not per process started. What remains per repository are the fetch
and the processes git itself starts for it (`index-pack` or `unpack-objects`, a
`rev-list` connectivity check, and on the server side `upload-pack` and `pack-objects`), all
of which map, read and write pack files at once. `fs_usage` needs root and was not run;
`sample` on a git process shows only user stacks. So where the system time goes, beyond
"many short processes writing small files concurrently on APFS", stays unmeasured. It is
also why the harness flatters Linux less than macOS: the server's processes share the same
cores here.

### The cold budget

ADR-0011 sets 3 s for `cold`, 100 packages, depth 5, 100 ms. After ING-56 it takes 9.87 s at
the default 8 jobs and 4.84 s at 32: not met. With 8 jobs per host the budget cannot be met
over the network on this harness: 100 fetches of about 3 round trips each, 8 at a time,
spend at least 100 x 3 x 100 ms / 8 = 3.75 s waiting on the network before any local work,
and the depth adds a chain of 5 fetches (1.5 s) that pipelining overlaps but cannot remove.
Against a real host every connection also pays its TCP and TLS or SSH handshakes. The budget
is reachable only with more connections per host than the default allows, or with fewer
fetches (one per repository is already the minimum without a server-side index). An
amendment of ADR-0011 is proposed with this data in the pull request of ING-56 and not
applied here.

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

## Comparison with Maven and Gradle

ADR-0011 rule 2 (ING-25): the same task with Maven, Gradle and Ingot, on one machine and
one JDK, for speed and for the work needed to get there. The task is **consuming a
private library with one transitive dependency**: `lib-a` 1.0.0, which depends on `lib-b`
1.0.0, both private. `scripts/compare.sh` measures it; every number below comes from its
JSON output, and every count of the setup cost comes from a script.

### The private host: simulated, not GitHub Packages

ING-25 named GitHub Packages. The suite does not publish anything to GitHub Packages or to
any other registry and needs no real token. A local host stands in for it:
`PrivateRegistry` (`ingot-bench`), a JDK `com.sun.net.httpserver` server on 127.0.0.1 that
serves

- a Maven repository in the `maven2` layout under `/maven/` (`GET`, `HEAD`, and `PUT` for
  `mvn deploy` and Gradle's `publish`), the role of GitHub Packages;
- git over smart HTTP under `/git/` (`git http-backend` as a CGI program: clone, fetch,
  push), the role of the private git host that Ingot and `includeBuild` read from.

Every request needs the token, as HTTP Basic (any user name, the token as password, as
GitHub accepts a personal access token) or Bearer. Without it the answer is `401` with a
Basic challenge, so Maven, Gradle and git pay the same extra round trip as against a real
host. The server sits behind the `LatencyProxy` of the scenarios, which adds a fixed round
trip to every exchange. A fresh random token is generated per run.

Why: publishing test packages to GitHub Packages needs a real token with
`write:packages`, leaves packages behind that are hard to delete, and makes the numbers
depend on GitHub's latency on the day. A local host makes every run reproducible
offline, with the same latency for every tool.

What the simulation does not have, so real numbers would be higher for every tool:

- **No TLS.** A real host adds a TLS handshake per new connection (one round trip with TLS
  1.3, plus the certificate work). Tools that open more connections pay more; the
  `connections` field of the raw data shows how many each one opened.
- **No real authentication service.** Checking the token is a string comparison here;
  GitHub's token checks, its redirects to package storage and its rate limits are absent.
- **Fixed latency, unlimited bandwidth.** The libraries are a few KiB, so bandwidth does
  not matter for this task.

### Variants

| Variant | Tool and version | How it gets the library | Measured command |
| :-- | :-- | :-- | :-- |
| `maven-3.9` | Maven 3.9.16 | Private Maven repository declared in `pom.xml`, token in `settings.xml` | `mvn -B -q compile` |
| `maven-4` | Maven 4.0.0-rc-5 | Same | `mvn -B -q compile` |
| `gradle` | Gradle 9.9.3 | Private Maven repository with `credentials(PasswordCredentials::class)`, credentials in `gradle.properties` | `gradle -q compileJava` |
| `gradle-composite` | Gradle 9.9.3 | git checkouts of `lib-a` and `lib-b` next to the project, `includeBuild` | `gradle -q compileJava` |
| `ingot-cli` | Ingot CLI | git, `ingot.toml` | `ingot lock` (resolves and fetches sources, **compiles nothing**) |
| `ingot-build` | Ingot CLI, standalone mode (ING-16) | git, `ingot.toml` | `ingot build` (compiles the libraries into the output cache and the consumer with javac in process, writes its jar) |
| `ingot-gradle` | Gradle 9.9.3 with the Ingot settings plugin | git, `ingot.toml` | `gradle -q compileJava` |
| `ingot-maven-3.9` | Maven 3.9.16 with the Ingot core extension | git, `ingot.toml` | `mvn -B -q compile` |
| `ingot-maven-4` | Maven 4.0.0-rc-5 with the Ingot core extension | git, `ingot.toml` | `mvn -B -q compile` |

The Maven versions are the ones the extension's functional tests run (Gradle already
caches their distributions); Gradle is the version of this repository's wrapper, started
from its distribution directory rather than through a `gradlew` script. Maven 4 is a
release candidate. `ingot-cli` compiles nothing, so its row is a lower bound of the work
Ingot does, not a build to compare with the others.

What is the same for everyone:

- **JDK**: the Gradle toolchain JDK of this build (Eclipse Adoptium 25.0.5.1+2), as
  `JAVA_HOME` of every tool, the Gradle daemon included. `JAVA_OPTS`, `MAVEN_OPTS`,
  `GRADLE_OPTS` and `JAVA_TOOL_OPTIONS` are cleared.
- **Compiler flags**: `javac --release 25` for the consumer and the libraries, with no
  other options. Maven uses `maven.compiler.release`, Gradle `options.release`, Ingot the
  package's `java` key. The jars in the Maven repository were compiled the same way.
- **Sources**: the same `Main` class calling `lib-a`, and the same `lib-a`, `lib-b` and
  `lib-c` sources in the jars and in the git repositories.

Each tool is set up the way its documentation recommends:

- Gradle uses what `gradle init` writes in Gradle 9 in `gradle.properties`: configuration
  cache, build cache and parallel execution on, and the daemon.
- Maven runs as installed, without the Maven Daemon (`mvnd`) or the build cache extension,
  which are separate products.
- The Gradle consumer declares only the private repository. The Maven consumer cannot
  drop Maven Central (the super POM declares it), so Maven asks Central first for each
  private artifact. In the suite, Central is mirrored by an empty local directory (a
  global `settings.xml` of the harness, not of the setup), so those misses cost nothing;
  against the real Central they cost Maven a round trip per file. This favors Maven.
- The Ingot projects commit `ingot.lock`, as recommended.

The unpublished Ingot integrations are installed where a published release would be
found: the Gradle plugin, its marker and `ingot-core` in a file repository standing in for
the Plugin Portal, and the Maven extension in the local Maven repository, as
`publishToMavenLocal` puts it. The tools' own plugins never come from the network during
a measurement: each Maven version's plugins are seeded once from Maven Central into a
local repository that every cold run starts from.

### Scenarios

| Scenario | Starting state (prepared without timing) | What is timed |
| :-- | :-- | :-- |
| `cold` | Fresh checkout of the consumer; no library in any cache (Maven: only the seeded plugins; Gradle: dependency cache and build cache deleted; Ingot: empty `INGOT_HOME`); the tool installed and used before | The build. For `gradle-composite`, also the two `git clone`s of the libraries |
| `warm` | Fresh checkout of the consumer (no build outputs); the dependency cache as a priming build left it, Gradle's build cache included | The build |
| `no-op` | The `warm` state, then one untimed build | The same build again, nothing changed |
| `add-one` | The `no-op` state, then `lib-c` is added to the build files; `lib-c` is in no cache | The build. For `gradle-composite`, also the `git clone` of `lib-c` |

Gradle variants are measured twice:

- **daemon cold**: `gradle --stop` before every run, so the timed build starts a daemon.
- **daemon warm**: a daemon that has already run builds. In `cold`, the daemon has to be
  stopped to delete its dependency cache safely (a running daemon keeps parts of it in
  memory); it is then started again and warmed with three builds of an unrelated empty
  project, so it is running but has not seen the measured project.

Details that keep the states honest:

- Every run restores its state from scratch: Maven and Ingot caches are copies (APFS
  clones on macOS) of the primed state, and projects are written fresh.
- Gradle's dependency cache cannot be reset per run without stopping the daemon, so each
  Gradle `add-one` run adds a different version of `lib-c` (`1.0.<n>`), which is never
  cached. The other tools add `lib-c` 1.0.0 to a restored cache.
- Wall clock is measured around each process, JVM start included. The tables show the
  median and the nearest-rank p95 (the slowest run, with 5 runs) of **5 measured runs after
  1 discarded warmup run** per cell, at **0 ms and 50 ms** of added round trip. The raw
  data also has every sample, HTTP requests, refused (`401`) requests, connections and
  bytes.

### How to run

Requirements: JDK 25 provisioned by Gradle, as for the build; git 2.30 or newer with
`git http-backend` (shipped with git); network access to Maven Central once, to seed the
Maven plugins.

```console
$ sh scripts/compare.sh                       # setup cost, then speed: about 30 minutes
$ sh scripts/compare.sh --setup-only          # setup cost only, about two minutes
$ sh scripts/compare.sh --speed-only --runs 5 --latencies 0,50
$ sh scripts/compare.sh --speed-only --variants maven-3.9,gradle,ingot-gradle \
    --scenarios cold,no-op --daemons warm --runs 3 --warmup 1 --latencies 50
```

The script builds `ingot-cli`, `ingot-bench`, the plugin and extension jars, unpacks the two
Maven distributions, and runs `SetupCost` and `CompareRunner` (`ingot-bench`) outside
Gradle with the toolchain JDK. It writes:

- `build/compare/speed-<stamp>.json`: schema `ingot.bench/1` with `"kind": "comparison"`.
  Each result has `tool`, `daemon`, `scenario`, `latencyMs`, and `wallMs`, `httpRequests`,
  `unauthorizedRequests`, `connections` and `bytesTransferred` (median, p95, min, max,
  mean and samples).
- `build/compare/setup-<stamp>.json`: schema `ingot.setup/1`, one entry per tool and task
  with every step, the files it touched, the lines it added and removed, and the output of
  the verification.

Both runners also print a Markdown table. Scratch data (Maven seeds, Gradle user homes,
projects, the server) goes to `build/compare/work` and is deleted at the end unless
`--keep` is given. It peaked at 290 MB in the run below, as `du` counts it (the APFS clones
share blocks, so less was allocated).

The raw data of the run below is in the repository, in
[`docs/benchmarks/comparison-2026-11-30/`](benchmarks/comparison-2026-11-30/):
`speed.json` and `setup.json`, as the script wrote them except that the checkout path is
replaced by `<checkout>` and the home directory by `~`. The tables below are those files
arranged by scenario; rerunning `sh scripts/compare.sh` produces new files with the same
schema, and `CompareRunner` and `SetupCost` print the same numbers as Markdown.

### Setup cost

Each task is a directory of scripts under `scripts/compare/setup/<tool>/<task>/`:
`base.sh` builds the starting point (not counted), each `NN-*.sh` is one step a person
takes, and `verify.sh` proves the result works (not counted). `SetupCost` (`ingot-bench`)
runs them in a sandbox with its own `$HOME` and private host, compares the files under
`$HOME` and the project before and after each step, and counts files and lines with a line
diff (blank lines excluded; build outputs, caches, `.git` and `~/.git-credentials` are not
configuration). A step's header says who does it: `edit` (a person types it), `command` (a
person runs it, the tool writes the files) or `manual` (done outside the machine, such as
creating a token on GitHub), and `secret` when it needs a new credential.

The starting point is the same for every tool: a project that builds but does not use the
library, and a developer who can already clone the private repositories with git (a
credential helper holding a git credential). For a release, the library's repository
already exists on the host with its history, and the developer can push to it.

**First dependency**: a consumer starts using `lib-a` (and so `lib-b`).

| Tool | Steps | Manual | Commands | Files touched | Lines added | Typed by hand | Secrets | Token written to | Works |
| :-- | --: | --: | --: | --: | --: | --: | --: | :-- | :-- |
| Maven (3.9 and 4) | 4 | 1 | 0 | 2 | 22 | 22 | 1 | `~/.m2/settings.xml` | yes |
| Gradle | 4 | 1 | 0 | 2 | 12 | 12 | 1 | `~/.gradle/gradle.properties` | yes |
| Gradle, `includeBuild` | 4 | 0 | 2 | 2 | 5 | 5 | 0 | none | yes |
| Ingot CLI | 3 | 0 | 2 | 3 | 38 | 1 | 0 | none | yes |
| Ingot Gradle plugin | 5 | 0 | 0 | 4 | 16 | 16 | 0 | none | yes |
| Ingot Maven extension (3.9 and 4) | 5 | 0 | 1 | 4 | 19 | 19 | 0 | none | yes |

**First release**: the library `lib-r` 1.0.0 becomes consumable.

| Tool | Steps | Manual | Commands | Files touched | Lines added | Typed by hand | Secrets | Token written to | Works |
| :-- | --: | --: | --: | --: | --: | --: | --: | :-- | :-- |
| Maven (`mvn deploy`) | 4 | 1 | 1 | 2 | 15 | 15 | 1 | `~/.m2/settings.xml` | yes |
| Gradle (`maven-publish`) | 4 | 1 | 1 | 2 | 17 | 17 | 1 | `~/.gradle/gradle.properties` | yes |
| Gradle, `includeBuild` (a git tag) | 2 | 0 | 2 | 0 | 0 | 0 | 0 | none | yes |
| Ingot (any integration) | 4 | 0 | 4 | 2 | 18 | 0 | 0 | none | yes |

Lines removed were 0 in every task. "Lines added" includes what commands wrote; "typed by
hand" only counts `edit` steps. The steps, per tool:

- **Maven**: create a token with `read:packages` (GitHub Packages has no anonymous Maven
  read, also for public packages); a `<server>` with the token in `~/.m2/settings.xml` (9
  lines when the file does not exist yet); a `<repository>` in `pom.xml` (6); the
  `<dependency>` (7, with its `<dependencies>` block). Releasing: a token with
  `write:packages`, the same `<server>`, `<distributionManagement>` (6), `mvn deploy`.
- **Gradle**: the token; `githubUsername` and `githubPassword` in
  `~/.gradle/gradle.properties` (2); a `maven { }` repository with
  `credentials(PasswordCredentials::class)` (7); the dependency (3). Releasing: the token,
  the same 2 lines, `maven-publish` with a publication and the repository (15), `gradle
  publish`.
- **Gradle `includeBuild`**: clone `lib-a` and also `lib-b` at their tags (a composite does
  not follow `lib-a`'s dependency to a checkout; each one has to be cloned and included by
  hand), two `includeBuild` lines, the dependency (3). Releasing is a tag and a push.
  Consumers pick versions by what they check out; nothing records or verifies them.
- **Ingot CLI**: `ingot init --yes` (writes `ingot.toml` and `.gitignore` entries, 18 lines), one
  dependency line, `ingot lock` (writes the 19-line `ingot.lock`, to commit).
- **Ingot Gradle plugin**: a `pluginManagement` repository (5 lines, only until the plugin
  is on the Plugin Portal), the plugin (3), `ingot.toml` (4), `implementation(ingot(...))`
  (3), and the daemon JVM criteria file (1; see the note below). The first build writes
  `ingot.lock`.
- **Ingot Maven extension**: install the extension into `~/.m2` (a command, only until it is
  on Maven Central), `.mvn/extensions.xml` (7), `ingot.toml` (4), the `<dependency>` (7),
  `.ingot/` in `.gitignore` (1). The first build writes `ingot.lock`.
- **Ingot release**: `ingot init --yes`, commit, tag, push. A package has no version field and
  needs no registry; consumers read the tag.

Read the counts with care:

- **Secrets are where Ingot and `includeBuild` differ from a registry.** Both registry
  setups need a personal access token that exists only for the registry, stored in plain
  text in a file under `$HOME`, and a second one with write access to release. Ingot needs
  none beyond the git access the developer already has. (Maven can encrypt the password
  with `settings-security.xml`, and Gradle can read it from environment variables; both
  add steps and neither was used, as GitHub's own instructions do not use them.)
- **In lines, Ingot does not win.** The Ingot Gradle plugin takes 16 typed lines against
  12 for plain Gradle, 11 once the plugin is published. The Maven extension takes 19
  against 22 for Maven: 7 register the extension and 7 are the `<dependency>`, which every
  Maven dependency needs. `includeBuild` is the shortest
  first dependency (5 lines) but makes every consumer clone every library in the graph.
- **A second dependency is cheaper everywhere.** Most of the registry lines (token,
  server, repository) and of the Ingot lines (plugin or extension, manifest header) are
  paid once per machine or per project.
- **The daemon JVM file is a documentation finding.** docs/gradle-plugin.md said to run
  `gradle updateDaemonJvm --jvm-version=25`. In Gradle 9.9 that task fails with "No
  toolchain download repositories configured" unless the build also applies a toolchain
  resolver plugin. The step writes `toolchainVersion=25` by hand instead, and
  docs/gradle-plugin.md now says so.

### Speed

**These numbers come from a developer laptop, not from the ADR-0011 reference machine**,
in one run on 2026-11-30: Apple M3 Pro, 11 cores, 36 GiB, macOS 26.5.1, on AC power, with
another agent's work running on the same machine; JDK 25.0.5.1+2 (Eclipse Adoptium), git
2.50.1, Maven 3.9.16 and 4.0.0-rc-5, Gradle 9.9.3, Ingot 0.2.0 (`ingot-core` and
`ingot-cli` identical to `472539e`; the harness of this change uncommitted apart from
documentation). Median of 5 runs after 1 warmup, p95 (the slowest run) in parentheses,
HTTP requests to the private host in brackets. `ingot-cli` compiles nothing (see
[Variants](#variants)).

**0 ms added round trip**

| Variant | Gradle daemon | cold | warm | no-op | add-one |
| :-- | :-- | --: | --: | --: | --: |
| maven-3.9 |  | 1.38 s (1.40 s) [9] | 1.29 s (1.42 s) [0] | 939 ms (1.01 s) [0] | 1.25 s (1.27 s) [5] |
| maven-4 |  | 1.27 s (1.31 s) [14] | 1.15 s (1.26 s) [0] | 952 ms (1.08 s) [0] | 1.19 s (1.23 s) [6] |
| gradle | cold | 3.03 s (3.06 s) [6] | 2.71 s (2.87 s) [0] | 2.18 s (2.31 s) [0] | 5.02 s (5.23 s) [3] |
| gradle | warm | 1.41 s (1.45 s) [6] | 394 ms (401 ms) [0] | 360 ms (366 ms) [0] | 655 ms (764 ms) [3] |
| gradle-composite | cold | 3.31 s (3.47 s) [8] | 2.79 s (7.30 s) [0] | 2.94 s (3.36 s) [0] | 3.21 s (3.53 s) [4] |
| gradle-composite | warm | 1.63 s (1.66 s) [8] | 666 ms (754 ms) [0] | 497 ms (522 ms) [0] | 588 ms (2.21 s) [4] |
| ingot-cli |  | 614 ms (689 ms) [8] | 152 ms (195 ms) [0] | 85 ms (102 ms) [0] | 568 ms (1.01 s) [10] |
| ingot-gradle | cold | 4.27 s (4.46 s) [8] | 3.04 s (3.06 s) [0] | 2.35 s (2.55 s) [0] | 5.29 s (6.71 s) [10] |
| ingot-gradle | warm | 1.97 s (2.00 s) [8] | 520 ms (539 ms) [0] | 356 ms (364 ms) [0] | 1.14 s (1.33 s) [10] |
| ingot-maven-3.9 |  | 2.20 s (2.30 s) [8] | 1.62 s (1.71 s) [0] | 1.36 s (1.86 s) [0] | 1.60 s (2.35 s) [10] |
| ingot-maven-4 |  | 1.80 s (1.86 s) [8] | 1.44 s (1.53 s) [0] | 1.11 s (1.18 s) [0] | 1.67 s (1.71 s) [10] |

**50 ms added round trip**

| Variant | Gradle daemon | cold | warm | no-op | add-one |
| :-- | :-- | --: | --: | --: | --: |
| maven-3.9 |  | 1.83 s (1.85 s) [9] | 1.14 s (1.22 s) [0] | 926 ms (941 ms) [0] | 1.57 s (1.59 s) [5] |
| maven-4 |  | 2.30 s (2.30 s) [14] | 1.15 s (1.17 s) [0] | 970 ms (980 ms) [0] | 1.70 s (1.76 s) [6] |
| gradle | cold | 3.22 s (3.25 s) [6] | 2.56 s (2.59 s) [0] | 2.09 s (2.13 s) [0] | 4.95 s (5.09 s) [3] |
| gradle | warm | 1.65 s (1.67 s) [6] | 380 ms (388 ms) [0] | 345 ms (348 ms) [0] | 816 ms (860 ms) [3] |
| gradle-composite | cold | 3.79 s (3.91 s) [8] | 2.72 s (2.83 s) [0] | 2.14 s (2.17 s) [0] | 3.23 s (3.26 s) [4] |
| gradle-composite | warm | 2.24 s (2.30 s) [8] | 433 ms (456 ms) [0] | 359 ms (373 ms) [0] | 860 ms (877 ms) [4] |
| ingot-cli |  | 1.12 s (1.17 s) [8] | 136 ms (139 ms) [0] | 79 ms (79 ms) [0] | 905 ms (929 ms) [10] |
| ingot-gradle | cold | 4.20 s (4.32 s) [8] | 2.89 s (3.01 s) [0] | 2.17 s (2.20 s) [0] | 3.95 s (4.05 s) [10] |
| ingot-gradle | warm | 2.50 s (2.60 s) [8] | 500 ms (514 ms) [0] | 347 ms (348 ms) [0] | 1.60 s (1.66 s) [10] |
| ingot-maven-3.9 |  | 2.27 s (2.30 s) [8] | 1.31 s (1.35 s) [0] | 1.02 s (1.08 s) [0] | 2.03 s (2.13 s) [10] |
| ingot-maven-4 |  | 2.30 s (2.35 s) [8] | 1.38 s (1.49 s) [0] | 1.04 s (1.06 s) [0] | 2.07 s (2.10 s) [10] |

Connections opened in `cold` (each a TLS handshake against a real host): Maven 3.9 1,
Maven 4 4, Gradle 2, `gradle-composite` 2 (one per clone), every Ingot variant 2 (one per
repository). Every tool was refused once per connection before sending the token, as
clients that wait for the Basic challenge are.

**Noise.** An earlier full run of the same code on the same day (discarded because it
reused, at 50 ms, a cache primed through the 0 ms proxy port, which made Maven 4 send two
extra requests in `warm`) gives a measure of the noise at 0 ms: 30 of 44 cells were within
10% of the run above, and 14 differed by more, up to 63% (`ingot-gradle` `add-one` with a
cold daemon: 3.25 s then 5.29 s; `gradle-composite` `no-op`, cold daemon: 2.16 s then
2.94 s; `ingot-maven-3.9` `cold`: 1.70 s then 2.20 s). Almost all of those were slower in
the run above, during a busy stretch of the shared machine. At 50 ms, 39 of 44 cells were
within 10% of the earlier run, and the other 5 were 10% to 15% faster above (one of them
Maven 4 `warm`, which the fix concerns). Differences of a few hundred milliseconds between
tools are not rankings; the 50 ms table is the steadier of the two.

### What the comparison says

On this small task, **Ingot is not faster than Maven or Gradle**; its advantage is in the
setup. In detail, using the 50 ms table:

- **A warm Gradle daemon wins every scenario where the dependency is cached**: 345 ms
  `no-op` and 380 ms `warm` against 0.93 to 1.15 s for Maven. The Ingot plugin on a warm
  daemon ties on `no-op` (347 ms: the [lock fast path](lockfile.md#the-fast-path) makes no
  request) and is 120 ms slower on `warm` (500 ms), where it resolves the build list from
  the lock and configures two more projects.
- **Maven wins every scenario against a cold Gradle daemon**, 2.1 to 5 s for Gradle, because
  starting and warming the daemon costs more than Maven's whole build. CI jobs and the first
  build after a reboot pay that.
- **Maven 3.9 is the fastest cold build** that compiles (1.83 s), with one connection. The
  Ingot variants take 2.2 to 2.5 s cold (Maven extension, plugin on a warm daemon) and
  4.2 s on a cold daemon: they clone two repositories over git's protocol, which takes more
  round trips than two `GET`s per artifact, and they compile `lib-a` and `lib-b` from source
  where the registry tools download jars.
- **Adding a dependency costs Ingot more than it should.** `add-one` makes 10 requests on 3
  connections in every Ingot variant, against 3 to 6 for the registry tools: a change to the
  manifest resolves again and lists the tags of `lib-a` and `lib-b`, which did not change.
  This is the remaining item of the [ADR-0011 budgets](#adr-0011-budgets); it shows here as
  1.60 s against 0.82 s for Gradle on a warm daemon.
- **Latency hurts Maven 4 most.** From 0 to 50 ms, cold grows by about 1 s for Maven 4 (14
  requests on 4 connections), 0.45 s for Maven 3.9, 0.2 s for Gradle and up to 0.6 s for
  `gradle-composite` and the Ingot variants (some of their 0 ms numbers are inflated by the
  noise below the tables, so the growth is not exact). A real host adds TLS per connection on top, which favors the tools that
  open fewer connections: Maven 3.9 (1), then Gradle and Ingot (2).
- **`includeBuild` is the closest relative of Ingot** (sources, no registry, no token) and
  is faster than the Ingot plugin here: 2.24 s cold on a warm daemon against 2.50 s, with
  the clones included. It records no versions, verifies nothing and does not follow
  transitive dependencies, which is what the extra Ingot work buys.
- **The Ingot extension costs Maven about 0.1 s** on `no-op` (1.02 to 1.04 s against 0.93 to
  0.97 s).
- `ingot lock` alone takes 79 ms on `no-op` and 136 ms on `warm`: resolution is not where the
  integrations spend their time; JVM start, the build tool and compilation are.

### Standalone build (ING-16)

The `ingot-build` variant, run alone with the three tools it is compared with, on 2026-11-30:
same laptop and JDK as above (Apple M3 Pro, macOS 26.5.1, Eclipse Adoptium 25.0.5.1+2), the JVM
distribution of Ingot 0.6.0 plus ING-16, 0 ms added round trip, median of 3 runs after 1 warmup
(p95 in parentheses), Gradle on a warm daemon, another agent's work on the same machine:

```console
$ sh scripts/compare.sh --speed-only --runs 3 --warmup 1 --latencies 0 \
    --variants maven-3.9,gradle,ingot-cli,ingot-build --scenarios cold,warm,no-op --daemons warm
```

| Variant | Gradle daemon | cold | warm | no-op |
| :-- | :-- | --: | --: | --: |
| maven-3.9 |  | 1.38 s (1.55 s) [9] | 1.34 s (1.67 s) [0] | 1.04 s (1.32 s) [0] |
| gradle | warm | 1.42 s (1.55 s) [6] | 394 ms (408 ms) [0] | 354 ms (355 ms) [0] |
| ingot-cli |  | 560 ms (563 ms) [8] | 144 ms (145 ms) [0] | 93 ms (95 ms) [0] |
| ingot-build |  | 814 ms (822 ms) [8] | 345 ms (353 ms) [0] | 115 ms (117 ms) [0] |

`ingot build` is the fastest of the three tools that compile in every scenario of this small task:
a no-op build is 115 ms (22 ms over `ingot lock`: the fingerprint of the consumer), against 354 ms
for a warm Gradle daemon and 1.04 s for Maven; `warm` (a fresh checkout with cached dependencies,
so the consumer compiles) is 345 ms against 394 ms; `cold` (nothing cached, both libraries cloned
and compiled from source) is 814 ms against about 1.4 s for tools that download jars. It starts a
fresh JVM every time and has no daemon to warm, so these numbers hold for CI and the first build
after a reboot, where Gradle's daemon is cold (2.1 to 3 s in the tables above). Three runs on a
shared laptop: the differences of tens of milliseconds are noise, the factors are not.

### Not measured

- **GitHub Packages itself**, and any real network: see
  [the private host](#the-private-host-simulated-not-github-packages). With the same round
  trip, TLS and real authentication add cost per connection to every tool.
- **Larger graphs.** The task has two libraries (three with `add-one`). The scenario
  harness above covers Ingot alone up to 500 packages; Maven and Gradle were not measured
  on large graphs here.
- **The Maven Daemon (`mvnd`)**, Maven's build cache extension, Gradle's remote build cache,
  Gradle dependency locking and Gradle's dependency verification. Each would change its
  tool's numbers; none is the default setup.
- **Gradle through its wrapper.** The suite runs the distribution's `bin/gradle`; `gradlew`
  adds the start of the wrapper's own small JVM to every command.
- **Tests and packaging.** The measured command compiles; it does not run tests or build
  jars.
- **Peak memory and disk use** of the tools, and CPU time: the comparison records wall
  clock, requests, connections and bytes only.
- **Linux and CI runners.** One run on one laptop; the results are not part of the
  scheduled history or of the pull request gate.
- **IDE import** and the time a person spends reading documentation: the setup cost
  counts what a person types and runs, not how long it takes to find out what to type.
- **A second dependency or a second machine.** Setup is counted for the first dependency
  and the first release only.
- **A release with Maven's release plugin**, signing, or tagging alongside `mvn deploy` and
  `gradle publish`: the release tasks stop at the minimum that makes the library
  consumable.
