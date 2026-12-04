# Ingot benchmark history

Generated from 7 recorded runs under `runs/`; `index.html` has the charts. Latest run: `8374678` on 2026-12-04 (push, v0.8.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 465 ms | 463 ms | +0.6% | 7 |
| clean-ci | 10 | 0 ms | 967 ms | 961 ms | +0.6% | 7 |
| cold | 10 | 0 ms | 966 ms | 975 ms | -0.9% | 7 |
| no-op | 10 | 0 ms | 227 ms | 222 ms | +2.0% | 7 |
| shared-3 | 10 | 0 ms | 2.31 s | 2.28 s | +1.1% | 7 |
| update-one | 10 | 0 ms | 408 ms | 389 ms | +5.1% | 7 |
| warm | 10 | 0 ms | 646 ms | 649 ms | -0.3% | 7 |
| add-one | 10 | 50 ms | 543 ms | 528 ms | +2.7% | 7 |
| clean-ci | 10 | 50 ms | 1.37 s | 1.36 s | +0.6% | 7 |
| cold | 10 | 50 ms | 1.35 s | 1.33 s | +1.2% | 7 |
| no-op | 10 | 50 ms | 231 ms | 219 ms | +5.9% | 7 |
| shared-3 | 10 | 50 ms | 3.31 s | 3.22 s | +3.0% | 7 |
| update-one | 10 | 50 ms | 468 ms | 452 ms | +3.5% | 7 |
| warm | 10 | 50 ms | 957 ms | 933 ms | +2.5% | 7 |
| add-one | 50 | 0 ms | 860 ms | 805 ms | +6.9% | 7 |
| clean-ci | 50 | 0 ms | 2.16 s | 2.09 s | +3.3% | 7 |
| cold | 50 | 0 ms | 1.90 s | 1.78 s | +6.7% | 7 |
| no-op | 50 | 0 ms | 302 ms | 294 ms | +2.7% | 7 |
| shared-3 | 50 | 0 ms | 4.14 s | 3.99 s | +3.7% | 7 |
| update-one | 50 | 0 ms | 743 ms | 686 ms | +8.4% | 7 |
| warm | 50 | 0 ms | 1.21 s | 1.12 s | +8.5% | 7 |
| add-one | 50 | 50 ms | 912 ms | 862 ms | +5.8% | 7 |
| clean-ci | 50 | 50 ms | 2.85 s | 2.75 s | +3.4% | 7 |
| cold | 50 | 50 ms | 2.24 s | 2.15 s | +4.4% | 7 |
| no-op | 50 | 50 ms | 300 ms | 295 ms | +1.8% | 7 |
| shared-3 | 50 | 50 ms | 5.06 s | 4.97 s | +1.9% | 7 |
| update-one | 50 | 50 ms | 761 ms | 715 ms | +6.5% | 7 |
| warm | 50 | 50 ms | 1.52 s | 1.38 s | +10.2% | 7 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 25.222 us/op | 25.254 us/op | -0.1% | 7 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 251.793 us/op | 255.158 us/op | -1.3% | 7 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2594.999 us/op | 2620.604 us/op | -1.0% | 7 |
| ManifestBenchmark.manifest (dependencies=5) | 6.465 us/op | 7.239 us/op | -10.7% | 7 |
| ManifestBenchmark.manifest (dependencies=50) | 56.045 us/op | 65.032 us/op | -13.8% | 7 |
| ManifestBenchmark.manifest (dependencies=500) | 518.454 us/op | 637.625 us/op | -18.7% | 7 |
| ManifestBenchmark.toml (dependencies=5) | 2.700 us/op | 3.553 us/op | -24.0% | 7 |
| ManifestBenchmark.toml (dependencies=50) | 24.626 us/op | 32.260 us/op | -23.7% | 7 |
| ManifestBenchmark.toml (dependencies=500) | 242.195 us/op | 319.135 us/op | -24.1% | 7 |
| ResolveBenchmark.resolve (packages=10) | 342.856 us/op | 527.296 us/op | -35.0% | 7 |
| ResolveBenchmark.resolve (packages=100) | 2933.332 us/op | 3691.510 us/op | -20.5% | 7 |
| ResolveBenchmark.resolve (packages=500) | 17787.751 us/op | 21885.185 us/op | -18.7% | 7 |
