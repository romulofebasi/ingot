# Ingot benchmark history

Generated from 16 recorded runs under `runs/`; `index.html` has the charts. Latest run: `9236ab1` on 2026-12-06 (schedule, main). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 449 ms | 354 ms | +27.0% | 16 |
| clean-ci | 10 | 0 ms | 924 ms | 779 ms | +18.5% | 16 |
| cold | 10 | 0 ms | 920 ms | 787 ms | +17.0% | 16 |
| no-op | 10 | 0 ms | 221 ms | 163 ms | +35.7% | 16 |
| shared-3 | 10 | 0 ms | 2.19 s | 1.81 s | +20.7% | 16 |
| update-one | 10 | 0 ms | 386 ms | 289 ms | +33.4% | 16 |
| warm | 10 | 0 ms | 614 ms | 524 ms | +17.2% | 16 |
| add-one | 10 | 50 ms | 542 ms | 412 ms | +31.6% | 16 |
| clean-ci | 10 | 50 ms | 1.33 s | 1.15 s | +15.4% | 16 |
| cold | 10 | 50 ms | 1.30 s | 1.14 s | +13.9% | 16 |
| no-op | 10 | 50 ms | 237 ms | 162 ms | +46.8% | 16 |
| shared-3 | 10 | 50 ms | 3.31 s | 2.77 s | +19.5% | 16 |
| update-one | 10 | 50 ms | 452 ms | 346 ms | +30.7% | 16 |
| warm | 10 | 50 ms | 922 ms | 816 ms | +13.1% | 16 |
| add-one | 50 | 0 ms | 775 ms | 497 ms | +55.8% | 16 |
| clean-ci | 50 | 0 ms | 1.96 s | 1.46 s | +33.9% | 16 |
| cold | 50 | 0 ms | 1.55 s | 1.10 s | +40.9% | 16 |
| no-op | 50 | 0 ms | 297 ms | 201 ms | +47.6% | 16 |
| shared-3 | 50 | 0 ms | 3.63 s | 2.55 s | +42.4% | 16 |
| update-one | 50 | 0 ms | 658 ms | 424 ms | +55.4% | 16 |
| warm | 50 | 0 ms | 1.03 s | 743 ms | +38.7% | 16 |
| add-one | 50 | 50 ms | 823 ms | 570 ms | +44.3% | 16 |
| clean-ci | 50 | 50 ms | 2.70 s | 2.19 s | +23.1% | 16 |
| cold | 50 | 50 ms | 2.07 s | 1.61 s | +28.6% | 16 |
| no-op | 50 | 50 ms | 305 ms | 188 ms | +62.3% | 16 |
| shared-3 | 50 | 50 ms | 4.83 s | 3.83 s | +26.2% | 16 |
| update-one | 50 | 50 ms | 702 ms | 471 ms | +49.1% | 16 |
| warm | 50 | 50 ms | 1.37 s | 1.10 s | +24.8% | 16 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 28.943 us/op | 24.365 us/op | +18.8% | 16 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 291.315 us/op | 246.945 us/op | +18.0% | 16 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2946.271 us/op | 2588.284 us/op | +13.8% | 16 |
| ManifestBenchmark.manifest (dependencies=5) | 13.225 us/op | 8.849 us/op | +49.5% | 16 |
| ManifestBenchmark.manifest (dependencies=50) | 125.071 us/op | 81.057 us/op | +54.3% | 16 |
| ManifestBenchmark.manifest (dependencies=500) | 1230.216 us/op | 825.750 us/op | +49.0% | 16 |
| ManifestBenchmark.toml (dependencies=5) | 4.797 us/op | 3.241 us/op | +48.0% | 16 |
| ManifestBenchmark.toml (dependencies=50) | 43.924 us/op | 28.248 us/op | +55.5% | 16 |
| ManifestBenchmark.toml (dependencies=500) | 416.417 us/op | 296.192 us/op | +40.6% | 16 |
| ResolveBenchmark.resolve (packages=10) | 804.051 us/op | 222.043 us/op | +262.1% | 16 |
| ResolveBenchmark.resolve (packages=100) | 3600.517 us/op | 1406.058 us/op | +156.1% | 16 |
| ResolveBenchmark.resolve (packages=500) | 17429.020 us/op | 8651.941 us/op | +101.4% | 16 |
