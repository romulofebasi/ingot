# Ingot benchmark history

Generated from 10 recorded runs under `runs/`; `index.html` has the charts. Latest run: `0a721f8` on 2026-12-04 (push, v0.10.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 391 ms | 487 ms | -19.7% | 10 |
| clean-ci | 10 | 0 ms | 822 ms | 983 ms | -16.3% | 10 |
| cold | 10 | 0 ms | 845 ms | 1.01 s | -16.1% | 10 |
| no-op | 10 | 0 ms | 172 ms | 229 ms | -25.1% | 10 |
| shared-3 | 10 | 0 ms | 1.94 s | 2.31 s | -16.3% | 10 |
| update-one | 10 | 0 ms | 329 ms | 397 ms | -17.2% | 10 |
| warm | 10 | 0 ms | 553 ms | 668 ms | -17.3% | 10 |
| add-one | 10 | 50 ms | 447 ms | 543 ms | -17.6% | 10 |
| clean-ci | 10 | 50 ms | 1.20 s | 1.34 s | -10.9% | 10 |
| cold | 10 | 50 ms | 1.22 s | 1.33 s | -8.9% | 10 |
| no-op | 10 | 50 ms | 172 ms | 230 ms | -25.4% | 10 |
| shared-3 | 10 | 50 ms | 2.85 s | 3.25 s | -12.2% | 10 |
| update-one | 10 | 50 ms | 370 ms | 466 ms | -20.5% | 10 |
| warm | 10 | 50 ms | 857 ms | 955 ms | -10.3% | 10 |
| add-one | 50 | 0 ms | 562 ms | 779 ms | -27.9% | 10 |
| clean-ci | 50 | 0 ms | 1.60 s | 2.10 s | -23.7% | 10 |
| cold | 50 | 0 ms | 1.24 s | 1.78 s | -30.7% | 10 |
| no-op | 50 | 0 ms | 216 ms | 307 ms | -29.7% | 10 |
| shared-3 | 50 | 0 ms | 2.86 s | 3.95 s | -27.6% | 10 |
| update-one | 50 | 0 ms | 477 ms | 692 ms | -31.0% | 10 |
| warm | 50 | 0 ms | 807 ms | 1.10 s | -27.0% | 10 |
| add-one | 50 | 50 ms | 634 ms | 850 ms | -25.5% | 10 |
| clean-ci | 50 | 50 ms | 2.38 s | 2.78 s | -14.5% | 10 |
| cold | 50 | 50 ms | 1.74 s | 2.17 s | -19.8% | 10 |
| no-op | 50 | 50 ms | 220 ms | 296 ms | -25.9% | 10 |
| shared-3 | 50 | 50 ms | 4.04 s | 5.09 s | -20.7% | 10 |
| update-one | 50 | 50 ms | 529 ms | 730 ms | -27.5% | 10 |
| warm | 50 | 50 ms | 1.18 s | 1.42 s | -16.9% | 10 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.176 us/op | 25.295 us/op | -0.5% | 10 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 253.159 us/op | 254.710 us/op | -0.6% | 10 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2575.690 us/op | 2584.496 us/op | -0.3% | 10 |
| ManifestBenchmark.manifest (dependencies=5) | 9.525 us/op | 7.498 us/op | +27.0% | 10 |
| ManifestBenchmark.manifest (dependencies=50) | 88.834 us/op | 67.005 us/op | +32.6% | 10 |
| ManifestBenchmark.manifest (dependencies=500) | 882.862 us/op | 631.688 us/op | +39.8% | 10 |
| ManifestBenchmark.toml (dependencies=5) | 3.496 us/op | 3.544 us/op | -1.4% | 10 |
| ManifestBenchmark.toml (dependencies=50) | 31.989 us/op | 32.622 us/op | -1.9% | 10 |
| ManifestBenchmark.toml (dependencies=500) | 318.879 us/op | 321.855 us/op | -0.9% | 10 |
| ResolveBenchmark.resolve (packages=10) | 265.886 us/op | 442.491 us/op | -39.9% | 10 |
| ResolveBenchmark.resolve (packages=100) | 1289.821 us/op | 3668.759 us/op | -64.8% | 10 |
| ResolveBenchmark.resolve (packages=500) | 8146.178 us/op | 22988.590 us/op | -64.6% | 10 |
