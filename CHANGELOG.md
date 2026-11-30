# Changelog

All notable changes to this project are documented here. Follows Conventional
Commits and Semantic Versioning; task ids are traceable via `git log --grep <id>`.
Versions before the baseline predate this changelog.

## [0.6.0] - 2026-11-30

### Features
- **ING-33** Carry sources and compiled packages between machines as cache directories (#69) ([`6df5dbb`](https://github.com/romulofebasi/ingot/commit/6df5dbbfd7af0232b4a63b4e2a3bfd2ff91167f3)) [#69](https://github.com/romulofebasi/ingot/issues/69)
- **ING-41** Add the freshness watch with outdated, update and hints (#68) ([`4b1d3db`](https://github.com/romulofebasi/ingot/commit/4b1d3db7dd3228e9b0bbbf999f80c7eeb9665b54)) [#68](https://github.com/romulofebasi/ingot/issues/68)

### Bug Fixes
- **ING-38** Refuse FAT and exFAT volumes on macOS instead of tripping on AppleDouble files (#70) ([`f2756df`](https://github.com/romulofebasi/ingot/commit/f2756df1c2e11741ecf684f2daa1368de4e71ba7)) [#70](https://github.com/romulofebasi/ingot/issues/70)

### Documentation
- **ING-41** Mark v0.5.0 tagged and v0.6.0 ready for release in the roadmap (#72) ([`8c46e83`](https://github.com/romulofebasi/ingot/commit/8c46e83b9b4a05830e42c88173c546bf3a0b8412)) [#72](https://github.com/romulofebasi/ingot/issues/72)
## [0.5.0] - 2026-11-30

### Features
- **ING-39** Hard-link store entries by default on Linux file systems (#63) ([`9985751`](https://github.com/romulofebasi/ingot/commit/9985751bccd18fdb5286a2c8946a3febb85cda0c)) [#63](https://github.com/romulofebasi/ingot/issues/63)
- **ING-32** Compile each package once per machine and consume it as a binary in Gradle (#61) ([`487b21a`](https://github.com/romulofebasi/ingot/commit/487b21abb1a80ac4b8ada84cfd4d1e39d5591fb6)) [#61](https://github.com/romulofebasi/ingot/issues/61)
- **ING-25** Add the comparison suite with Maven and Gradle, including setup cost (#60) ([`2e7001f`](https://github.com/romulofebasi/ingot/commit/2e7001f4ee07d613fddcdf668767124ae7b5ab9b)) [#60](https://github.com/romulofebasi/ingot/issues/60)
- **ING-31** Add the global content-addressed store with clones and prune (#58) ([`015a364`](https://github.com/romulofebasi/ingot/commit/015a36483b6aeb3cbe10b2ef25b7c5b58fb7375d)) [#58](https://github.com/romulofebasi/ingot/issues/58)
- **ING-15** Export and import verified bundles for credentialless pull-request CI (#55) ([`2ce0e13`](https://github.com/romulofebasi/ingot/commit/2ce0e13f65e05b8251d4aaceb38ba41b091bf313)) [#55](https://github.com/romulofebasi/ingot/issues/55)
- **ING-14** Add ingot vendor with a provenance record (#54) ([`3478b56`](https://github.com/romulofebasi/ingot/commit/3478b56eb204e6c6b442a0742cdc122b6c88bbf5)) [#54](https://github.com/romulofebasi/ingot/issues/54)
- **ING-24** Add the benchmark harness with engine microbenchmarks and synthetic graph scenarios (#52) ([`b676453`](https://github.com/romulofebasi/ingot/commit/b67645302562a3bb5a64abb153e191f5925e4e2b)) [#52](https://github.com/romulofebasi/ingot/issues/52)
- **ING-13** Add the Maven core extension with git packages as reactor modules (#48) ([`dee267f`](https://github.com/romulofebasi/ingot/commit/dee267f281147e0d77c286f6562edb14e54224c8)) [#48](https://github.com/romulofebasi/ingot/issues/48)
- **ING-11** Write Eclipse and IntelliJ project files with ingot ide sync (#49) ([`b212efe`](https://github.com/romulofebasi/ingot/commit/b212efef2bf6708d5bc4ae2c4a722b0e219b8b3a)) [#49](https://github.com/romulofebasi/ingot/issues/49)
- **ING-12** Add ingot lsp, a language server for ingot.toml (#47) ([`faa1bfd`](https://github.com/romulofebasi/ingot/commit/faa1bfdbaef1e9cecdbd35bcdb99a7a6c9f45d08)) [#47](https://github.com/romulofebasi/ingot/issues/47)
- **ING-9** Pass Maven dependencies through and unify provides (#45) ([`dd62ecb`](https://github.com/romulofebasi/ingot/commit/dd62ecb93aaabe5b1fe71aa087a385c2cc69ef64)) [#45](https://github.com/romulofebasi/ingot/issues/45)
- **ING-10** Describe ingot.toml with a JSON Schema for editors (#44) ([`736df7c`](https://github.com/romulofebasi/ingot/commit/736df7c9da80625b678c464cf96a7d6bc46b2f3e)) [#44](https://github.com/romulofebasi/ingot/issues/44)
- **ING-8** Add the Gradle settings plugin with git packages as source projects (#42) ([`d01b0cf`](https://github.com/romulofebasi/ingot/commit/d01b0cf8ac3b40244d498d40cee68cfe1e05d484)) [#42](https://github.com/romulofebasi/ingot/issues/42)

### Performance
- **ING-40** Skip host reads for packages the lock already settles (#67) ([`88fda8e`](https://github.com/romulofebasi/ingot/commit/88fda8e6399ca1bdbe5742a2f2d1cc53d5791443)) [#67](https://github.com/romulofebasi/ingot/issues/67)
- **ING-29** Fetch only the tags and objects that are needed (#57) ([`2195dc1`](https://github.com/romulofebasi/ingot/commit/2195dc11e30588b569aa0e17e6bb4116fce25137)) [#57](https://github.com/romulofebasi/ingot/issues/57)
- **ING-28** Resolve, fetch and materialize packages in parallel (#53) ([`fbc3bc6`](https://github.com/romulofebasi/ingot/commit/fbc3bc68ff7cffcbd6a1fee07cbde8bc131db48e)) [#53](https://github.com/romulofebasi/ingot/issues/53)
- **ING-30** Hash each source tree once and trust its verification record (#46) ([`c69eb01`](https://github.com/romulofebasi/ingot/commit/c69eb01bb3cf0c89d6338efabf53d584a7941e3b)) [#46](https://github.com/romulofebasi/ingot/issues/46)
- **ING-27** Answer no-op lock, fetch and model from the lock and cache (#43) ([`8bd7a15`](https://github.com/romulofebasi/ingot/commit/8bd7a15021aea8fa587fba2d70414c05e945f00d)) [#43](https://github.com/romulofebasi/ingot/issues/43)

### Documentation
- **ING-40** Update the roadmap for the v0.5.0 release (#66) ([`69fa1de`](https://github.com/romulofebasi/ingot/commit/69fa1dee0e3cea48e9cf6e9ddf361c774a04e016)) [#66](https://github.com/romulofebasi/ingot/issues/66)
- **ING-37** Add public issue forms and community health files (#51) ([`1ba82da`](https://github.com/romulofebasi/ingot/commit/1ba82da27f9e06d9f624b91e245c24a6d78192b1)) [#51](https://github.com/romulofebasi/ingot/issues/51)
- **ING-36** Serve the README badges from febasi.com.br and link the product page (#41) ([`259693a`](https://github.com/romulofebasi/ingot/commit/259693a79379aa6d908f7b00b559fbf52d300ddf)) [#41](https://github.com/romulofebasi/ingot/issues/41)

### Continuous Integration
- **ING-26** Add continuous benchmarks with a pull request gate and a history branch (#56) ([`472539e`](https://github.com/romulofebasi/ingot/commit/472539ea80d5412add01c4394701f9b97bff3f52)) [#56](https://github.com/romulofebasi/ingot/issues/56)
## [0.2.0] - 2026-11-29

### Features
- **ING-2** Core resolution engine and ingot CLI (#23) ([`b396973`](https://github.com/romulofebasi/ingot/commit/b39697384c89ca8ce5a96e67840b74bcef080887)) [#23](https://github.com/romulofebasi/ingot/issues/23)

### Documentation
- **ING-23** Record the design review decisions as ADR-0009 to ADR-0014 (#40) ([`b9cbf62`](https://github.com/romulofebasi/ingot/commit/b9cbf621360f1d17aab6f4fd25ed5144b0f74db4)) [#40](https://github.com/romulofebasi/ingot/issues/40)
- **ING-22** Add the visual identity, brand guide and badges (#39) ([`778e616`](https://github.com/romulofebasi/ingot/commit/778e6163ea78ab9208c2f37d4005ff810417993d)) [#39](https://github.com/romulofebasi/ingot/issues/39)

### Miscellaneous
- **ING-1** Adopt febasi-standards with a Gradle gate (#22) ([`379513b`](https://github.com/romulofebasi/ingot/commit/379513b85bc4ed4157069f63655d56f15659fde4)) [#22](https://github.com/romulofebasi/ingot/issues/22)

