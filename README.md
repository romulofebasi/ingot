# Ingot benchmark history

Generated from 3 recorded runs under `runs/`; `index.html` has the charts. Latest run: `9a66648` on 2026-12-01 (push, v0.7.0-rc.1). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 516 ms | 538 ms | -4.1% | 3 |
| clean-ci | 10 | 0 ms | 1.11 s | 1.14 s | -2.8% | 3 |
| cold | 10 | 0 ms | 1.09 s | 1.15 s | -4.8% | 3 |
| no-op | 10 | 0 ms | 226 ms | 239 ms | -5.5% | 3 |
| shared-3 | 10 | 0 ms | 2.57 s | 2.69 s | -4.5% | 3 |
| update-one | 10 | 0 ms | 412 ms | 447 ms | -7.7% | 3 |
| warm | 10 | 0 ms | 721 ms | 747 ms | -3.5% | 3 |
| add-one | 10 | 50 ms | 583 ms | 612 ms | -4.8% | 3 |
| clean-ci | 10 | 50 ms | 1.46 s | 1.55 s | -5.8% | 3 |
| cold | 10 | 50 ms | 1.45 s | 1.52 s | -5.1% | 3 |
| no-op | 10 | 50 ms | 226 ms | 248 ms | -9.0% | 3 |
| shared-3 | 10 | 50 ms | 3.56 s | 3.71 s | -4.3% | 3 |
| update-one | 10 | 50 ms | 458 ms | 499 ms | -8.2% | 3 |
| warm | 10 | 50 ms | 985 ms | 1.05 s | -6.1% | 3 |
| add-one | 50 | 0 ms | 845 ms | 937 ms | -9.8% | 3 |
| clean-ci | 50 | 0 ms | 2.73 s | 3.10 s | -12.0% | 3 |
| cold | 50 | 0 ms | 2.71 s | 3.08 s | -12.0% | 3 |
| no-op | 50 | 0 ms | 294 ms | 330 ms | -10.9% | 3 |
| shared-3 | 50 | 0 ms | 5.93 s | 6.67 s | -11.1% | 3 |
| update-one | 50 | 0 ms | 697 ms | 807 ms | -13.7% | 3 |
| warm | 50 | 0 ms | 1.57 s | 1.77 s | -11.3% | 3 |
| add-one | 50 | 50 ms | 893 ms | 1.03 s | -13.0% | 3 |
| clean-ci | 50 | 50 ms | 3.38 s | 3.78 s | -10.4% | 3 |
| cold | 50 | 50 ms | 3.42 s | 3.69 s | -7.5% | 3 |
| no-op | 50 | 50 ms | 296 ms | 322 ms | -8.2% | 3 |
| shared-3 | 50 | 50 ms | 7.62 s | 8.36 s | -8.8% | 3 |
| update-one | 50 | 50 ms | 738 ms | 867 ms | -14.8% | 3 |
| warm | 50 | 50 ms | 2.09 s | 2.26 s | -7.5% | 3 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.329 us/op | 29.029 us/op | -12.7% | 3 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 254.386 us/op | 307.817 us/op | -17.4% | 3 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2597.540 us/op | 2966.359 us/op | -12.4% | 3 |
| ManifestBenchmark.manifest (dependencies=5) | 7.635 us/op | 9.842 us/op | -22.4% | 3 |
| ManifestBenchmark.manifest (dependencies=50) | 66.917 us/op | 93.448 us/op | -28.4% | 3 |
| ManifestBenchmark.manifest (dependencies=500) | 628.802 us/op | 886.573 us/op | -29.1% | 3 |
| ManifestBenchmark.toml (dependencies=5) | 3.599 us/op | 4.609 us/op | -21.9% | 3 |
| ManifestBenchmark.toml (dependencies=50) | 32.496 us/op | 41.431 us/op | -21.6% | 3 |
| ManifestBenchmark.toml (dependencies=500) | 327.682 us/op | 413.893 us/op | -20.8% | 3 |
| ResolveBenchmark.resolve (packages=10) | 160.939 us/op | 295.452 us/op | -45.5% | 3 |
| ResolveBenchmark.resolve (packages=100) | 898.445 us/op | 1120.776 us/op | -19.8% | 3 |
| ResolveBenchmark.resolve (packages=500) | 2873.518 us/op | 4474.199 us/op | -35.8% | 3 |
