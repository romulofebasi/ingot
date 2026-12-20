# Ingot benchmark history

Generated from 20 recorded runs under `runs/`; `index.html` has the charts. Latest run: `6744afe` on 2026-12-20 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 439 ms | 455 ms | -3.4% | 20 |
| clean-ci | 10 | 0 ms | 891 ms | 919 ms | -3.0% | 20 |
| cold | 10 | 0 ms | 896 ms | 925 ms | -3.2% | 20 |
| no-op | 10 | 0 ms | 213 ms | 224 ms | -4.9% | 20 |
| shared-3 | 10 | 0 ms | 2.12 s | 2.18 s | -2.5% | 20 |
| update-one | 10 | 0 ms | 373 ms | 387 ms | -3.7% | 20 |
| warm | 10 | 0 ms | 619 ms | 630 ms | -1.7% | 20 |
| add-one | 10 | 50 ms | 513 ms | 525 ms | -2.3% | 20 |
| clean-ci | 10 | 50 ms | 1.27 s | 1.30 s | -2.8% | 20 |
| cold | 10 | 50 ms | 1.26 s | 1.30 s | -3.0% | 20 |
| no-op | 10 | 50 ms | 211 ms | 223 ms | -5.7% | 20 |
| shared-3 | 10 | 50 ms | 3.05 s | 3.14 s | -2.8% | 20 |
| update-one | 10 | 50 ms | 421 ms | 443 ms | -5.0% | 20 |
| warm | 10 | 50 ms | 906 ms | 920 ms | -1.5% | 20 |
| add-one | 50 | 0 ms | 634 ms | 665 ms | -4.6% | 20 |
| clean-ci | 50 | 0 ms | 1.69 s | 1.82 s | -7.2% | 20 |
| cold | 50 | 0 ms | 1.28 s | 1.45 s | -11.3% | 20 |
| no-op | 50 | 0 ms | 261 ms | 275 ms | -4.9% | 20 |
| shared-3 | 50 | 0 ms | 3.15 s | 3.40 s | -7.2% | 20 |
| update-one | 50 | 0 ms | 544 ms | 588 ms | -7.4% | 20 |
| warm | 50 | 0 ms | 912 ms | 971 ms | -6.1% | 20 |
| add-one | 50 | 50 ms | 709 ms | 754 ms | -6.0% | 20 |
| clean-ci | 50 | 50 ms | 2.43 s | 2.57 s | -5.6% | 20 |
| cold | 50 | 50 ms | 1.81 s | 1.93 s | -6.2% | 20 |
| no-op | 50 | 50 ms | 259 ms | 280 ms | -7.5% | 20 |
| shared-3 | 50 | 50 ms | 4.31 s | 4.54 s | -5.0% | 20 |
| update-one | 50 | 50 ms | 606 ms | 653 ms | -7.2% | 20 |
| warm | 50 | 50 ms | 1.25 s | 1.28 s | -2.8% | 20 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 31.866 us/op | 28.905 us/op | +10.2% | 20 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 317.905 us/op | 292.084 us/op | +8.8% | 20 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 3280.212 us/op | 2946.230 us/op | +11.3% | 20 |
| ManifestBenchmark.manifest (dependencies=5) | 11.744 us/op | 13.045 us/op | -10.0% | 20 |
| ManifestBenchmark.manifest (dependencies=50) | 106.339 us/op | 123.238 us/op | -13.7% | 20 |
| ManifestBenchmark.manifest (dependencies=500) | 1073.593 us/op | 1239.534 us/op | -13.4% | 20 |
| ManifestBenchmark.toml (dependencies=5) | 4.014 us/op | 4.798 us/op | -16.3% | 20 |
| ManifestBenchmark.toml (dependencies=50) | 35.853 us/op | 42.453 us/op | -15.5% | 20 |
| ManifestBenchmark.toml (dependencies=500) | 346.298 us/op | 415.651 us/op | -16.7% | 20 |
| ResolveBenchmark.resolve (packages=10) | 702.805 us/op | 815.575 us/op | -13.8% | 20 |
| ResolveBenchmark.resolve (packages=100) | 3347.949 us/op | 3995.012 us/op | -16.2% | 20 |
| ResolveBenchmark.resolve (packages=500) | 16726.187 us/op | 18353.875 us/op | -8.9% | 20 |
