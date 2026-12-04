# Ingot benchmark history

Generated from 9 recorded runs under `runs/`; `index.html` has the charts. Latest run: `59b641b` on 2026-12-04 (push, v0.9.1). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 487 ms | 578 ms | -15.6% | 9 |
| clean-ci | 10 | 0 ms | 983 ms | 1.13 s | -13.4% | 9 |
| cold | 10 | 0 ms | 1.01 s | 1.17 s | -13.9% | 9 |
| no-op | 10 | 0 ms | 229 ms | 285 ms | -19.7% | 9 |
| shared-3 | 10 | 0 ms | 2.31 s | 2.75 s | -15.8% | 9 |
| update-one | 10 | 0 ms | 397 ms | 492 ms | -19.3% | 9 |
| warm | 10 | 0 ms | 668 ms | 792 ms | -15.6% | 9 |
| add-one | 10 | 50 ms | 543 ms | 650 ms | -16.4% | 9 |
| clean-ci | 10 | 50 ms | 1.34 s | 1.51 s | -11.2% | 9 |
| cold | 10 | 50 ms | 1.33 s | 1.51 s | -11.4% | 9 |
| no-op | 10 | 50 ms | 230 ms | 288 ms | -20.1% | 9 |
| shared-3 | 10 | 50 ms | 3.25 s | 3.72 s | -12.7% | 9 |
| update-one | 10 | 50 ms | 466 ms | 565 ms | -17.5% | 9 |
| warm | 10 | 50 ms | 955 ms | 1.07 s | -10.7% | 9 |
| add-one | 50 | 0 ms | 779 ms | 969 ms | -19.6% | 9 |
| clean-ci | 50 | 0 ms | 2.10 s | 2.51 s | -16.5% | 9 |
| cold | 50 | 0 ms | 1.78 s | 2.26 s | -21.1% | 9 |
| no-op | 50 | 0 ms | 307 ms | 383 ms | -20.0% | 9 |
| shared-3 | 50 | 0 ms | 3.95 s | 5.20 s | -23.9% | 9 |
| update-one | 50 | 0 ms | 692 ms | 857 ms | -19.3% | 9 |
| warm | 50 | 0 ms | 1.10 s | 1.36 s | -19.0% | 9 |
| add-one | 50 | 50 ms | 850 ms | 1.04 s | -18.0% | 9 |
| clean-ci | 50 | 50 ms | 2.78 s | 3.22 s | -13.7% | 9 |
| cold | 50 | 50 ms | 2.17 s | 2.58 s | -15.9% | 9 |
| no-op | 50 | 50 ms | 296 ms | 383 ms | -22.6% | 9 |
| shared-3 | 50 | 50 ms | 5.09 s | 5.96 s | -14.7% | 9 |
| update-one | 50 | 50 ms | 730 ms | 886 ms | -17.6% | 9 |
| warm | 50 | 50 ms | 1.42 s | 1.68 s | -15.6% | 9 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.295 us/op | 29.119 us/op | -13.1% | 9 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 254.710 us/op | 293.201 us/op | -13.1% | 9 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2584.496 us/op | 2975.462 us/op | -13.1% | 9 |
| ManifestBenchmark.manifest (dependencies=5) | 7.498 us/op | 9.962 us/op | -24.7% | 9 |
| ManifestBenchmark.manifest (dependencies=50) | 67.005 us/op | 94.834 us/op | -29.3% | 9 |
| ManifestBenchmark.manifest (dependencies=500) | 631.688 us/op | 903.048 us/op | -30.0% | 9 |
| ManifestBenchmark.toml (dependencies=5) | 3.544 us/op | 5.764 us/op | -38.5% | 9 |
| ManifestBenchmark.toml (dependencies=50) | 32.622 us/op | 42.046 us/op | -22.4% | 9 |
| ManifestBenchmark.toml (dependencies=500) | 321.855 us/op | 415.991 us/op | -22.6% | 9 |
| ResolveBenchmark.resolve (packages=10) | 442.491 us/op | 885.882 us/op | -50.1% | 9 |
| ResolveBenchmark.resolve (packages=100) | 3668.759 us/op | 6172.275 us/op | -40.6% | 9 |
| ResolveBenchmark.resolve (packages=500) | 22988.590 us/op | 33532.937 us/op | -31.4% | 9 |
