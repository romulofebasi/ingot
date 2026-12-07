# Ingot benchmark history

Generated from 19 recorded runs under `runs/`; `index.html` has the charts. Latest run: `6744afe` on 2026-12-07 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 455 ms | 463 ms | -1.7% | 19 |
| clean-ci | 10 | 0 ms | 919 ms | 928 ms | -1.0% | 19 |
| cold | 10 | 0 ms | 925 ms | 954 ms | -3.0% | 19 |
| no-op | 10 | 0 ms | 224 ms | 235 ms | -4.9% | 19 |
| shared-3 | 10 | 0 ms | 2.18 s | 2.21 s | -1.5% | 19 |
| update-one | 10 | 0 ms | 387 ms | 389 ms | -0.5% | 19 |
| warm | 10 | 0 ms | 630 ms | 632 ms | -0.4% | 19 |
| add-one | 10 | 50 ms | 525 ms | 530 ms | -0.9% | 19 |
| clean-ci | 10 | 50 ms | 1.30 s | 1.30 s | +0.2% | 19 |
| cold | 10 | 50 ms | 1.30 s | 1.30 s | -0.2% | 19 |
| no-op | 10 | 50 ms | 223 ms | 223 ms | +0.3% | 19 |
| shared-3 | 10 | 50 ms | 3.14 s | 3.14 s | -0.2% | 19 |
| update-one | 10 | 50 ms | 443 ms | 437 ms | +1.5% | 19 |
| warm | 10 | 50 ms | 920 ms | 916 ms | +0.4% | 19 |
| add-one | 50 | 0 ms | 665 ms | 744 ms | -10.7% | 19 |
| clean-ci | 50 | 0 ms | 1.82 s | 1.84 s | -1.1% | 19 |
| cold | 50 | 0 ms | 1.45 s | 1.46 s | -0.7% | 19 |
| no-op | 50 | 0 ms | 275 ms | 277 ms | -0.7% | 19 |
| shared-3 | 50 | 0 ms | 3.40 s | 3.49 s | -2.6% | 19 |
| update-one | 50 | 0 ms | 588 ms | 595 ms | -1.2% | 19 |
| warm | 50 | 0 ms | 971 ms | 958 ms | +1.3% | 19 |
| add-one | 50 | 50 ms | 754 ms | 760 ms | -0.8% | 19 |
| clean-ci | 50 | 50 ms | 2.57 s | 2.56 s | +0.4% | 19 |
| cold | 50 | 50 ms | 1.93 s | 1.97 s | -1.7% | 19 |
| no-op | 50 | 50 ms | 280 ms | 275 ms | +2.0% | 19 |
| shared-3 | 50 | 50 ms | 4.54 s | 4.59 s | -1.1% | 19 |
| update-one | 50 | 50 ms | 653 ms | 660 ms | -1.2% | 19 |
| warm | 50 | 50 ms | 1.28 s | 1.29 s | -0.9% | 19 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 28.905 us/op | 28.872 us/op | +0.1% | 19 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 292.084 us/op | 290.581 us/op | +0.5% | 19 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2946.230 us/op | 2948.539 us/op | -0.1% | 19 |
| ManifestBenchmark.manifest (dependencies=5) | 13.045 us/op | 13.222 us/op | -1.3% | 19 |
| ManifestBenchmark.manifest (dependencies=50) | 123.238 us/op | 125.216 us/op | -1.6% | 19 |
| ManifestBenchmark.manifest (dependencies=500) | 1239.534 us/op | 1215.658 us/op | +2.0% | 19 |
| ManifestBenchmark.toml (dependencies=5) | 4.798 us/op | 4.645 us/op | +3.3% | 19 |
| ManifestBenchmark.toml (dependencies=50) | 42.453 us/op | 43.097 us/op | -1.5% | 19 |
| ManifestBenchmark.toml (dependencies=500) | 415.651 us/op | 444.012 us/op | -6.4% | 19 |
| ResolveBenchmark.resolve (packages=10) | 815.575 us/op | 919.525 us/op | -11.3% | 19 |
| ResolveBenchmark.resolve (packages=100) | 3995.012 us/op | 3299.655 us/op | +21.1% | 19 |
| ResolveBenchmark.resolve (packages=500) | 18353.875 us/op | 19851.218 us/op | -7.5% | 19 |
