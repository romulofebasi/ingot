# Ingot benchmark history

Generated from 17 recorded runs under `runs/`; `index.html` has the charts. Latest run: `9236ab1` on 2026-12-06 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 376 ms | 449 ms | -16.3% | 17 |
| clean-ci | 10 | 0 ms | 799 ms | 924 ms | -13.5% | 17 |
| cold | 10 | 0 ms | 779 ms | 920 ms | -15.4% | 17 |
| no-op | 10 | 0 ms | 185 ms | 221 ms | -16.4% | 17 |
| shared-3 | 10 | 0 ms | 1.84 s | 2.19 s | -15.9% | 17 |
| update-one | 10 | 0 ms | 303 ms | 386 ms | -21.5% | 17 |
| warm | 10 | 0 ms | 514 ms | 614 ms | -16.3% | 17 |
| add-one | 10 | 50 ms | 429 ms | 542 ms | -20.7% | 17 |
| clean-ci | 10 | 50 ms | 1.17 s | 1.33 s | -11.8% | 17 |
| cold | 10 | 50 ms | 1.16 s | 1.30 s | -10.5% | 17 |
| no-op | 10 | 50 ms | 168 ms | 237 ms | -29.1% | 17 |
| shared-3 | 10 | 50 ms | 2.79 s | 3.31 s | -15.5% | 17 |
| update-one | 10 | 50 ms | 357 ms | 452 ms | -21.1% | 17 |
| warm | 10 | 50 ms | 797 ms | 922 ms | -13.6% | 17 |
| add-one | 50 | 0 ms | 500 ms | 775 ms | -35.4% | 17 |
| clean-ci | 50 | 0 ms | 1.52 s | 1.96 s | -22.4% | 17 |
| cold | 50 | 0 ms | 1.18 s | 1.55 s | -24.2% | 17 |
| no-op | 50 | 0 ms | 184 ms | 297 ms | -38.1% | 17 |
| shared-3 | 50 | 0 ms | 2.55 s | 3.63 s | -29.7% | 17 |
| update-one | 50 | 0 ms | 423 ms | 658 ms | -35.8% | 17 |
| warm | 50 | 0 ms | 741 ms | 1.03 s | -28.0% | 17 |
| add-one | 50 | 50 ms | 549 ms | 823 ms | -33.3% | 17 |
| clean-ci | 50 | 50 ms | 2.22 s | 2.70 s | -17.8% | 17 |
| cold | 50 | 50 ms | 1.62 s | 2.07 s | -21.5% | 17 |
| no-op | 50 | 50 ms | 182 ms | 305 ms | -40.4% | 17 |
| shared-3 | 50 | 50 ms | 3.87 s | 4.83 s | -20.0% | 17 |
| update-one | 50 | 50 ms | 476 ms | 702 ms | -32.3% | 17 |
| warm | 50 | 50 ms | 1.08 s | 1.37 s | -21.0% | 17 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 21.577 us/op | 28.943 us/op | -25.5% | 17 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 211.304 us/op | 291.315 us/op | -27.5% | 17 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2177.647 us/op | 2946.271 us/op | -26.1% | 17 |
| ManifestBenchmark.manifest (dependencies=5) | 6.907 us/op | 13.225 us/op | -47.8% | 17 |
| ManifestBenchmark.manifest (dependencies=50) | 63.305 us/op | 125.071 us/op | -49.4% | 17 |
| ManifestBenchmark.manifest (dependencies=500) | 616.534 us/op | 1230.216 us/op | -49.9% | 17 |
| ManifestBenchmark.toml (dependencies=5) | 2.291 us/op | 4.797 us/op | -52.2% | 17 |
| ManifestBenchmark.toml (dependencies=50) | 20.641 us/op | 43.924 us/op | -53.0% | 17 |
| ManifestBenchmark.toml (dependencies=500) | 201.695 us/op | 416.417 us/op | -51.6% | 17 |
| ResolveBenchmark.resolve (packages=10) | 414.242 us/op | 804.051 us/op | -48.5% | 17 |
| ResolveBenchmark.resolve (packages=100) | 1547.896 us/op | 3600.517 us/op | -57.0% | 17 |
| ResolveBenchmark.resolve (packages=500) | 8537.420 us/op | 17429.020 us/op | -51.0% | 17 |
