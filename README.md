# Ingot benchmark history

Generated from 18 recorded runs under `runs/`; `index.html` has the charts. Latest run: `bbfda0b` on 2026-12-06 (push, v0.13.0-rc.1). See docs/benchmarks.md on `main` for the method.

## Scenarios (median wall clock)

| Scenario | Packages | Latency | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: | --: | --: |
| add-one | 10 | 0 ms | 463 ms | 376 ms | +23.0% | 18 |
| clean-ci | 10 | 0 ms | 928 ms | 799 ms | +16.1% | 18 |
| cold | 10 | 0 ms | 954 ms | 779 ms | +22.4% | 18 |
| no-op | 10 | 0 ms | 235 ms | 185 ms | +27.1% | 18 |
| shared-3 | 10 | 0 ms | 2.21 s | 1.84 s | +20.2% | 18 |
| update-one | 10 | 0 ms | 389 ms | 303 ms | +28.3% | 18 |
| warm | 10 | 0 ms | 632 ms | 514 ms | +23.0% | 18 |
| add-one | 10 | 50 ms | 530 ms | 429 ms | +23.4% | 18 |
| clean-ci | 10 | 50 ms | 1.30 s | 1.17 s | +11.1% | 18 |
| cold | 10 | 50 ms | 1.30 s | 1.16 s | +12.0% | 18 |
| no-op | 10 | 50 ms | 223 ms | 168 ms | +32.5% | 18 |
| shared-3 | 10 | 50 ms | 3.14 s | 2.79 s | +12.5% | 18 |
| update-one | 10 | 50 ms | 437 ms | 357 ms | +22.4% | 18 |
| warm | 10 | 50 ms | 916 ms | 797 ms | +15.0% | 18 |
| add-one | 50 | 0 ms | 744 ms | 500 ms | +48.8% | 18 |
| clean-ci | 50 | 0 ms | 1.84 s | 1.52 s | +21.1% | 18 |
| cold | 50 | 0 ms | 1.46 s | 1.18 s | +24.0% | 18 |
| no-op | 50 | 0 ms | 277 ms | 184 ms | +50.5% | 18 |
| shared-3 | 50 | 0 ms | 3.49 s | 2.55 s | +36.7% | 18 |
| update-one | 50 | 0 ms | 595 ms | 423 ms | +40.7% | 18 |
| warm | 50 | 0 ms | 958 ms | 741 ms | +29.3% | 18 |
| add-one | 50 | 50 ms | 760 ms | 549 ms | +38.4% | 18 |
| clean-ci | 50 | 50 ms | 2.56 s | 2.22 s | +15.5% | 18 |
| cold | 50 | 50 ms | 1.97 s | 1.62 s | +21.3% | 18 |
| no-op | 50 | 50 ms | 275 ms | 182 ms | +51.5% | 18 |
| shared-3 | 50 | 50 ms | 4.59 s | 3.87 s | +18.7% | 18 |
| update-one | 50 | 50 ms | 660 ms | 476 ms | +38.8% | 18 |
| warm | 50 | 50 ms | 1.29 s | 1.08 s | +19.5% | 18 |

## Microbenchmarks (JMH score)

| Benchmark | Latest | Previous | Change | Runs |
| :-- | --: | --: | --: | --: |
| ContentHashBenchmark.hash (fileBytes=4096, files=10) | 28.872 us/op | 21.577 us/op | +33.8% | 18 |
| ContentHashBenchmark.hash (fileBytes=4096, files=100) | 290.581 us/op | 211.304 us/op | +37.5% | 18 |
| ContentHashBenchmark.hash (fileBytes=4096, files=1000) | 2948.539 us/op | 2177.647 us/op | +35.4% | 18 |
| ManifestBenchmark.manifest (dependencies=5) | 13.222 us/op | 6.907 us/op | +91.4% | 18 |
| ManifestBenchmark.manifest (dependencies=50) | 125.216 us/op | 63.305 us/op | +97.8% | 18 |
| ManifestBenchmark.manifest (dependencies=500) | 1215.658 us/op | 616.534 us/op | +97.2% | 18 |
| ManifestBenchmark.toml (dependencies=5) | 4.645 us/op | 2.291 us/op | +102.7% | 18 |
| ManifestBenchmark.toml (dependencies=50) | 43.097 us/op | 20.641 us/op | +108.8% | 18 |
| ManifestBenchmark.toml (dependencies=500) | 444.012 us/op | 201.695 us/op | +120.1% | 18 |
| ResolveBenchmark.resolve (packages=10) | 919.525 us/op | 414.242 us/op | +122.0% | 18 |
| ResolveBenchmark.resolve (packages=100) | 3299.655 us/op | 1547.896 us/op | +113.2% | 18 |
| ResolveBenchmark.resolve (packages=500) | 19851.218 us/op | 8537.420 us/op | +132.5% | 18 |
