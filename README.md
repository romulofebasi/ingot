# Ingot benchmark history

Generated from 11 recorded runs under `runs/`; `index.html` has the charts. Latest run: `57efcc9` on 2026-12-04 (push, v0.11.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 457 ms | 391 ms | +16.7% | 11 |
| clean-ci | 10 | 0 ms | 937 ms | 822 ms | +14.0% | 11 |
| cold | 10 | 0 ms | 945 ms | 845 ms | +11.9% | 11 |
| no-op | 10 | 0 ms | 229 ms | 172 ms | +33.2% | 11 |
| shared-3 | 10 | 0 ms | 2.20 s | 1.94 s | +13.7% | 11 |
| update-one | 10 | 0 ms | 428 ms | 329 ms | +30.1% | 11 |
| warm | 10 | 0 ms | 632 ms | 553 ms | +14.3% | 11 |
| add-one | 10 | 50 ms | 531 ms | 447 ms | +18.7% | 11 |
| clean-ci | 10 | 50 ms | 1.32 s | 1.20 s | +10.0% | 11 |
| cold | 10 | 50 ms | 1.31 s | 1.22 s | +7.6% | 11 |
| no-op | 10 | 50 ms | 216 ms | 172 ms | +25.8% | 11 |
| shared-3 | 10 | 50 ms | 3.17 s | 2.85 s | +11.3% | 11 |
| update-one | 10 | 50 ms | 441 ms | 370 ms | +19.0% | 11 |
| warm | 10 | 50 ms | 918 ms | 857 ms | +7.1% | 11 |
| add-one | 50 | 0 ms | 677 ms | 562 ms | +20.6% | 11 |
| clean-ci | 50 | 0 ms | 1.83 s | 1.60 s | +14.6% | 11 |
| cold | 50 | 0 ms | 1.47 s | 1.24 s | +18.6% | 11 |
| no-op | 50 | 0 ms | 283 ms | 216 ms | +31.1% | 11 |
| shared-3 | 50 | 0 ms | 3.39 s | 2.86 s | +18.2% | 11 |
| update-one | 50 | 0 ms | 563 ms | 477 ms | +17.9% | 11 |
| warm | 50 | 0 ms | 948 ms | 807 ms | +17.5% | 11 |
| add-one | 50 | 50 ms | 751 ms | 634 ms | +18.5% | 11 |
| clean-ci | 50 | 50 ms | 2.58 s | 2.38 s | +8.3% | 11 |
| cold | 50 | 50 ms | 1.94 s | 1.74 s | +11.5% | 11 |
| no-op | 50 | 50 ms | 270 ms | 220 ms | +23.1% | 11 |
| shared-3 | 50 | 50 ms | 4.48 s | 4.04 s | +11.0% | 11 |
| update-one | 50 | 50 ms | 650 ms | 529 ms | +22.8% | 11 |
| warm | 50 | 50 ms | 1.27 s | 1.18 s | +8.2% | 11 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 28.928 us/op | 25.176 us/op | +14.9% | 11 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 291.599 us/op | 253.159 us/op | +15.2% | 11 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2952.257 us/op | 2575.690 us/op | +14.6% | 11 |
| ManifestBenchmark.manifest (dependencies=5) | 13.418 us/op | 9.525 us/op | +40.9% | 11 |
| ManifestBenchmark.manifest (dependencies=50) | 123.120 us/op | 88.834 us/op | +38.6% | 11 |
| ManifestBenchmark.manifest (dependencies=500) | 1225.084 us/op | 882.862 us/op | +38.8% | 11 |
| ManifestBenchmark.toml (dependencies=5) | 4.731 us/op | 3.496 us/op | +35.3% | 11 |
| ManifestBenchmark.toml (dependencies=50) | 43.812 us/op | 31.989 us/op | +37.0% | 11 |
| ManifestBenchmark.toml (dependencies=500) | 417.475 us/op | 318.879 us/op | +30.9% | 11 |
| ResolveBenchmark.resolve (packages=10) | 376.689 us/op | 265.886 us/op | +41.7% | 11 |
| ResolveBenchmark.resolve (packages=100) | 2216.199 us/op | 1289.821 us/op | +71.8% | 11 |
| ResolveBenchmark.resolve (packages=500) | 11999.810 us/op | 8146.178 us/op | +47.3% | 11 |
