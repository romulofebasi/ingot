# Ingot benchmark history

Generated from 4 recorded runs under `runs/`; `index.html` has the charts. Latest run: `bacf0f6` on 2026-12-01 (push, v0.7.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 522 ms | 516 ms | +1.1% | 4 |
| clean-ci | 10 | 0 ms | 1.12 s | 1.11 s | +1.3% | 4 |
| cold | 10 | 0 ms | 1.10 s | 1.09 s | +0.6% | 4 |
| no-op | 10 | 0 ms | 227 ms | 226 ms | +0.5% | 4 |
| shared-3 | 10 | 0 ms | 2.65 s | 2.57 s | +3.3% | 4 |
| update-one | 10 | 0 ms | 436 ms | 412 ms | +5.8% | 4 |
| warm | 10 | 0 ms | 718 ms | 721 ms | -0.3% | 4 |
| add-one | 10 | 50 ms | 590 ms | 583 ms | +1.3% | 4 |
| clean-ci | 10 | 50 ms | 1.59 s | 1.46 s | +8.9% | 4 |
| cold | 10 | 50 ms | 1.48 s | 1.45 s | +2.6% | 4 |
| no-op | 10 | 50 ms | 220 ms | 226 ms | -2.3% | 4 |
| shared-3 | 10 | 50 ms | 3.70 s | 3.56 s | +4.1% | 4 |
| update-one | 10 | 50 ms | 465 ms | 458 ms | +1.5% | 4 |
| warm | 10 | 50 ms | 998 ms | 985 ms | +1.3% | 4 |
| add-one | 50 | 0 ms | 953 ms | 845 ms | +12.8% | 4 |
| clean-ci | 50 | 0 ms | 3.05 s | 2.73 s | +11.6% | 4 |
| cold | 50 | 0 ms | 2.79 s | 2.71 s | +3.0% | 4 |
| no-op | 50 | 0 ms | 295 ms | 294 ms | +0.5% | 4 |
| shared-3 | 50 | 0 ms | 6.30 s | 5.93 s | +6.1% | 4 |
| update-one | 50 | 0 ms | 800 ms | 697 ms | +14.8% | 4 |
| warm | 50 | 0 ms | 1.76 s | 1.57 s | +12.6% | 4 |
| add-one | 50 | 50 ms | 966 ms | 893 ms | +8.2% | 4 |
| clean-ci | 50 | 50 ms | 3.72 s | 3.38 s | +9.8% | 4 |
| cold | 50 | 50 ms | 3.70 s | 3.42 s | +8.4% | 4 |
| no-op | 50 | 50 ms | 290 ms | 296 ms | -2.0% | 4 |
| shared-3 | 50 | 50 ms | 8.00 s | 7.62 s | +5.0% | 4 |
| update-one | 50 | 50 ms | 763 ms | 738 ms | +3.3% | 4 |
| warm | 50 | 50 ms | 2.12 s | 2.09 s | +1.4% | 4 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.364 us/op | 25.329 us/op | +0.1% | 4 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 255.106 us/op | 254.386 us/op | +0.3% | 4 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2606.594 us/op | 2597.540 us/op | +0.3% | 4 |
| ManifestBenchmark.manifest (dependencies=5) | 7.565 us/op | 7.635 us/op | -0.9% | 4 |
| ManifestBenchmark.manifest (dependencies=50) | 64.896 us/op | 66.917 us/op | -3.0% | 4 |
| ManifestBenchmark.manifest (dependencies=500) | 661.987 us/op | 628.802 us/op | +5.3% | 4 |
| ManifestBenchmark.toml (dependencies=5) | 3.580 us/op | 3.599 us/op | -0.5% | 4 |
| ManifestBenchmark.toml (dependencies=50) | 32.387 us/op | 32.496 us/op | -0.3% | 4 |
| ManifestBenchmark.toml (dependencies=500) | 321.319 us/op | 327.682 us/op | -1.9% | 4 |
| ResolveBenchmark.resolve (packages=10) | 184.688 us/op | 160.939 us/op | +14.8% | 4 |
| ResolveBenchmark.resolve (packages=100) | 763.390 us/op | 898.445 us/op | -15.0% | 4 |
| ResolveBenchmark.resolve (packages=500) | 2886.029 us/op | 2873.518 us/op | +0.4% | 4 |
