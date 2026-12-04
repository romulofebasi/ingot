# Ingot benchmark history

Generated from 8 recorded runs under `runs/`; `index.html` has the charts. Latest run: `9c28317` on 2026-12-04 (push, v0.9.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 578 ms | 465 ms | +24.2% | 8 |
| clean-ci | 10 | 0 ms | 1.13 s | 967 ms | +17.3% | 8 |
| cold | 10 | 0 ms | 1.17 s | 966 ms | +21.1% | 8 |
| no-op | 10 | 0 ms | 285 ms | 227 ms | +26.0% | 8 |
| shared-3 | 10 | 0 ms | 2.75 s | 2.31 s | +19.1% | 8 |
| update-one | 10 | 0 ms | 492 ms | 408 ms | +20.5% | 8 |
| warm | 10 | 0 ms | 792 ms | 646 ms | +22.6% | 8 |
| add-one | 10 | 50 ms | 650 ms | 543 ms | +19.8% | 8 |
| clean-ci | 10 | 50 ms | 1.51 s | 1.37 s | +10.7% | 8 |
| cold | 10 | 50 ms | 1.51 s | 1.35 s | +11.9% | 8 |
| no-op | 10 | 50 ms | 288 ms | 231 ms | +24.7% | 8 |
| shared-3 | 10 | 50 ms | 3.72 s | 3.31 s | +12.3% | 8 |
| update-one | 10 | 50 ms | 565 ms | 468 ms | +20.8% | 8 |
| warm | 10 | 50 ms | 1.07 s | 957 ms | +11.8% | 8 |
| add-one | 50 | 0 ms | 969 ms | 860 ms | +12.6% | 8 |
| clean-ci | 50 | 0 ms | 2.51 s | 2.16 s | +16.2% | 8 |
| cold | 50 | 0 ms | 2.26 s | 1.90 s | +19.1% | 8 |
| no-op | 50 | 0 ms | 383 ms | 302 ms | +27.0% | 8 |
| shared-3 | 50 | 0 ms | 5.20 s | 4.14 s | +25.4% | 8 |
| update-one | 50 | 0 ms | 857 ms | 743 ms | +15.3% | 8 |
| warm | 50 | 0 ms | 1.36 s | 1.21 s | +12.6% | 8 |
| add-one | 50 | 50 ms | 1.04 s | 912 ms | +13.7% | 8 |
| clean-ci | 50 | 50 ms | 3.22 s | 2.85 s | +13.1% | 8 |
| cold | 50 | 50 ms | 2.58 s | 2.24 s | +15.0% | 8 |
| no-op | 50 | 50 ms | 383 ms | 300 ms | +27.6% | 8 |
| shared-3 | 50 | 50 ms | 5.96 s | 5.06 s | +17.8% | 8 |
| update-one | 50 | 50 ms | 886 ms | 761 ms | +16.5% | 8 |
| warm | 50 | 50 ms | 1.68 s | 1.52 s | +10.2% | 8 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 29.119 us/op | 25.222 us/op | +15.5% | 8 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 293.201 us/op | 251.793 us/op | +16.4% | 8 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2975.462 us/op | 2594.999 us/op | +14.7% | 8 |
| ManifestBenchmark.manifest (dependencies=5) | 9.962 us/op | 6.465 us/op | +54.1% | 8 |
| ManifestBenchmark.manifest (dependencies=50) | 94.834 us/op | 56.045 us/op | +69.2% | 8 |
| ManifestBenchmark.manifest (dependencies=500) | 903.048 us/op | 518.454 us/op | +74.2% | 8 |
| ManifestBenchmark.toml (dependencies=5) | 5.764 us/op | 2.700 us/op | +113.5% | 8 |
| ManifestBenchmark.toml (dependencies=50) | 42.046 us/op | 24.626 us/op | +70.7% | 8 |
| ManifestBenchmark.toml (dependencies=500) | 415.991 us/op | 242.195 us/op | +71.8% | 8 |
| ResolveBenchmark.resolve (packages=10) | 885.882 us/op | 342.856 us/op | +158.4% | 8 |
| ResolveBenchmark.resolve (packages=100) | 6172.275 us/op | 2933.332 us/op | +110.4% | 8 |
| ResolveBenchmark.resolve (packages=500) | 33532.937 us/op | 17787.751 us/op | +88.5% | 8 |
