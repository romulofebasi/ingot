# Ingot benchmark history

Generated from 12 recorded runs under `runs/`; `index.html` has the charts. Latest run: `e4a8dd9` on 2026-12-05 (push, v0.11.1). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 355 ms | 457 ms | -22.2% | 12 |
| clean-ci | 10 | 0 ms | 783 ms | 937 ms | -16.4% | 12 |
| cold | 10 | 0 ms | 801 ms | 945 ms | -15.2% | 12 |
| no-op | 10 | 0 ms | 155 ms | 229 ms | -32.1% | 12 |
| shared-3 | 10 | 0 ms | 1.77 s | 2.20 s | -19.4% | 12 |
| update-one | 10 | 0 ms | 279 ms | 428 ms | -34.9% | 12 |
| warm | 10 | 0 ms | 513 ms | 632 ms | -18.8% | 12 |
| add-one | 10 | 50 ms | 434 ms | 531 ms | -18.2% | 12 |
| clean-ci | 10 | 50 ms | 1.16 s | 1.32 s | -11.8% | 12 |
| cold | 10 | 50 ms | 1.17 s | 1.31 s | -10.7% | 12 |
| no-op | 10 | 50 ms | 161 ms | 216 ms | -25.6% | 12 |
| shared-3 | 10 | 50 ms | 2.78 s | 3.17 s | -12.5% | 12 |
| update-one | 10 | 50 ms | 346 ms | 441 ms | -21.5% | 12 |
| warm | 10 | 50 ms | 809 ms | 918 ms | -11.9% | 12 |
| add-one | 50 | 0 ms | 491 ms | 677 ms | -27.4% | 12 |
| clean-ci | 50 | 0 ms | 1.49 s | 1.83 s | -18.6% | 12 |
| cold | 50 | 0 ms | 1.14 s | 1.47 s | -22.3% | 12 |
| no-op | 50 | 0 ms | 181 ms | 283 ms | -35.8% | 12 |
| shared-3 | 50 | 0 ms | 2.66 s | 3.39 s | -21.5% | 12 |
| update-one | 50 | 0 ms | 424 ms | 563 ms | -24.6% | 12 |
| warm | 50 | 0 ms | 745 ms | 948 ms | -21.4% | 12 |
| add-one | 50 | 50 ms | 588 ms | 751 ms | -21.7% | 12 |
| clean-ci | 50 | 50 ms | 2.30 s | 2.58 s | -10.8% | 12 |
| cold | 50 | 50 ms | 1.70 s | 1.94 s | -12.3% | 12 |
| no-op | 50 | 50 ms | 184 ms | 270 ms | -31.9% | 12 |
| shared-3 | 50 | 50 ms | 3.88 s | 4.48 s | -13.4% | 12 |
| update-one | 50 | 50 ms | 513 ms | 650 ms | -21.0% | 12 |
| warm | 50 | 50 ms | 1.09 s | 1.27 s | -14.5% | 12 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 21.364 us/op | 28.928 us/op | -26.1% | 12 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 213.277 us/op | 291.599 us/op | -26.9% | 12 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2150.195 us/op | 2952.257 us/op | -27.2% | 12 |
| ManifestBenchmark.manifest (dependencies=5) | 7.044 us/op | 13.418 us/op | -47.5% | 12 |
| ManifestBenchmark.manifest (dependencies=50) | 61.915 us/op | 123.120 us/op | -49.7% | 12 |
| ManifestBenchmark.manifest (dependencies=500) | 657.347 us/op | 1225.084 us/op | -46.3% | 12 |
| ManifestBenchmark.toml (dependencies=5) | 2.298 us/op | 4.731 us/op | -51.4% | 12 |
| ManifestBenchmark.toml (dependencies=50) | 20.655 us/op | 43.812 us/op | -52.9% | 12 |
| ManifestBenchmark.toml (dependencies=500) | 209.262 us/op | 417.475 us/op | -49.9% | 12 |
| ResolveBenchmark.resolve (packages=10) | 225.967 us/op | 376.689 us/op | -40.0% | 12 |
| ResolveBenchmark.resolve (packages=100) | 963.516 us/op | 2216.199 us/op | -56.5% | 12 |
| ResolveBenchmark.resolve (packages=500) | 5884.283 us/op | 11999.810 us/op | -51.0% | 12 |
