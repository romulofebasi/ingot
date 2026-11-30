# Ingot benchmark history

Generated from 2 recorded runs under `runs/`; `index.html` has the charts. Latest run: `0bcdfb0` on 2026-11-30 (push, v0.6.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 538 ms | 545 ms | -1.3% | 2 |
| clean-ci | 10 | 0 ms | 1.14 s | 1.16 s | -1.7% | 2 |
| cold | 10 | 0 ms | 1.15 s | 1.16 s | -1.1% | 2 |
| no-op | 10 | 0 ms | 239 ms | 244 ms | -2.1% | 2 |
| shared-3 | 10 | 0 ms | 2.69 s | 2.72 s | -1.1% | 2 |
| update-one | 10 | 0 ms | 447 ms | 452 ms | -1.1% | 2 |
| warm | 10 | 0 ms | 747 ms | 752 ms | -0.7% | 2 |
| add-one | 10 | 50 ms | 612 ms | 623 ms | -1.8% | 2 |
| clean-ci | 10 | 50 ms | 1.55 s | 1.54 s | +1.0% | 2 |
| cold | 10 | 50 ms | 1.52 s | 1.53 s | -0.1% | 2 |
| no-op | 10 | 50 ms | 248 ms | 246 ms | +0.8% | 2 |
| shared-3 | 10 | 50 ms | 3.71 s | 3.74 s | -0.6% | 2 |
| update-one | 10 | 50 ms | 499 ms | 509 ms | -2.0% | 2 |
| warm | 10 | 50 ms | 1.05 s | 1.04 s | +0.6% | 2 |
| add-one | 50 | 0 ms | 937 ms | 941 ms | -0.4% | 2 |
| clean-ci | 50 | 0 ms | 3.10 s | 3.06 s | +1.4% | 2 |
| cold | 50 | 0 ms | 3.08 s | 3.05 s | +1.2% | 2 |
| no-op | 50 | 0 ms | 330 ms | 336 ms | -2.0% | 2 |
| shared-3 | 50 | 0 ms | 6.67 s | 6.56 s | +1.7% | 2 |
| update-one | 50 | 0 ms | 807 ms | 810 ms | -0.3% | 2 |
| warm | 50 | 0 ms | 1.77 s | 1.70 s | +3.8% | 2 |
| add-one | 50 | 50 ms | 1.03 s | 1.01 s | +1.5% | 2 |
| clean-ci | 50 | 50 ms | 3.78 s | 3.75 s | +0.7% | 2 |
| cold | 50 | 50 ms | 3.69 s | 3.71 s | -0.5% | 2 |
| no-op | 50 | 50 ms | 322 ms | 341 ms | -5.6% | 2 |
| shared-3 | 50 | 50 ms | 8.36 s | 8.33 s | +0.3% | 2 |
| update-one | 50 | 50 ms | 867 ms | 861 ms | +0.7% | 2 |
| warm | 50 | 50 ms | 2.26 s | 2.23 s | +1.3% | 2 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 29.029 us/op | 29.208 us/op | -0.6% | 2 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 307.817 us/op | 295.480 us/op | +4.2% | 2 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2966.359 us/op | 2988.556 us/op | -0.7% | 2 |
| ManifestBenchmark.manifest (dependencies=5) | 9.842 us/op | 9.797 us/op | +0.5% | 2 |
| ManifestBenchmark.manifest (dependencies=50) | 93.448 us/op | 91.814 us/op | +1.8% | 2 |
| ManifestBenchmark.manifest (dependencies=500) | 886.573 us/op | 1210.232 us/op | -26.7% | 2 |
| ManifestBenchmark.toml (dependencies=5) | 4.609 us/op | 4.513 us/op | +2.1% | 2 |
| ManifestBenchmark.toml (dependencies=50) | 41.431 us/op | 42.242 us/op | -1.9% | 2 |
| ManifestBenchmark.toml (dependencies=500) | 413.893 us/op | 417.407 us/op | -0.8% | 2 |
| ResolveBenchmark.resolve (packages=10) | 295.452 us/op | 267.734 us/op | +10.4% | 2 |
| ResolveBenchmark.resolve (packages=100) | 1120.776 us/op | 1715.557 us/op | -34.7% | 2 |
| ResolveBenchmark.resolve (packages=500) | 4474.199 us/op | 6555.963 us/op | -31.8% | 2 |
