# Ingot benchmark history

Generated from 6 recorded runs under `runs/`; `index.html` has the charts. Latest run: `2d6f1a8` on 2026-12-04 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 463 ms | 641 ms | -27.9% | 6 |
| clean-ci | 10 | 0 ms | 961 ms | 1.29 s | -25.7% | 6 |
| cold | 10 | 0 ms | 975 ms | 1.29 s | -24.6% | 6 |
| no-op | 10 | 0 ms | 222 ms | 429 ms | -48.2% | 6 |
| shared-3 | 10 | 0 ms | 2.28 s | 3.10 s | -26.3% | 6 |
| update-one | 10 | 0 ms | 389 ms | 524 ms | -25.8% | 6 |
| warm | 10 | 0 ms | 649 ms | 856 ms | -24.2% | 6 |
| add-one | 10 | 50 ms | 528 ms | 711 ms | -25.7% | 6 |
| clean-ci | 10 | 50 ms | 1.36 s | 1.68 s | -18.9% | 6 |
| cold | 10 | 50 ms | 1.33 s | 1.67 s | -20.4% | 6 |
| no-op | 10 | 50 ms | 219 ms | 295 ms | -25.9% | 6 |
| shared-3 | 10 | 50 ms | 3.22 s | 4.07 s | -20.9% | 6 |
| update-one | 10 | 50 ms | 452 ms | 578 ms | -21.7% | 6 |
| warm | 10 | 50 ms | 933 ms | 1.15 s | -18.9% | 6 |
| add-one | 50 | 0 ms | 805 ms | 1.07 s | -24.8% | 6 |
| clean-ci | 50 | 0 ms | 2.09 s | 3.35 s | -37.5% | 6 |
| cold | 50 | 0 ms | 1.78 s | 3.36 s | -47.0% | 6 |
| no-op | 50 | 0 ms | 294 ms | 398 ms | -26.2% | 6 |
| shared-3 | 50 | 0 ms | 3.99 s | 7.25 s | -44.9% | 6 |
| update-one | 50 | 0 ms | 686 ms | 955 ms | -28.2% | 6 |
| warm | 50 | 0 ms | 1.12 s | 1.93 s | -42.2% | 6 |
| add-one | 50 | 50 ms | 862 ms | 1.16 s | -25.4% | 6 |
| clean-ci | 50 | 50 ms | 2.75 s | 4.06 s | -32.2% | 6 |
| cold | 50 | 50 ms | 2.15 s | 4.07 s | -47.2% | 6 |
| no-op | 50 | 50 ms | 295 ms | 396 ms | -25.5% | 6 |
| shared-3 | 50 | 50 ms | 4.97 s | 8.98 s | -44.6% | 6 |
| update-one | 50 | 50 ms | 715 ms | 966 ms | -26.0% | 6 |
| warm | 50 | 50 ms | 1.38 s | 2.42 s | -42.9% | 6 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.254 us/op | 29.444 us/op | -14.2% | 6 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 255.158 us/op | 295.413 us/op | -13.6% | 6 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2620.604 us/op | 2996.405 us/op | -12.5% | 6 |
| ManifestBenchmark.manifest (dependencies=5) | 7.239 us/op | 10.406 us/op | -30.4% | 6 |
| ManifestBenchmark.manifest (dependencies=50) | 65.032 us/op | 111.288 us/op | -41.6% | 6 |
| ManifestBenchmark.manifest (dependencies=500) | 637.625 us/op | 954.782 us/op | -33.2% | 6 |
| ManifestBenchmark.toml (dependencies=5) | 3.553 us/op | 4.645 us/op | -23.5% | 6 |
| ManifestBenchmark.toml (dependencies=50) | 32.260 us/op | 41.470 us/op | -22.2% | 6 |
| ManifestBenchmark.toml (dependencies=500) | 319.135 us/op | 416.120 us/op | -23.3% | 6 |
| ResolveBenchmark.resolve (packages=10) | 527.296 us/op | 432.262 us/op | +22.0% | 6 |
| ResolveBenchmark.resolve (packages=100) | 3691.510 us/op | 1707.631 us/op | +116.2% | 6 |
| ResolveBenchmark.resolve (packages=500) | 21885.185 us/op | 8683.686 us/op | +152.0% | 6 |
