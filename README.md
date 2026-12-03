# Ingot benchmark history

Generated from 5 recorded runs under `runs/`; `index.html` has the charts. Latest run: `858986f` on 2026-12-03 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 641 ms | 522 ms | +22.8% | 5 |
| clean-ci | 10 | 0 ms | 1.29 s | 1.12 s | +15.1% | 5 |
| cold | 10 | 0 ms | 1.29 s | 1.10 s | +17.6% | 5 |
| no-op | 10 | 0 ms | 429 ms | 227 ms | +89.0% | 5 |
| shared-3 | 10 | 0 ms | 3.10 s | 2.65 s | +16.8% | 5 |
| update-one | 10 | 0 ms | 524 ms | 436 ms | +20.1% | 5 |
| warm | 10 | 0 ms | 856 ms | 718 ms | +19.2% | 5 |
| add-one | 10 | 50 ms | 711 ms | 590 ms | +20.5% | 5 |
| clean-ci | 10 | 50 ms | 1.68 s | 1.59 s | +5.2% | 5 |
| cold | 10 | 50 ms | 1.67 s | 1.48 s | +12.6% | 5 |
| no-op | 10 | 50 ms | 295 ms | 220 ms | +33.8% | 5 |
| shared-3 | 10 | 50 ms | 4.07 s | 3.70 s | +10.0% | 5 |
| update-one | 10 | 50 ms | 578 ms | 465 ms | +24.2% | 5 |
| warm | 10 | 50 ms | 1.15 s | 998 ms | +15.4% | 5 |
| add-one | 50 | 0 ms | 1.07 s | 953 ms | +12.3% | 5 |
| clean-ci | 50 | 0 ms | 3.35 s | 3.05 s | +9.8% | 5 |
| cold | 50 | 0 ms | 3.36 s | 2.79 s | +20.1% | 5 |
| no-op | 50 | 0 ms | 398 ms | 295 ms | +34.8% | 5 |
| shared-3 | 50 | 0 ms | 7.25 s | 6.30 s | +15.1% | 5 |
| update-one | 50 | 0 ms | 955 ms | 800 ms | +19.4% | 5 |
| warm | 50 | 0 ms | 1.93 s | 1.76 s | +9.5% | 5 |
| add-one | 50 | 50 ms | 1.16 s | 966 ms | +19.6% | 5 |
| clean-ci | 50 | 50 ms | 4.06 s | 3.72 s | +9.3% | 5 |
| cold | 50 | 50 ms | 4.07 s | 3.70 s | +9.8% | 5 |
| no-op | 50 | 50 ms | 396 ms | 290 ms | +36.5% | 5 |
| shared-3 | 50 | 50 ms | 8.98 s | 8.00 s | +12.2% | 5 |
| update-one | 50 | 50 ms | 966 ms | 763 ms | +26.6% | 5 |
| warm | 50 | 50 ms | 2.42 s | 2.12 s | +14.3% | 5 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 29.444 us/op | 25.364 us/op | +16.1% | 5 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 295.413 us/op | 255.106 us/op | +15.8% | 5 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2996.405 us/op | 2606.594 us/op | +15.0% | 5 |
| ManifestBenchmark.manifest (dependencies=5) | 10.406 us/op | 7.565 us/op | +37.5% | 5 |
| ManifestBenchmark.manifest (dependencies=50) | 111.288 us/op | 64.896 us/op | +71.5% | 5 |
| ManifestBenchmark.manifest (dependencies=500) | 954.782 us/op | 661.987 us/op | +44.2% | 5 |
| ManifestBenchmark.toml (dependencies=5) | 4.645 us/op | 3.580 us/op | +29.8% | 5 |
| ManifestBenchmark.toml (dependencies=50) | 41.470 us/op | 32.387 us/op | +28.0% | 5 |
| ManifestBenchmark.toml (dependencies=500) | 416.120 us/op | 321.319 us/op | +29.5% | 5 |
| ResolveBenchmark.resolve (packages=10) | 432.262 us/op | 184.688 us/op | +134.0% | 5 |
| ResolveBenchmark.resolve (packages=100) | 1707.631 us/op | 763.390 us/op | +123.7% | 5 |
| ResolveBenchmark.resolve (packages=500) | 8683.686 us/op | 2886.029 us/op | +200.9% | 5 |
