# ADR 0031: The bridges run on Java 21; the CLI and the toolchain stay on 25

## Status

Proposed

## Date

2026-12-05

## Context

The Gradle settings plugin and the Maven core extension run inside the user's build JVM. Both
embed `ingot-core` (ING-46), and every module targets the release in `ingot.javaRelease=25`
([ADR-0007](0007-own-build-toolchain-and-namespace.md)). A bridge therefore needs:

- Maven on JDK 25 ([maven-extension.md](../maven-extension.md#requirements));
- a Gradle daemon on JDK 25, so Gradle 9 ([gradle-plugin.md](../gradle-plugin.md#requirements));
  Gradle 8 does not run on Java 25, and Gradle's compatibility matrix lists Java 25 from 9.1.

Most organizations build on Java 17 or 21. "Nothing to install" holds only for teams already on
25, and the internal evaluation FEB-INGOT-20261204 (A06) found this the largest adoption barrier.
The CLI and standalone mode are not affected: the native binary carries its own runtime, and
standalone compiles with a JDK 25 it finds ([install.md](../install.md)).

This ADR measures what the bridges actually need, compares the options and recommends one.

### Evidence

All numbers come from the sources at `6f051e6` (v0.11.1 plus docs; the later commits on main
do not touch the modules measured here), compiled with
`javac` 25.0.5. Language errors use `-source N` against the JDK 25 API; API errors use
`--system <JDK N> -source 25`, so one kind of error does not hide the other. `javac` reports an
unsupported language feature once per file, so site counts come from the sources.
The script is `scripts/spike-ing76/matrix.sh` on the spike branch ([References](#references)).

**What the bridges load.** `jdeps -verbose:class` on each bridge jar, followed from the bridge
classes:

| | Gradle plugin | Maven extension |
| :-- | --: | --: |
| Core classes reachable, of 253 | 199 | 198 |
| `java.lang.classfile` | not reachable | not reachable |
| `br.com.febasi.ingot.api` (api-diff) | not reachable | not reachable |
| `ScopedValue` (`parallel.Batch`, `Prefetch`) | reachable | reachable |
| Virtual threads (`Thread.ofVirtual`, per-task executors) | reachable | reachable |
| `javax.tools` (binary mode compiles packages in process) | reachable | reachable |

The bridge modules' own sources (Gradle plugin, Maven extension, `ingot-maven-resolver`) add
**no** error at `--release 21` or `--release 17`: everything below is in `ingot-core`.

**`ingot-core` at `--release 21`:**

| Feature | Since | Errors | Sites | Reached by bridges | Fix |
| :-- | :-- | --: | --: | :-- | :-- |
| `java.lang.classfile` in `api/ApiSurface` | 24 (final) | 48 | 1 file | no | Move `api/` (5 files, 1,081 lines) to `ingot-build`, the only user |
| `ScopedValue` (preview before 25) | 25 | 4 | 3 files | yes | A `ThreadLocal` set and restored around the work |
| Unnamed variables (`Session _`) | 22 | 2 | 5 | yes | Named variables with `@SuppressWarnings("try")` |
| **Total** | | **54** | | | |

**`ingot-core` at `--release 17`** adds, on top of the 21 list:

| Feature | Since | Errors | Sites |
| :-- | :-- | --: | --: |
| Pattern matching for `switch` | 21 | 5 | 15 case labels in 5 files |
| Virtual threads (`Thread.ofVirtual`, `newVirtualThreadPerTaskExecutor`) | 21 | 12 | 12 |
| `SequencedCollection` (`getFirst`, `addFirst`, `removeLast`) | 21 | 9 | 9 calls on 8 lines |
| `ExecutorService.close()` | 19 | 2 | 2 |
| `Thread.join(Duration)` | 19 | 1 | 1 |
| `Collections.shuffle(RandomGenerator)` | 21 | 1 | 1 |
| **Total with the 21 list** | | **84** (7 language, 77 API) | |

Records (131 declarations), sealed types and `instanceof` patterns (62) are fine on 17. No
module uses string templates, `Stream.gather`, structured concurrency or other preview APIs.
On the spike branch below, the same script reports 0 errors at `--release 21` in all four
modules, and 30 at `--release 17` (5 language, 25 API: the second table without the 21 list).

**A runtime finding the compiler does not show: virtual-thread pinning on Java 21.** With the
code compiling for 21, the core tests on a JDK 21 launcher hung for 30 minutes in
`ParallelResolutionTest`. The thread dump showed 18 of 36 virtual threads parked on their
carrier (`VirtualThread.parkOnCarrierThread`) inside `GitSource.Once.get`, a `synchronized`
method that runs git. Before Java 24 ([JEP 491](https://openjdk.org/jeps/491)) a virtual thread
that blocks while holding a monitor pins its carrier thread; once the carriers were pinned, the
virtual threads that drain git's output could not run, and git could not finish. Replacing the
two monitors held around blocking work (`GitSource.Once`, `GitExecutable.Cache`) with a
`ReentrantLock` removed the hang. Nine `synchronized` sections remain (`MirrorReaders`, `CatFile`,
`TreeExport`, `Store`); no test pinned on them, and the follow-up audits each one.
Java 25 hides this class of bug, so a Java 21 baseline needs a test run on 21 in CI, not only a
`--release 21` compile.

**A semantic finding: the default package release.** A package without `java = ...` compiles
for `PackageInfo.DEFAULT_JAVA`, which is `25`. In binary mode the bridge compiles with the build
JVM's `javax.tools`, and a JDK 21 compiler refuses `--release 25`; in source mode Gradle refuses
a project variant that needs JVM 25 from a consumer on 21. Lowering the bridges is therefore not
enough: the default release of a package must be one a Java 21 build can compile and consume.

### Spike

Branch [`build/ING-76/spike-bridge-release-21`](https://github.com/romulofebasi/ingot/tree/build/ING-76/spike-bridge-release-21)
(draft PR [#181](https://github.com/romulofebasi/ingot/pull/181), not for merge) compiles
`ingot-core`, the Gradle plugin, the Maven extension and `ingot-maven-resolver` with the JDK 25
toolchain for `--release 21`, and runs their tests on a
JDK 21 launcher (`-Pingot.bridgeTestJava=21`), so the Maven and Gradle builds the functional tests
start also run on JDK 21 (Corretto 21.0.11):

| Change | Lines |
| :-- | :-- |
| `api/` moved from `ingot-core` to `ingot-build`, unchanged | 5 files, 1,081 lines moved |
| `ScopedValue` to `ThreadLocal`, unnamed variables, two monitors to `ReentrantLock`, `DEFAULT_JAVA` | 57 added, 18 removed in 8 core files |
| Build: per-module `options.release`, a JDK 21 test launcher | `buildSrc/ingot.java.gradle.kts`, `gradle.properties` |
| Test fixtures that pinned 25 (`maven.compiler.release`, `ProcessorFixture`, expected messages) | 10 lines in 7 test files |
| `ingot doctor` and `JvmDelegate`: the bridge JDK and the standalone JDK as their own constants | 16 added, 13 removed in 4 files |

Results on JDK 21:

| Module, run | Tests | Failed | Skipped | Time |
| :-- | --: | --: | --: | --: |
| `ingot-core` | 920 | 0 | 6 | 383 s |
| `ingot-maven-resolver` | 33 | 0 | 0 | 3 s |
| `ingot-maven-extension` on Maven 3.9.16 | 27 | 0 | 0 | 124 s |
| `ingot-maven-extension` on Maven 3.10.2 | 27 | 0 | 0 | 114 s |
| `ingot-maven-extension` on Maven 4.0.0-rc-5 | 27 | 0 | 0 | 131 s |
| `ingot-gradle-plugin` on Gradle 9.9.3 (TestKit) | 58 | 0 | 2 | 78 s |
| **Total** | **1,092** | **0** | 8 | |

The skipped tests are the same ones skipped on JDK 25. The way there:

| Run on JDK 21 | Failed | Cause |
| :-- | --: | :-- |
| 1. Code at `--release 21` only | core hung; 46 of 58 Gradle, 21 of 27 Maven 3.9 | Core: virtual-thread pinning (above). Bridges: `release version 25 not supported` or a Gradle variant that needs JVM 25, from `DEFAULT_JAVA = 25` and fixtures pinned to 25 |
| 2. Plus `ReentrantLock` and `DEFAULT_JAVA = 21` | 17 of 920 core, 63 of 81 Maven (3 versions), 8 of 58 Gradle | `release version 25 not supported`: fixtures and expected messages pinned to 25 |
| 3. Plus the fixtures at 21 | 0 of 1,092 | |

Apart from the pinning, no failure was a bridge defect: each one asked a JDK 21 for Java 25 code.
The bridge jars hold class files of version 65 (Java 21) and no `br.com.febasi.ingot.api` class.

### Gradle 8

The plugin uses one API younger than Gradle 8.0:
`Gradle.getLifecycle().beforeProject(IsolatedAction)`,
incubating since 8.8, for isolated-projects-safe configuration. Everything else (`ValueSource`,
`ProviderFactory`, `Settings`, `DependencyResolutionManagement`, `JavaCompile.options.release`) is
older. What pins Gradle 9 today is the JDK, not the API: Gradle 8 cannot run on Java 25.

The spike runs the same TestKit suite on other Gradle versions (`-Pingot.gradleVersion`), on JDK 21:

| Gradle | Tests | Failed | Note |
| :-- | --: | --: | :-- |
| 9.9.3 | 58 | 0 | the build's own version |
| 8.14.3 | 58 | 0 | configuration cache on, `--warning-mode=fail` |
| 8.8 | 58 | 0 | the API floor |
| 8.7 | 58 | 52 | `NoClassDefFoundError: org/gradle/api/IsolatedAction`, as predicted |

So the plugin supports Gradle 8.8 and newer once it runs on Java 21, with no code change.

### The spike on JDK 25

The usual gate (`./gradlew check`, JDK 25) on the spike branch first passed in every module but
`ingot-cli`, including `ingot-build` (63 tests, with the moved api-diff test). Five `ingot-cli`
tests failed and showed the last coupling: `ingot doctor` (`Doctor.java`) and the standalone JVM
delegate (`JvmDelegate.java`) use `PackageInfo.DEFAULT_JAVA` as "the JDK Ingot needs". With the
default at 21, doctor accepted a JDK 21 for standalone mode, which still needs 25. The release a
package compiles for, the JDK a bridge runs on and the JDK standalone runs on are three facts.
With `Doctor.BRIDGE_JDK` (21) and `Doctor.STANDALONE_JDK` (25) separated, and three `ingot init`
expectations moved to the new default, the whole gate is green on JDK 25.

## Decision

1. **The bridges target Java 21.** `ingot-core`, `ingot-gradle-plugin`, `ingot-maven-extension`
   and `ingot-maven-resolver` compile with `--release 21`. The toolchain stays JDK 25
   ([ADR-0007](0007-own-build-toolchain-and-namespace.md) is unchanged: one JDK builds
   everything; only the class file target of these four modules changes).
2. **The CLI, `ingot-build`, `ingot-lsp` and standalone mode stay on Java 25.** The native
   binary carries its runtime, so its users never see the difference.
3. **Code that needs a newer Java lives outside the core.** The api-diff (`java.lang.classfile`)
   moves to `ingot-build`. A future core feature that needs Java 22+ goes behind an interface the
   CLI implements, never into the core.
4. **A Java 21 run is part of the gate.** CI runs the tests of the four modules on a JDK 21
   launcher, including the Maven and Gradle functional tests, because a `--release 21` compile
   does not catch pinning or APIs reached by reflection. `scripts/check-versions.sh` learns the
   second release.
5. **The default package release becomes 21.** A package without `java = ...` compiles for
   Java 21, so a Java 21 build can compile and consume it; a package that needs more declares it.
   `ingot doctor` reports a package whose release is newer than the build JVM before the build
   fails.
6. **The Gradle floor becomes 8.8.** It is the oldest version with `IsolatedAction`, and the
   whole TestKit suite passes on it. CI runs the TestKit suite on 8.8 and on the current 9.x,
   as it runs the Maven suite on 3.9, 3.10 and 4.0, so the floor stays a tested fact.
7. **Java 17 is not a target now.** It costs 84 errors, the loss of virtual threads in the
   parallel resolver and pattern-matching `switch` in five files. It is revisited if adopters
   ask for it with evidence.

## Consequences

### Positive

- A team on Java 21 adopts a bridge with nothing to install:
  Maven 3.9 or newer, or Gradle 8.8 or newer, on JDK 21 or newer.
- The core keeps virtual threads, records, sealed types and pattern matching; the cost is three
  small rewrites and one package move.
- The core stops depending on the newest JDK by accident: the gate fails on a Java 22+ API.

### Negative

- Two Java releases to keep in mind: contributors cannot use Java 22+ language features or APIs
  in the four bridge modules.
- `ScopedValue` gives way to a `ThreadLocal` that must be restored by hand; the helper does it in
  one place.
- CI time grows: locally the JDK 21 run of the four modules takes about 6.5 minutes and the
  TestKit suite on Gradle 8.8 about 5.5 minutes, both parallel to the existing gate.
- The default package release changes from 25 to 21. Packages that rely on the default and use
  Java 22+ features must add `java = "25"`. This is a breaking change before 1.0; the release
  notes and the compile error say so.

### Risks

- **Pinning or another Java 21 runtime difference returns.** Mitigation: the JDK 21 test run in
  the gate (decision 4), and a rule in CONTRIBUTING.md: no blocking call under `synchronized` in
  the core.
- **A Java 22+ API slips in through a dependency of the core.** There is none (ADR-0005), and
  `--release 21` checks the JDK API.
- **Gradle 8 behaves differently in the configuration cache or isolated projects.** Mitigation:
  the TestKit run on 8.8 in CI (decision 6), as the Maven matrix (3.9, 3.10, 4.0) does today.

## Alternatives Considered

- **(a) Keep Java 25 and improve the guidance.** `ingot doctor` and the docs already say "JDK 25"
  and how to pin the Gradle daemon (ADR-0029). Cheapest, no code risk. Rejected as the answer,
  kept as the fallback: it leaves the largest adoption barrier in place, and asking a team to
  move its build to a new LTS to try a dependency tool is the step where adoption stops.
- **(b) The whole core and every module at `--release 21`.** The CLI and `ingot-build` do not
  run in a user's JVM, and the api-diff needs `java.lang.classfile` (Java 24+). Lowering them
  would mean a third-party bytecode library (ASM) or dropping the api-diff. Rejected: decision 3
  keeps them on 25 at no cost.
- **(b') The core at `--release 17`.** 84 errors. The costly part is virtual threads: the parallel
  resolver (ING-28) and the git process readers (12 sites) would move to platform-thread pools,
  a rewrite of `Batch`, `Prefetch` and `GitRunner` that the parallel tests pin down. Maven 3.9
  and Gradle 8.8 run on 17 too, so it would widen the audience further. Rejected for now
  (decision 7).
- **(c) A bridge-only core subset compiled for 21, the rest on 25.** In practice decision 1 and
  3 are this option with a subset of one package: only `api/` needed Java 24+, and it was never
  reached by the bridges. A formal split into two core modules adds a module boundary for no
  remaining benefit. Kept as the pattern for future Java 22+ needs (decision 3).
- **(d) Multi-release jars.** A versioned `META-INF/versions/25/` copy of the classes that use
  `ScopedValue`, with a Java 21 base. It works for a few classes, but each of them then has two
  versions to test, and `ingot.embedded-core` would have to merge versioned entries into the
  bridge jars. Rejected: the Java 21 code is simple enough to be the only version.
- **(e) Resolution out of process.** The bridge would run `ingot lock` and `ingot model` in a
  separate JDK 25 or the native CLI and read `ingot.model/1`. ADR-0006 allows it (external
  consumers read the model). Rejected:
  - it does not remove an install, it moves it: the user needs the native CLI or a JDK 25, which
    is the barrier this ADR removes; on Windows the native CLI does not exist yet (ADR-0028);
  - binary mode compiles packages with `javax.tools` and verifies annotation processors in
    process (`OutputCache`, `VerifyProcessors`, `StoreOutput`); those would move out too, or the
    bridge would keep needing the core in process anyway;
  - start-up is not the obstacle: the JVM CLI (`installDist`, JDK 25) answers `ingot model` on a
    locked project without dependencies in 0.11 s and `ingot --version` in 0.10 s (mean of 6
    runs, Apple M-series), and the configuration cache skips it when the
    inputs did not change. The cost is elsewhere;
  - it adds a protocol between the bridge and the CLI with its own version skew and error
    reporting, where today a stack trace points at the core;
  - ADR-0006 still holds (the bridge reads the model and never resolves), but the security
    boundary moves: the bridge must find and trust an executable on the machine, the problem
    ADR-0005 Amendment 1 solves for git, now for Ingot itself.
  It stays a possible future mode for builds that cannot run the core in process.

## Migration plan

Issues to open, in this order; none is implemented by this ADR:

1. **Move the api-diff out of the core.** `br.com.febasi.ingot.api` to `ingot-build`, with its test.
2. **Make the core Java 21 clean.** `ScopedValue` to a restored `ThreadLocal`, unnamed variables,
   monitors held around blocking work to `ReentrantLock`; a CONTRIBUTING.md rule.
3. **Build the bridge modules for `--release 21`.** `ingot.bridgeRelease` in `gradle.properties`,
   `check-versions.sh`, and a CI job that runs the four modules' tests on JDK 21 (decision 4).
4. **Default package release 21.** `PackageInfo.DEFAULT_JAVA`, the manifest schema default,
   docs/manifest.md, release notes; `ingot doctor` flags a package release above the build JVM.
5. **Gradle floor 8.8.** A CI job runs the TestKit suite on Gradle 8.8 (the spike's
   `-Pingot.gradleVersion` switch); `ingot doctor` accepts Gradle 8.8.
6. **Docs and doctor.** Separate the three facts `PackageInfo.DEFAULT_JAVA` stands for today
   (default package release, bridge JDK, standalone JDK) in `Doctor` and `JvmDelegate`.
   README, first-use.md, install.md, gradle-plugin.md and maven-extension.md state "JDK 21 or
   newer" for the bridges and keep "JDK 25" for standalone; `ingot doctor`
   checks 21 for a bridge build and 25 for standalone.

Acceptance (ING-76): this ADR accepted, and a build on JDK 21 using a released bridge.

## References

- Tracking issue: ING-76 (#155); source: FEB-INGOT-20261204 (A06)
- [ADR-0005](0005-jdk-only-core-and-system-git.md), [ADR-0006](0006-ingot-model-integration-contract.md),
  [ADR-0007](0007-own-build-toolchain-and-namespace.md), [ADR-0028](0028-windows-support.md),
  [ADR-0029](0029-guided-adoption.md)
- Spike: branch `build/ING-76/spike-bridge-release-21`, draft PR
  [#181](https://github.com/romulofebasi/ingot/pull/181); evidence scripts in `scripts/spike-ing76/` there
  (`matrix.sh`, `reach.py`, `cp.init.gradle`)
- JEP 491, Synchronize Virtual Threads without Pinning (Java 24); JEP 506, Scoped Values (Java 25);
  JEP 484, Class-File API (Java 24); JEP 456, Unnamed Variables and Patterns (Java 22)
