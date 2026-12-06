# Ingot benchmark history

Generated from 14 recorded runs under `runs/`; `index.html` has the charts. Latest run: `438b7ab` on 2026-12-06 (push, v0.12.0-rc.1). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 454 ms | 415 ms | +9.5% | 14 |
| clean-ci | 10 | 0 ms | 922 ms | 882 ms | +4.5% | 14 |
| cold | 10 | 0 ms | 945 ms | 882 ms | +7.2% | 14 |
| no-op | 10 | 0 ms | 212 ms | 204 ms | +4.1% | 14 |
| shared-3 | 10 | 0 ms | 2.17 s | 2.10 s | +3.3% | 14 |
| update-one | 10 | 0 ms | 385 ms | 364 ms | +5.8% | 14 |
| warm | 10 | 0 ms | 620 ms | 609 ms | +1.7% | 14 |
| add-one | 10 | 50 ms | 523 ms | 499 ms | +5.0% | 14 |
| clean-ci | 10 | 50 ms | 1.30 s | 1.26 s | +3.3% | 14 |
| cold | 10 | 50 ms | 1.31 s | 1.25 s | +4.2% | 14 |
| no-op | 10 | 50 ms | 215 ms | 200 ms | +7.5% | 14 |
| shared-3 | 10 | 50 ms | 3.12 s | 3.04 s | +2.9% | 14 |
| update-one | 10 | 50 ms | 433 ms | 421 ms | +2.7% | 14 |
| warm | 10 | 50 ms | 911 ms | 909 ms | +0.2% | 14 |
| add-one | 50 | 0 ms | 655 ms | 611 ms | +7.2% | 14 |
| clean-ci | 50 | 0 ms | 1.81 s | 1.66 s | +9.0% | 14 |
| cold | 50 | 0 ms | 1.44 s | 1.31 s | +9.4% | 14 |
| no-op | 50 | 0 ms | 264 ms | 246 ms | +7.4% | 14 |
| shared-3 | 50 | 0 ms | 3.34 s | 3.11 s | +7.3% | 14 |
| update-one | 50 | 0 ms | 570 ms | 536 ms | +6.4% | 14 |
| warm | 50 | 0 ms | 932 ms | 877 ms | +6.3% | 14 |
| add-one | 50 | 50 ms | 765 ms | 688 ms | +11.2% | 14 |
| clean-ci | 50 | 50 ms | 2.57 s | 2.42 s | +6.3% | 14 |
| cold | 50 | 50 ms | 1.91 s | 1.79 s | +6.3% | 14 |
| no-op | 50 | 50 ms | 267 ms | 253 ms | +5.8% | 14 |
| shared-3 | 50 | 50 ms | 4.49 s | 4.29 s | +4.6% | 14 |
| update-one | 50 | 50 ms | 640 ms | 591 ms | +8.2% | 14 |
| warm | 50 | 50 ms | 1.27 s | 1.24 s | +2.6% | 14 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 32.557 us/op | 31.214 us/op | +4.3% | 14 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 326.697 us/op | 313.233 us/op | +4.3% | 14 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 3325.258 us/op | 3199.013 us/op | +3.9% | 14 |
| ManifestBenchmark.manifest (dependencies=5) | 13.027 us/op | 11.927 us/op | +9.2% | 14 |
| ManifestBenchmark.manifest (dependencies=50) | 117.106 us/op | 107.083 us/op | +9.4% | 14 |
| ManifestBenchmark.manifest (dependencies=500) | 1169.471 us/op | 1040.909 us/op | +12.4% | 14 |
| ManifestBenchmark.toml (dependencies=5) | 4.622 us/op | 3.971 us/op | +16.4% | 14 |
| ManifestBenchmark.toml (dependencies=50) | 42.122 us/op | 36.346 us/op | +15.9% | 14 |
| ManifestBenchmark.toml (dependencies=500) | 418.529 us/op | 345.509 us/op | +21.1% | 14 |
| ResolveBenchmark.resolve (packages=10) | 339.047 us/op | 346.768 us/op | -2.2% | 14 |
| ResolveBenchmark.resolve (packages=100) | 1801.382 us/op | 2151.858 us/op | -16.3% | 14 |
| ResolveBenchmark.resolve (packages=500) | 11346.349 us/op | 11724.016 us/op | -3.2% | 14 |
