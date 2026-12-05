# Ingot benchmark history

Generated from 13 recorded runs under `runs/`; `index.html` has the charts. Latest run: `0dc99a0` on 2026-12-05 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 415 ms | 355 ms | +16.7% | 13 |
| clean-ci | 10 | 0 ms | 882 ms | 783 ms | +12.6% | 13 |
| cold | 10 | 0 ms | 882 ms | 801 ms | +10.0% | 13 |
| no-op | 10 | 0 ms | 204 ms | 155 ms | +31.6% | 13 |
| shared-3 | 10 | 0 ms | 2.10 s | 1.77 s | +18.1% | 13 |
| update-one | 10 | 0 ms | 364 ms | 279 ms | +30.6% | 13 |
| warm | 10 | 0 ms | 609 ms | 513 ms | +18.7% | 13 |
| add-one | 10 | 50 ms | 499 ms | 434 ms | +14.8% | 13 |
| clean-ci | 10 | 50 ms | 1.26 s | 1.16 s | +8.2% | 13 |
| cold | 10 | 50 ms | 1.25 s | 1.17 s | +7.2% | 13 |
| no-op | 10 | 50 ms | 200 ms | 161 ms | +24.2% | 13 |
| shared-3 | 10 | 50 ms | 3.04 s | 2.78 s | +9.2% | 13 |
| update-one | 10 | 50 ms | 421 ms | 346 ms | +21.9% | 13 |
| warm | 10 | 50 ms | 909 ms | 809 ms | +12.4% | 13 |
| add-one | 50 | 0 ms | 611 ms | 491 ms | +24.3% | 13 |
| clean-ci | 50 | 0 ms | 1.66 s | 1.49 s | +11.6% | 13 |
| cold | 50 | 0 ms | 1.31 s | 1.14 s | +15.3% | 13 |
| no-op | 50 | 0 ms | 246 ms | 181 ms | +35.3% | 13 |
| shared-3 | 50 | 0 ms | 3.11 s | 2.66 s | +17.0% | 13 |
| update-one | 50 | 0 ms | 536 ms | 424 ms | +26.3% | 13 |
| warm | 50 | 0 ms | 877 ms | 745 ms | +17.7% | 13 |
| add-one | 50 | 50 ms | 688 ms | 588 ms | +17.1% | 13 |
| clean-ci | 50 | 50 ms | 2.42 s | 2.30 s | +5.3% | 13 |
| cold | 50 | 50 ms | 1.79 s | 1.70 s | +5.5% | 13 |
| no-op | 50 | 50 ms | 253 ms | 184 ms | +37.2% | 13 |
| shared-3 | 50 | 50 ms | 4.29 s | 3.88 s | +10.6% | 13 |
| update-one | 50 | 50 ms | 591 ms | 513 ms | +15.2% | 13 |
| warm | 50 | 50 ms | 1.24 s | 1.09 s | +13.7% | 13 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 31.214 us/op | 21.364 us/op | +46.1% | 13 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 313.233 us/op | 213.277 us/op | +46.9% | 13 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 3199.013 us/op | 2150.195 us/op | +48.8% | 13 |
| ManifestBenchmark.manifest (dependencies=5) | 11.927 us/op | 7.044 us/op | +69.3% | 13 |
| ManifestBenchmark.manifest (dependencies=50) | 107.083 us/op | 61.915 us/op | +73.0% | 13 |
| ManifestBenchmark.manifest (dependencies=500) | 1040.909 us/op | 657.347 us/op | +58.3% | 13 |
| ManifestBenchmark.toml (dependencies=5) | 3.971 us/op | 2.298 us/op | +72.8% | 13 |
| ManifestBenchmark.toml (dependencies=50) | 36.346 us/op | 20.655 us/op | +76.0% | 13 |
| ManifestBenchmark.toml (dependencies=500) | 345.509 us/op | 209.262 us/op | +65.1% | 13 |
| ResolveBenchmark.resolve (packages=10) | 346.768 us/op | 225.967 us/op | +53.5% | 13 |
| ResolveBenchmark.resolve (packages=100) | 2151.858 us/op | 963.516 us/op | +123.3% | 13 |
| ResolveBenchmark.resolve (packages=500) | 11724.016 us/op | 5884.283 us/op | +99.2% | 13 |
