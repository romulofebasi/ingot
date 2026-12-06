# Ingot benchmark history

Generated from 15 recorded runs under `runs/`; `index.html` has the charts. Latest run: `7c7a36c` on 2026-12-06 (push, v0.12.0). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 354 ms | 454 ms | -22.1% | 15 |
| clean-ci | 10 | 0 ms | 779 ms | 922 ms | -15.5% | 15 |
| cold | 10 | 0 ms | 787 ms | 945 ms | -16.7% | 15 |
| no-op | 10 | 0 ms | 163 ms | 212 ms | -23.2% | 15 |
| shared-3 | 10 | 0 ms | 1.81 s | 2.17 s | -16.4% | 15 |
| update-one | 10 | 0 ms | 289 ms | 385 ms | -24.9% | 15 |
| warm | 10 | 0 ms | 524 ms | 620 ms | -15.4% | 15 |
| add-one | 10 | 50 ms | 412 ms | 523 ms | -21.3% | 15 |
| clean-ci | 10 | 50 ms | 1.15 s | 1.30 s | -11.2% | 15 |
| cold | 10 | 50 ms | 1.14 s | 1.31 s | -12.8% | 15 |
| no-op | 10 | 50 ms | 162 ms | 215 ms | -24.8% | 15 |
| shared-3 | 10 | 50 ms | 2.77 s | 3.12 s | -11.5% | 15 |
| update-one | 10 | 50 ms | 346 ms | 433 ms | -20.1% | 15 |
| warm | 10 | 50 ms | 816 ms | 911 ms | -10.5% | 15 |
| add-one | 50 | 0 ms | 497 ms | 655 ms | -24.0% | 15 |
| clean-ci | 50 | 0 ms | 1.46 s | 1.81 s | -19.3% | 15 |
| cold | 50 | 0 ms | 1.10 s | 1.44 s | -23.4% | 15 |
| no-op | 50 | 0 ms | 201 ms | 264 ms | -23.7% | 15 |
| shared-3 | 50 | 0 ms | 2.55 s | 3.34 s | -23.6% | 15 |
| update-one | 50 | 0 ms | 424 ms | 570 ms | -25.7% | 15 |
| warm | 50 | 0 ms | 743 ms | 932 ms | -20.3% | 15 |
| add-one | 50 | 50 ms | 570 ms | 765 ms | -25.5% | 15 |
| clean-ci | 50 | 50 ms | 2.19 s | 2.57 s | -14.6% | 15 |
| cold | 50 | 50 ms | 1.61 s | 1.91 s | -15.6% | 15 |
| no-op | 50 | 50 ms | 188 ms | 267 ms | -29.8% | 15 |
| shared-3 | 50 | 50 ms | 3.83 s | 4.49 s | -14.7% | 15 |
| update-one | 50 | 50 ms | 471 ms | 640 ms | -26.3% | 15 |
| warm | 50 | 50 ms | 1.10 s | 1.27 s | -13.5% | 15 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 24.365 us/op | 32.557 us/op | -25.2% | 15 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 246.945 us/op | 326.697 us/op | -24.4% | 15 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2588.284 us/op | 3325.258 us/op | -22.2% | 15 |
| ManifestBenchmark.manifest (dependencies=5) | 8.849 us/op | 13.027 us/op | -32.1% | 15 |
| ManifestBenchmark.manifest (dependencies=50) | 81.057 us/op | 117.106 us/op | -30.8% | 15 |
| ManifestBenchmark.manifest (dependencies=500) | 825.750 us/op | 1169.471 us/op | -29.4% | 15 |
| ManifestBenchmark.toml (dependencies=5) | 3.241 us/op | 4.622 us/op | -29.9% | 15 |
| ManifestBenchmark.toml (dependencies=50) | 28.248 us/op | 42.122 us/op | -32.9% | 15 |
| ManifestBenchmark.toml (dependencies=500) | 296.192 us/op | 418.529 us/op | -29.2% | 15 |
| ResolveBenchmark.resolve (packages=10) | 222.043 us/op | 339.047 us/op | -34.5% | 15 |
| ResolveBenchmark.resolve (packages=100) | 1406.058 us/op | 1801.382 us/op | -21.9% | 15 |
| ResolveBenchmark.resolve (packages=500) | 8651.941 us/op | 11346.349 us/op | -23.7% | 15 |
