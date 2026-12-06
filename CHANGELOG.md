# Changelog

All notable changes to this project are documented here. Follows Conventional
Commits and Semantic Versioning; task ids are traceable via `git log --grep <id>`.
Versions before the baseline predate this changelog.

## [0.13.0-rc.1] - 2026-12-06

### Features
- **ING-82** Pre-merge bundles for pull requests that change ingot.lock (#221) ([`9236ab1`](https://github.com/romulofebasi/ingot/commit/9236ab1b7e5eb83653dcecd8d098542f63603122)) [#221](https://github.com/romulofebasi/ingot/issues/221)
- **ING-99** A Threads factory and a Java 17 clean core (#218) ([`159f468`](https://github.com/romulofebasi/ingot/commit/159f468f406e315e9819cf54078cf4440844c06a)) [#218](https://github.com/romulofebasi/ingot/issues/218)
- **ING-105** Build provenance attestations for the release archives (#213) ([`615fb61`](https://github.com/romulofebasi/ingot/commit/615fb61d5874d97870fd8dc0f6ba291d6c944572)) [#213](https://github.com/romulofebasi/ingot/issues/213)

### Refactoring
- **ING-98** Move the api-diff from ingot-core to ingot-build (#212) ([`8ebb7ad`](https://github.com/romulofebasi/ingot/commit/8ebb7ad1ef3b946d90f5aed979aed6fe6d58d264)) [#212](https://github.com/romulofebasi/ingot/issues/212)

### Documentation
- **ING-78** Eligibility matrix and a compatibility corpus of real libraries (#219) ([`6cd5457`](https://github.com/romulofebasi/ingot/commit/6cd5457eb4ecaf1ce53f065ca90300011c94ef10)) [#219](https://github.com/romulofebasi/ingot/issues/219)

### Miscellaneous
- **ING-108** Pin the 0.12.0 linux-x64 archive hash (#211) ([`846c5f9`](https://github.com/romulofebasi/ingot/commit/846c5f91be87ab55c7ba9db9d2ffaecdb278ca05)) [#211](https://github.com/romulofebasi/ingot/issues/211)
## [0.12.0] - 2026-12-06

### Features
- **ING-92** A library publishing kit in ingot init --library (#205) ([`22c0e91`](https://github.com/romulofebasi/ingot/commit/22c0e913ecc37f5adc460695962ca89ddb879b96)) [#205](https://github.com/romulofebasi/ingot/issues/205)

### Bug Fixes
- **ING-74** Key shared compiled outputs by the effective class path (#179) ([`742db34`](https://github.com/romulofebasi/ingot/commit/742db34a399534d3207d9b39594e4b5bde2c5954)) [#179](https://github.com/romulofebasi/ingot/issues/179)
## [0.12.0-rc.1] - 2026-12-06

### Features
- **ING-88** Mark store entries, tree files and outputs read-only on Windows (#180) ([`4b41939`](https://github.com/romulofebasi/ingot/commit/4b41939b6630ed588fb782b356f09ae2033fcfec)) [#180](https://github.com/romulofebasi/ingot/issues/180)
- **ING-86** Touchstone, a public reference package, and a weekly check of the public path (#177) ([`0dc99a0`](https://github.com/romulofebasi/ingot/commit/0dc99a08132fdab94d9df00e742236e1547812d6)) [#177](https://github.com/romulofebasi/ingot/issues/177)
- **ING-65** Windows CI and core fixes for the bridges (#143) ([`1373898`](https://github.com/romulofebasi/ingot/commit/1373898e91b28f1f716244c9dfff4ddf73eeceae)) [#143](https://github.com/romulofebasi/ingot/issues/143)

### Documentation
- **ING-81** Roadmap at v0.11.1 with v0.12 in progress and v1.0 to v1.2 planned (#206) ([`b88573a`](https://github.com/romulofebasi/ingot/commit/b88573a73520010944ce0256ca3875fa8c9d660f)) [#206](https://github.com/romulofebasi/ingot/issues/206)
- **ING-77** README claims state their conditions and link the guarantees (#204) ([`966e412`](https://github.com/romulofebasi/ingot/commit/966e41201d28648ef17bb5242cc3124f8b966a9a)) [#204](https://github.com/romulofebasi/ingot/issues/204)
- **ING-76** ADR-0031, the bridges run on Java 17 (#182) ([`b12cd46`](https://github.com/romulofebasi/ingot/commit/b12cd46bbb1f51baaf247438d01db0e0106258f5)) [#182](https://github.com/romulofebasi/ingot/issues/182)
- **ING-77** A public table of guarantees and non-guarantees (#202) ([`2c64c4e`](https://github.com/romulofebasi/ingot/commit/2c64c4e1d9aebd3970b12cb50843a7ad155acc58)) [#202](https://github.com/romulofebasi/ingot/issues/202)
- **ING-81** A linear README quick start: install, example, your project (#190) ([`75f9254`](https://github.com/romulofebasi/ingot/commit/75f92543f9de0c21acd0c4c2d0aa4b9d37c1511f)) [#190](https://github.com/romulofebasi/ingot/issues/190)
- **ING-90** ADR-0033, a localised, guided CLI (#189) ([`402c75f`](https://github.com/romulofebasi/ingot/commit/402c75fa61442dabf7931650f306fe3825f60c65)) [#189](https://github.com/romulofebasi/ingot/issues/189)
- **ING-86** The README quick start depends on touchstone (#178) ([`b55ccc3`](https://github.com/romulofebasi/ingot/commit/b55ccc37f1fb138d0db28c282d0c667169cbf7ee)) [#178](https://github.com/romulofebasi/ingot/issues/178)
- **ING-18** Going public happened under romulofebasi; the transfer is deferred (#175) ([`185b747`](https://github.com/romulofebasi/ingot/commit/185b747b5b545830705a1f6214ecd9207c7c6e45)) [#175](https://github.com/romulofebasi/ingot/issues/175)
- **ING-85** README and install guides at v0.11.1 (#173) ([`6f051e6`](https://github.com/romulofebasi/ingot/commit/6f051e63dedc9994bede18757fe45e0bdfebe122)) [#173](https://github.com/romulofebasi/ingot/issues/173)

### Continuous Integration
- **ING-84** Stage the Central bundle in parallel with the native builds (#203) ([`2ceacd4`](https://github.com/romulofebasi/ingot/commit/2ceacd4bb5decef9301941fbe20c5c180bea039b)) [#203](https://github.com/romulofebasi/ingot/issues/203)
## [0.11.1] - 2026-12-05

### Bug Fixes
- **ING-66** The Windows smoke test applies ingot init with --yes (#172) ([`0d42236`](https://github.com/romulofebasi/ingot/commit/0d42236ad3849bacebc9c2386a42d1b6029749be)) [#172](https://github.com/romulofebasi/ingot/issues/172)

### Documentation
- **ING-85** Shorter README with a runnable quick start and features as outcomes (#169) ([`c458fd8`](https://github.com/romulofebasi/ingot/commit/c458fd88a41e2fb1ca5425d2eb5bb6ab62185a6d)) [#169](https://github.com/romulofebasi/ingot/issues/169)
## [0.11.0] - 2026-12-04

### Features
- **ING-67** Ingot init detects the build and sets the project up (#147) ([`5312f9d`](https://github.com/romulofebasi/ingot/commit/5312f9deb13beab1780c7fc969afd880f2544ed8)) [#147](https://github.com/romulofebasi/ingot/issues/147)
- **ING-66** Windows CLI distribution: ingot.exe, install.ps1 and Scoop (#149) ([`2f8bf21`](https://github.com/romulofebasi/ingot/commit/2f8bf2194f244d6557a68098c558dbc406264186)) [#149](https://github.com/romulofebasi/ingot/issues/149)
- **ING-68** Ingot doctor checks the machine and the project (#146) ([`422482e`](https://github.com/romulofebasi/ingot/commit/422482e9f44fb31b942a0d1dfa3df56997aabbef)) [#146](https://github.com/romulofebasi/ingot/issues/146)

### Bug Fixes
- **ING-75** Write Automatic-Module-Name from [package] module (#164) ([`d60fd53`](https://github.com/romulofebasi/ingot/commit/d60fd538a0308bfc948f4b1cff147ca0364571be)) [#164](https://github.com/romulofebasi/ingot/issues/164)
- **ING-73** Refuse credentials in git URLs and redact them; refuse encoded ssh hosts (ING-72) (#165) ([`234e9aa`](https://github.com/romulofebasi/ingot/commit/234e9aa90a62a33442b0543cad306509121e159d)) [#165](https://github.com/romulofebasi/ingot/issues/165)

### Testing
- **ING-68** Doctor tests for credentials after ING-73 refuses them in manifests (#170) ([`b5195ee`](https://github.com/romulofebasi/ingot/commit/b5195eef202b9c74aa991505a2adaf539ccfd164)) [#170](https://github.com/romulofebasi/ingot/issues/170)
- **ING-80** Wait for the helper's own pid in TagVerifierTimeoutTest (#166) ([`e8bad48`](https://github.com/romulofebasi/ingot/commit/e8bad48da2962f7b38068c04f0b14072b97d3628)) [#166](https://github.com/romulofebasi/ingot/issues/166)

### Continuous Integration
- **ING-84** Publish to the Plugin Portal first and leave Central once it is publishing (#167) ([`8e96c2e`](https://github.com/romulofebasi/ingot/commit/8e96c2e2649c96a993748664ab6285ee1c48af0f)) [#167](https://github.com/romulofebasi/ingot/issues/167)
## [0.10.0] - 2026-12-04

### Features
- **ING-19** Prebuilt binary release assets bound to signed tags (#132) ([`c50aaf0`](https://github.com/romulofebasi/ingot/commit/c50aaf0916fd35ea60e9c5db5db11a0ff062de2b)) [#132](https://github.com/romulofebasi/ingot/issues/132)
- **ING-20** Add the IntelliJ plugin (#142) ([`44e5184`](https://github.com/romulofebasi/ingot/commit/44e5184a563f52e7d179d4fa18e03d0a01f0befc)) [#142](https://github.com/romulofebasi/ingot/issues/142)
- **ING-60** Bind tag signatures to the package with bind = "message" (#129) ([`896bdff`](https://github.com/romulofebasi/ingot/commit/896bdff1ce1ae26a36ab7f35542fdb3ca6f543e2)) [#129](https://github.com/romulofebasi/ingot/issues/129)

### Bug Fixes
- **ING-71** Refuse git URLs that git can read as options or unsafe transports (#150) ([`bb0da49`](https://github.com/romulofebasi/ingot/commit/bb0da49a46ff480e9644f79392e34d0957d1a43a)) [#150](https://github.com/romulofebasi/ingot/issues/150)

### Documentation
- **ING-70** Make clear that Gradle and Maven need nothing installed (#145) ([`f253c41`](https://github.com/romulofebasi/ingot/commit/f253c41b1782dc5469fa32453b32718fec478e42)) [#145](https://github.com/romulofebasi/ingot/issues/145)
- **ING-65** Plan Windows support and guided adoption (ADR-0028, ADR-0029) (#141) ([`a940513`](https://github.com/romulofebasi/ingot/commit/a940513b637f23485a02adc7266beb316d704af0)) [#141](https://github.com/romulofebasi/ingot/issues/141)
- **ING-46** The bridges are on Maven Central, the plugin awaits the Portal review (#134) ([`40d0916`](https://github.com/romulofebasi/ingot/commit/40d09160a110a93f95d3b51479f389ff3a6568ad)) [#134](https://github.com/romulofebasi/ingot/issues/134)
## [0.9.1] - 2026-12-04

### Bug Fixes
- **ING-46** Check the Plugin Portal by its plugin page, not the m2 marker (#133) ([`cc7e80c`](https://github.com/romulofebasi/ingot/commit/cc7e80c14dc28bd89145143e79329167b3925251)) [#133](https://github.com/romulofebasi/ingot/issues/133)

### Documentation
- **ING-61** Add a visual first-use guide for the three usage modes (#127) ([`8f105c5`](https://github.com/romulofebasi/ingot/commit/8f105c59a5fb378f881d6475857a77b4d9724340)) [#127](https://github.com/romulofebasi/ingot/issues/127)
- **ING-59** Mark v0.9.0 tagged, v1.0.0 next, and examples at 0.9.0 (#128) ([`d541fe0`](https://github.com/romulofebasi/ingot/commit/d541fe040fa167c9802298fcbabadf98ccc36ea9)) [#128](https://github.com/romulofebasi/ingot/issues/128)
## [0.9.0] - 2026-12-04

### Features
- **ING-50** Verify signed tags against a trust policy (#122) ([`ca46d0b`](https://github.com/romulofebasi/ingot/commit/ca46d0b63a22091a4b85d778bf116eccb9d13b29)) [#122](https://github.com/romulofebasi/ingot/issues/122)
- **ING-51** Verified semantic versioning with ingot release and api-diff (#121) ([`92abb20`](https://github.com/romulofebasi/ingot/commit/92abb20d41697362b514e348ae436f0108ab1e14)) [#121](https://github.com/romulofebasi/ingot/issues/121)

### Documentation
- **ING-59** User-focused README with install, commands and index guides (#124) ([`9ee37f7`](https://github.com/romulofebasi/ingot/commit/9ee37f7b866b12faa0c05019995fc04ab0bfc4b7)) [#124](https://github.com/romulofebasi/ingot/issues/124)
- **ING-48** Mark v0.8.0 tagged and v0.9.0 in progress in the roadmap (#120) ([`b04c0bd`](https://github.com/romulofebasi/ingot/commit/b04c0bd8174fd44c00d5473aa2cb1df9e4b91578)) [#120](https://github.com/romulofebasi/ingot/issues/120)
## [0.8.0] - 2026-12-04

### Features
- **ING-48** Explain version selection with ingot why and why-not (#112) ([`858986f`](https://github.com/romulofebasi/ingot/commit/858986f84920bf6e3608b7da3cedf97e8660470c)) [#112](https://github.com/romulofebasi/ingot/issues/112)
- **ING-49** Generate SBOMs and check licenses from the lock (#110) ([`59931f0`](https://github.com/romulofebasi/ingot/commit/59931f05e51b56d7cae407749abf38a61eebb335)) [#110](https://github.com/romulofebasi/ingot/issues/110)

### Bug Fixes
- **ING-58** Give each Maven test version its own local repository (#115) ([`abde3a0`](https://github.com/romulofebasi/ingot/commit/abde3a0ce8b4d2074c3f1d15def76c0683b8fd07)) [#115](https://github.com/romulofebasi/ingot/issues/115)

### Performance
- **ING-56** Pipeline resolution and document per-host jobs, round trips and the cold budget (#119) ([`2d6f1a8`](https://github.com/romulofebasi/ingot/commit/2d6f1a835d479d863ee6c2d00a3acc5fcfee60ec)) [#119](https://github.com/romulofebasi/ingot/issues/119)
- **ING-56** Read each mirror through one process and create it with one (#118) ([`80e62c9`](https://github.com/romulofebasi/ingot/commit/80e62c974f2e0011ca199504a400d2aa07e15ff7)) [#118](https://github.com/romulofebasi/ingot/issues/118)
- **ING-57** Run the git behind the macOS shim, checked (#114) ([`8754392`](https://github.com/romulofebasi/ingot/commit/87543927c21045ff2a58d18cf10a62a3c1b1432b)) [#114](https://github.com/romulofebasi/ingot/issues/114)

### Documentation
- **ING-44** Mark v0.7.0 tagged in the roadmap and list v0.8.0 follow-ups (#108) ([`f717d17`](https://github.com/romulofebasi/ingot/commit/f717d17002ccd5bf14adadd1454c0a16216970f6)) [#108](https://github.com/romulofebasi/ingot/issues/108)

### Testing
- **ING-47** Migrate the tests to json-schema-validator 3 (#113) ([`b3467aa`](https://github.com/romulofebasi/ingot/commit/b3467aa3e3a1fe333bd4185369f52bcc6397edcd)) [#113](https://github.com/romulofebasi/ingot/issues/113)

### Continuous Integration
- **ING-47** Replace gradle/actions setup-gradle with the setup-java Gradle cache (#109) ([`0310c85`](https://github.com/romulofebasi/ingot/commit/0310c857990f3c11d3a574d413bb5deafe06053b)) [#109](https://github.com/romulofebasi/ingot/issues/109)
## [0.7.0] - 2026-12-01

### Continuous Integration
- **ING-46** Publish final tags only when INGOT_PUBLISH is true (#107) ([`722157b`](https://github.com/romulofebasi/ingot/commit/722157b4bf7b237bc81434a5b2ded2aeb4c8e213)) [#107](https://github.com/romulofebasi/ingot/issues/107)
## [0.7.0-rc.1] - 2026-12-01

### Features
- **ING-44** Document build customization across bridge and standalone modes (#106) ([`e0c50f9`](https://github.com/romulofebasi/ingot/commit/e0c50f9378c4c834926f422b5f5aa07388656451)) [#106](https://github.com/romulofebasi/ingot/issues/106)
- **ING-43** Run annotation processors of packages by explicit opt-in (#90) ([`c210018`](https://github.com/romulofebasi/ingot/commit/c210018e22c830b6065baf32a6572b3fd3c3aa58)) [#90](https://github.com/romulofebasi/ingot/issues/90)
- **ING-46** Publish to Maven Central and the Gradle Plugin Portal from release tags (#92) ([`506def1`](https://github.com/romulofebasi/ingot/commit/506def1ceeb2655f618f65d6a9241ded414a7662)) [#92](https://github.com/romulofebasi/ingot/issues/92)
- **ING-16** Add the standalone build: ingot build, test, run and package (#89) ([`175c77d`](https://github.com/romulofebasi/ingot/commit/175c77dfffe416180201a82717551163aed92884)) [#89](https://github.com/romulofebasi/ingot/issues/89)
- **ING-34** Resolve Maven artifacts for standalone mode (#73) ([`84ab59b`](https://github.com/romulofebasi/ingot/commit/84ab59b46fcef059d28bac4ab5d43f84d3397660)) [#73](https://github.com/romulofebasi/ingot/issues/73)
- **ING-42** Add dependency kinds: compile-only, runtime-only and optional (#80) ([`e8bb279`](https://github.com/romulofebasi/ingot/commit/e8bb279077a2c9233c63136a846f00a92c21e7c6)) [#80](https://github.com/romulofebasi/ingot/issues/80)
- **ING-21** Add packages in repository subdirectories and workspaces (#77) ([`9675cf4`](https://github.com/romulofebasi/ingot/commit/9675cf4b9cb54091dcd09ab25013477dd5ee3007)) [#77](https://github.com/romulofebasi/ingot/issues/77)
- **ING-17** Ship the CLI as a native image with release archives and an installer (#71) ([`1b353a8`](https://github.com/romulofebasi/ingot/commit/1b353a841016de0b4e6394255fd6d0b3c80da64e)) [#71](https://github.com/romulofebasi/ingot/issues/71)

### Bug Fixes
- **ING-45** Refuse escaping links, write trees without following links, bound workspace discovery (#105) ([`3566918`](https://github.com/romulofebasi/ingot/commit/3566918688dc3f1574344618ac053649fce00b12)) [#105](https://github.com/romulofebasi/ingot/issues/105)

### Documentation
- **ING-35** Review the implementation language against the budgets at v0.7.0 (#102) ([`b4a903b`](https://github.com/romulofebasi/ingot/commit/b4a903bf1ea4fc8a8f893e415a701d1313c2341d)) [#102](https://github.com/romulofebasi/ingot/issues/102)
- **ING-48** Add scoping ADRs and milestones for v0.8.0 to v1.2.0 (#101) ([`85d5edc`](https://github.com/romulofebasi/ingot/commit/85d5edcfe9cafb381f2eb9d8967ece2f69fcaf36)) [#101](https://github.com/romulofebasi/ingot/issues/101)
- **ING-18** License Ingot under Apache 2.0 and prepare the public repository (#82) ([`1d9e5ca`](https://github.com/romulofebasi/ingot/commit/1d9e5ca84f9a555e1b58ca430b27417bd398fa72)) [#82](https://github.com/romulofebasi/ingot/issues/82)
- **ING-44** Correct stale and broken statements in the README (#78) ([`7fb7a60`](https://github.com/romulofebasi/ingot/commit/7fb7a603a460c2bb4f587f044eb21c0f1449ebbb)) [#78](https://github.com/romulofebasi/ingot/issues/78)

### Miscellaneous
- **ING-47** Apply the safe dependency updates and test Maven 3.10 (#87) ([`0bb9f60`](https://github.com/romulofebasi/ingot/commit/0bb9f602ecfa747ced340a9aef197f44e61918ad)) [#87](https://github.com/romulofebasi/ingot/issues/87)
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

