# Ingot benchmark history

Generated from 1 recorded runs under `runs/`; `index.html` has the charts. Latest run: `b62e693` on 2026-11-30 (push, v0.5.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 545 ms | n/a | n/a | 1 |
| clean-ci | 10 | 0 ms | 1.16 s | n/a | n/a | 1 |
| cold | 10 | 0 ms | 1.16 s | n/a | n/a | 1 |
| no-op | 10 | 0 ms | 244 ms | n/a | n/a | 1 |
| shared-3 | 10 | 0 ms | 2.72 s | n/a | n/a | 1 |
| update-one | 10 | 0 ms | 452 ms | n/a | n/a | 1 |
| warm | 10 | 0 ms | 752 ms | n/a | n/a | 1 |
| add-one | 10 | 50 ms | 623 ms | n/a | n/a | 1 |
| clean-ci | 10 | 50 ms | 1.54 s | n/a | n/a | 1 |
| cold | 10 | 50 ms | 1.53 s | n/a | n/a | 1 |
| no-op | 10 | 50 ms | 246 ms | n/a | n/a | 1 |
| shared-3 | 10 | 50 ms | 3.74 s | n/a | n/a | 1 |
| update-one | 10 | 50 ms | 509 ms | n/a | n/a | 1 |
| warm | 10 | 50 ms | 1.04 s | n/a | n/a | 1 |
| add-one | 50 | 0 ms | 941 ms | n/a | n/a | 1 |
| clean-ci | 50 | 0 ms | 3.06 s | n/a | n/a | 1 |
| cold | 50 | 0 ms | 3.05 s | n/a | n/a | 1 |
| no-op | 50 | 0 ms | 336 ms | n/a | n/a | 1 |
| shared-3 | 50 | 0 ms | 6.56 s | n/a | n/a | 1 |
| update-one | 50 | 0 ms | 810 ms | n/a | n/a | 1 |
| warm | 50 | 0 ms | 1.70 s | n/a | n/a | 1 |
| add-one | 50 | 50 ms | 1.01 s | n/a | n/a | 1 |
| clean-ci | 50 | 50 ms | 3.75 s | n/a | n/a | 1 |
| cold | 50 | 50 ms | 3.71 s | n/a | n/a | 1 |
| no-op | 50 | 50 ms | 341 ms | n/a | n/a | 1 |
| shared-3 | 50 | 50 ms | 8.33 s | n/a | n/a | 1 |
| update-one | 50 | 50 ms | 861 ms | n/a | n/a | 1 |
| warm | 50 | 50 ms | 2.23 s | n/a | n/a | 1 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 29.208 us/op | n/a | n/a | 1 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 295.480 us/op | n/a | n/a | 1 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2988.556 us/op | n/a | n/a | 1 |
| ManifestBenchmark.manifest (dependencies=5) | 9.797 us/op | n/a | n/a | 1 |
| ManifestBenchmark.manifest (dependencies=50) | 91.814 us/op | n/a | n/a | 1 |
| ManifestBenchmark.manifest (dependencies=500) | 1210.232 us/op | n/a | n/a | 1 |
| ManifestBenchmark.toml (dependencies=5) | 4.513 us/op | n/a | n/a | 1 |
| ManifestBenchmark.toml (dependencies=50) | 42.242 us/op | n/a | n/a | 1 |
| ManifestBenchmark.toml (dependencies=500) | 417.407 us/op | n/a | n/a | 1 |
| ResolveBenchmark.resolve (packages=10) | 267.734 us/op | n/a | n/a | 1 |
| ResolveBenchmark.resolve (packages=100) | 1715.557 us/op | n/a | n/a | 1 |
| ResolveBenchmark.resolve (packages=500) | 6555.963 us/op | n/a | n/a | 1 |
