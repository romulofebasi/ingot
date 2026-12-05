# ADR 0031: The bridges run on Java 17; the CLI and the toolchain stay on 25

## Status

Accepted (2026-12-06, by the maintainer: bridges on Java 17, Gradle 8.8 floor, default package release 17)

## Date

2026-12-05

## Context

The Gradle settings plugin and the Maven core extension run inside the user's build JVM. Both
embed `ingot-core` (ING-46), and every module targets the release in `ingot.javaRelease=25`
([ADR-0007](0007-own-build-toolchain-and-namespace.md)). A bridge therefore needs:

- Maven on JDK 25 ([maven-extension.md](../maven-extension.md#requirements));
- a Gradle daemon on JDK 25, so Gradle 9 ([gradle-plugin.md](../gradle-plugin.md#requirements)):
  Gradle 8 does not run on Java 25, and Gradle's compatibility matrix lists Java 25 from 9.1.

The internal evaluation FEB-INGOT-20261204 (item A06) ranks this requirement as the largest
adoption barrier it found (ING-76, #155): "nothing to install" holds only for teams whose builds
already run on 25. The CLI and standalone mode are not affected: the native binary carries its
own runtime, and standalone compiles with a JDK 25 it finds ([install.md](../install.md)).

What Java builds run on today, from public data. These figures count production services or
survey answers, not build JVMs, so they are an indication, not a measurement of Ingot's users:

| Source | Java 21 | Java 17 | Java 11 | Java 8 |
| :-- | --: | --: | --: | --: |
| [New Relic, State of the Java Ecosystem 2024](https://newrelic.com/resources/report/2024-state-of-the-java-ecosystem) (applications monitored) | 1.4% (six months after release) | 35% | not given | not given |
| [Azul, State of Java 2025](https://www.azul.com/blog/2025-state-of-java-survey-confirms-majority-of-enterprise-apps-are-built-on-java-2/) (2,039 respondents, [InfoWorld summary](https://www.infoworld.com/article/3810885/java-based-organizations-mostly-use-java-for-ai-development-report.html)) | 31% | 34% | 23% | 23% |
| [Datadog, State of Java](https://www.datadoghq.com/state-of-java/) (production services, data of 2026-06-15) | 40% | 31% | 9% | 7% |

The ecosystem sets floors of its own: Spring Boot 3 and Maven 4 need Java 17, Gradle 9 runs its
daemon on Java 17 or newer, and the Android Gradle Plugin 8 needs JDK 17 to run, so an Android
build's daemon is usually on 17. A Java 21 floor serves the 21 and 25 columns only; a Java 17
floor also serves every build that Spring Boot 3, Maven 4 or Android already keep on 17.

This ADR measures what each floor costs and decides between them.

### What the bridges load

`jdeps -verbose:class` on each bridge jar, followed from the bridge classes (script
`scripts/spike-ing76/matrix.sh` on the spike branches):

| | Gradle plugin | Maven extension |
| :-- | --: | --: |
| Core classes reachable, of 253 | 199 | 198 |
| `java.lang.classfile`, `br.com.febasi.ingot.api` (api-diff) | not reachable | not reachable |
| `ScopedValue`, virtual threads | reachable | reachable |
| `javax.tools` (binary mode compiles packages in process) | reachable | reachable |

### Compile cost

All counts come from the sources at `6f051e6` (later commits on main do not touch these
modules), compiled with `javac` 25.0.5. Language errors use `-source N` against the JDK 25 API,
API errors `--system <JDK N> -source 25`, so one kind does not hide the other; `javac` reports an
unsupported language feature once per file, so sites are counted in the sources. The bridge
modules' own sources add no error at 21 or 17: everything is in `ingot-core`.

| Feature | Since | Errors at 21 | Added at 17 | Sites | Fix |
| :-- | :-- | --: | --: | :-- | :-- |
| `java.lang.classfile` (`api/ApiSurface`) | 24 | 48 | | 1 file, not reachable | Move `api/` (5 files, 1,081 lines) to `ingot-build` |
| `ScopedValue` | 25 | 4 | | 3 files | A `ThreadLocal` set and restored around the work |
| Unnamed variables | 22 | 2 | | 5 | Named, with `@SuppressWarnings("try")` |
| Virtual threads (`Thread.ofVirtual`, `newVirtualThreadPerTaskExecutor`) | 21 | | 12 | 10 pipe and process threads, 2 executors | One `Threads` factory (below) |
| `SequencedCollection` (`getFirst`, `addFirst`, `removeLast`) | 21 | | 9 | 9 | `get(0)`, `add(0, x)`, `remove(size() - 1)` |
| Pattern matching for `switch` | 21 | | 5 | 15 labels in 5 switches | `instanceof` chains |
| `ExecutorService.close()` | 19 | | 2 | 2 | `Threads.close`: shutdown, then await |
| `Thread.join(Duration)` | 19 | | 1 | 1 | `join(millis)` |
| `Collections.shuffle(RandomGenerator)` | 21 | | 1 | 1 | The same Fisher-Yates loop |
| **Total** | | **54** | **30** (84 in all) | | |

Records (131), sealed types and `instanceof` patterns (62) are fine on 17. No module uses string
templates, `Stream.gather`, structured concurrency or another preview API. The tests and test
fixtures add, at 17: 33 `getFirst`/`getLast` calls, 4 thread starts, 2 `Duration` overloads and
one pattern switch.

### Pinning is structural

With the code compiled for 21 and nothing else changed, the core tests on a JDK 21 launcher hung
for 30 minutes in `ParallelResolutionTest`. The thread dump showed 18 of 36 virtual threads
parked on their carrier (`VirtualThread.parkOnCarrierThread`) inside `GitSource.Once.get`, a
`synchronized` method that runs git. Before Java 24
([JEP 491](https://openjdk.org/jeps/491)) a virtual thread that blocks while holding a monitor
pins its carrier; once the carriers were pinned, the virtual threads that drain git's output
could not run, and git could not finish. Replacing two monitors with `ReentrantLock`
(`GitSource.Once`, `GitExecutable.Cache`) removed that hang, but it fixes the sites found, not
the class of bug:

- nine `synchronized` sections remain in the core (`MirrorReaders`, `CatFile`, `TreeExport`,
  `Store`);
- Gradle and Maven call into the core from their own threads, and may hold their own monitors
  when they do (a settings evaluation lock, a Maven session); a virtual thread the core starts
  under such a call can pin on a monitor that the core does not own and cannot see.

So the spike routes all 12 thread sites through one factory, `parallel.Threads`: virtual threads
on Java 24 and newer, where monitors no longer pin, and daemon platform threads below, from an
unbounded cached pool. Never a fixed pool: a `Batch` item can start a `Prefetch`, so the work
nests, and a fixed pool could fill with items waiting for work queued behind them. Below 24 the
core starts no virtual thread at all. `-Dingot.threads=virtual` forces the virtual path, so CI can
still run it on the floor JDK under pinning detection
(`-Djdk.virtualThreadScheduler.parallelism=2 -Djdk.tracePinnedThreads=full`) and fail on a pinned
stack. On Java 24+ the JFR event `jdk.VirtualThreadPinned` takes that role (the system property
was removed in 24).

Measured on the release-17 spike: the whole core suite (920 tests) on Corretto 21.0.11 with
`-Dingot.threads=virtual -Djdk.virtualThreadScheduler.parallelism=2 -Djdk.tracePinnedThreads=full`
passes in 8 minutes and prints no pinned stack (the flags were checked on the test JVM's command
line, and the same detector prints `reason:MONITOR` for a deliberate pin). With the default
(`auto`), Java 17 and 21 run platform threads and Java 25 virtual ones.

On a release-17 target the factory reaches `Thread.ofVirtual()` by reflection, since the API is
absent at compile time; on a release-21 target it would call it directly. The CLI's native image
needs the reflective call registered (`reachability-metadata.json`), or the native CLI falls
back to platform threads.

### The default package release

A package without `java = ...` compiles for `PackageInfo.DEFAULT_JAVA`, which is `25`. A bridge
compiles packages with the build JVM's `javax.tools`, and a JDK 17 or 21 compiler refuses
`--release 25`; in source mode Gradle refuses a project variant that needs a newer JVM. The
default must become a release every supported build JVM can compile and consume: the floor.

What the default feeds, and so what changes when it does:

| Where | What changes for a package without `java` |
| :-- | :-- |
| `OutputCache.release()`, the output key (`... release <n>`) | The key, so every such package compiles once more and old cache entries are no longer used (a miss, never a wrong hit) |
| `--release` of the in-process compile (`JavaCompilation`) | The class file version of the jar |
| `MavenMetadata`: `org.gradle.jvm.version` of the cached module | Gradle's variant matching for that jar |
| `Prebuilt.Statement` (`java=<release> recipe=<n> ...`), from a signed tag | Nothing in the lock: the statement is what the publisher's tag says |
| `Prebuilt.ineligible`: statement release against the consumer's release | A statement of `java=25` for a package that now defaults to 17 no longer fits |

What happens to an existing project:

- **A lock with `prebuilt = "java=25 recipe=1 ..."`.** The lock is not out of date: `--locked`
  passes, since the value comes from the signed tag. The jar no longer fits a package whose
  default is now 17, so it is compiled from source, and `ingot lock` says so once
  ("does not fit: it targets Java 25, and the package is compiled for Java 17",
  `Workspace.notePrebuilts`). A package that declares `java = "25"` keeps using its prebuilt jar.
- **A prebuilt or declared release above the build JVM.** A package that declares `java = "21"`
  cannot be compiled by a JDK 17 build, and a class-version-65 prebuilt jar cannot be loaded by
  it. The bridge must not download such a jar (it falls back to source, which then fails), and
  the failure must name the dependency, the release it declares and the build JVM. Today the
  compile error names the package (`cannot compile example.com/acme/money 1.0.0 ...: release
  version 25 not supported`) but not the fix; Gradle's variant error names the module and the
  JVM it needs.
- **A consumer-side override.** A root manifest can set the release for dependencies that omit
  `java` (`[build] default-java = "11"`, name to be settled in the issue), so a team on an older
  floor is not blocked by a dependency that never declared one. It enters the output key like any
  release.
- **A lint on publish.** `ingot release` warns when the package's `ingot.toml` has no `java`: the
  publisher, not the consumer, should decide what the package needs. `ingot init` already writes
  `java` for new projects, from the build files or the default.

Rejected: **the default is the release of the build JVM.** The output key, the Gradle module
metadata and prebuilt eligibility would then differ between machines of one team (a developer on
21, CI on 17), so caches would not be shared and a lock would behave differently per machine.

### Spikes

Two draft branches, neither for merge:

- [`build/ING-76/spike-bridge-release-21`](https://github.com/romulofebasi/ingot/tree/build/ING-76/spike-bridge-release-21),
  draft PR [#181](https://github.com/romulofebasi/ingot/pull/181): `--release 21`.
- [`build/ING-76/spike-bridge-release-17`](https://github.com/romulofebasi/ingot/tree/build/ING-76/spike-bridge-release-17),
  draft PR [#191](https://github.com/romulofebasi/ingot/pull/191): `--release 17` on top of it,
  with the `Threads` factory and doctor reading its floors from `gradle.properties`.

Both compile `ingot-core`, the Gradle plugin, the Maven extension and `ingot-maven-resolver` with
the JDK 25 toolchain for the lower release, and run their tests on a lower JDK launcher
(`-Pingot.bridgeTestJava=N`), so the Maven and Gradle builds the functional tests start also run
on that JDK. `-Pingot.gradleVersion` runs the TestKit builds on another Gradle.

Lines changed in `ingot-core/src/main`, beyond moving `api/` (5 files, 1,081 lines) unchanged to
`ingot-build`:

| Step | Added | Removed | Files | Of which |
| :-- | --: | --: | --: | :-- |
| 25 to 21 | 57 | 18 | 8 | `ScopedValue`, unnamed variables, two locks, the default release |
| 21 to 17 | 223 | 112 | 21 | `Threads` (92 new lines, needed at 21 too), 5 switches (most of the rest is re-indentation in `Json` and `LicensePolicy`) |

Tests and fixtures: 10 lines at 21; 99 added and 79 removed in 32 files at 17, all mechanical.
`ingot-cli` (doctor and `JvmDelegate`): 34 added, 14 removed.

Results:

| Run | JDK 21 (spike 21) | JDK 17 (spike 17) |
| :-- | :-- | :-- |
| `ingot-core` | 920 tests, 0 failed | 920, 0 failed |
| `ingot-maven-resolver` | 33, 0 | 33, 0 |
| Maven extension on 3.9.16, 3.10.2, 4.0.0-rc-5 | 27, 0 on each | 27, 0 on each |
| Gradle plugin on 9.9.3 | 58, 0 | 58, 0 |
| Gradle plugin on 8.14.3 | 58, 0 | 58, 0 |
| Gradle plugin on 8.8 | 58, 0 | 58, 0 |
| Gradle plugin on 8.7 | 58, 52 failed (`IsolatedAction`, expected) | not run |
| `./gradlew check` on JDK 25 (pre-push gate) | green | green |

Skipped tests (6 in the core, 2 in the plugin) are the ones skipped on JDK 25 too. On the way:
the first JDK 21 run hung (pinning, above); every other failure on 21 or 17 was a test fixture
that asked the lower JDK for newer class files (`release version 25 not supported`, a processor
jar of class version 65 left in a Maven test repository by the JDK 21 run, a test pinning
`java = "21"`), not a bridge defect.

### Gradle 8.8

The plugin uses one API younger than Gradle 8.0:
`Gradle.getLifecycle().beforeProject(IsolatedAction)`, incubating since 8.8. Compiling the plugin
and the core for 17 against the jars of the Gradle 8.8 distribution gives 0 errors; against 8.7,
4 (`IsolatedAction`, `getLifecycle`). The TestKit suite passes on 8.8 and 8.14.3 (table above),
and the published plugin, as a user gets it:

- the published module declares `org.gradle.jvm.version` 17 and resolves from a Maven repository
  on a Gradle 8.8 daemon on JDK 17, through `pluginManagement` in a Kotlin DSL
  `settings.gradle.kts`;
- `./gradlew updateDaemonJvm --jvm-version=17` works on 8.8 and writes
  `toolchainVersion=17` to `gradle/gradle-daemon-jvm.properties`, as `ingot doctor` advises;
- `compileJava` with the configuration cache stores an entry, and the second run reuses it;
- with isolated projects on (`-Dorg.gradle.unsafe.isolated-projects=true`) the build passes;
- a package without `java` compiles to class version 61 (Java 17), with `org.gradle.jvm.version`
  17 in its cached module metadata.

### Coverage and cost

- **Maven 4** is tested at 4.0.0-rc-5 only, the newest the build pins; the final 4.0.0 needs a
  run when it ships.
- **Android.** In scope. An Android library (AGP 8.13.1, Gradle 8.14.3, JDK 17, `compileSdk 36`)
  that applies the settings plugin and depends on `ingot("example.com/acme/money")` builds
  `assembleRelease`. Android builds are tested once here; a CI job would need the Android SDK.
- **IntelliJ plugin and LSP.** Neither loads the core in the IDE's JVM: the IntelliJ plugin runs
  the `ingot` CLI as a process and reads its JSON (`ingot-intellij/build.gradle.kts`), and editing
  support runs `ingot lsp`, a CLI command. JetBrains Runtime 21 or 25 makes no difference to them.
  Gradle sync in the IDE runs the plugin in the Gradle daemon, which this ADR covers.
- **CI cost.** The Gate job takes 7.5 minutes on `ubuntu-latest` (run 47471502654). Locally, the
  four modules on the floor JDK take 6.5 to 9 minutes and the TestKit suite on Gradle 8.8 about
  5 to 6; in CI, as two parallel jobs, that is about 15 runner-minutes per pull request on Linux
  runners, twice the Gate. The pinning run adds about 8 minutes and can be nightly.

## Decision

1. **The bridges target Java 17.** `ingot-core`, `ingot-gradle-plugin`, `ingot-maven-extension`
   and `ingot-maven-resolver` compile with `--release 17` (`ingot.bridgeRelease` in
   `gradle.properties`). The toolchain stays JDK 25
   ([ADR-0007](0007-own-build-toolchain-and-namespace.md) is unchanged: one JDK builds
   everything; only the class file target of these four modules changes).
2. **The CLI, `ingot-build`, `ingot-lsp` and standalone mode stay on Java 25.** Code that needs a
   newer Java (the api-diff and its `java.lang.classfile`) lives outside the core.
3. **Threads come from one factory.** Virtual threads on Java 24+, unbounded platform threads
   below; no other code in the four modules starts a thread or an executor.
4. **The floor is tested, not only compiled.** A `--release 17` compile catches language and JDK
   API use, not reflection, `MethodHandle` lookups or behavior such as pinning. CI runs the four
   modules' tests on JDK 17 (the Maven suite on 3.9, 3.10 and 4.0, the TestKit suite on Gradle
   8.8 and the current 9.x), and a run with the virtual path forced under pinning detection fails
   on any pinned stack.
5. **The default package release becomes 17**, with the consumer override, the lint on
   `ingot release` and the error messages described above.
6. **The floors are build facts.** `ingot.bridgeRelease`, `ingot.javaRelease`,
   `ingot.gradleFloor=8.8` and `ingot.mavenFloor=3.9` in `gradle.properties` feed the build, the
   test matrix and `ingot doctor` (through the CLI's `version.properties`), so they cannot drift.
7. **Gradle 8.8 is the Gradle floor**, Maven 3.9 stays the Maven floor.

## Consequences

### Positive

- A build on JDK 17 or newer, Maven 3.9 or newer, or Gradle 8.8 or newer adopts a bridge with
  nothing to install, including Spring Boot 3 and Android builds.
- Ingot stops starting virtual threads where they can pin, by construction rather than by audit.
- The CLI and standalone mode keep Java 25.

### Negative

- Contributors cannot use Java 18+ language features or APIs in the four modules: no pattern
  switch, no record patterns, no `SequencedCollection`, no virtual threads outside `Threads`.
- Below Java 24 each git pipe uses a platform thread. Resolution keeps at most `INGOT_JOBS` git
  processes per host (8 by default) with two or three pipe threads each, a few dozen platform
  threads at most: the cost is memory for their stacks, not throughput, since the work waits on
  git.
- The default package release changes from 25 to 17 (see Release notes).
- CI grows by about 15 runner-minutes per pull request.

### Risks

- **A newer API is reached by reflection or in a dependency of a test.** Mitigation: the floor
  test run (decision 4); `--release` alone does not catch it.
- **Pinning through Gradle's or Maven's own monitors on Java 21 to 23.** Mitigation: no virtual
  threads below 24 (decision 3), and the forced-virtual pinning run.
- **Gradle 8 differs in the configuration cache or isolated projects.** Mitigation: the TestKit
  run on 8.8 in CI, and the published-plugin check above.

## Alternatives Considered

- **Java 21 as the floor.** Measured: 54 errors instead of 84, about 240 fewer changed lines in
  the core (335 for the 21 to 17 step, less the 92-line `Threads` factory that 21 needs too), and
  the same test results. It keeps pattern switches and `SequencedCollection` for
  contributors. Rejected: the 30 extra errors are mechanical and cost one review, while Java 17
  serves the builds Spring Boot 3, Maven 4 and Android keep on 17, 31 to 35% of the public figures
  above. The `Threads` factory and the pinning rules are needed at 21 as well, so 21 does not save
  the structural work.
- **(a) Keep 25 and improve the guidance.** `ingot doctor` and the docs already say "JDK 25" and
  how to pin the Gradle daemon (ADR-0029). Rejected as the answer, kept as the fallback: it
  leaves the barrier in place.
- **(b) The whole repository at `--release 17`.** The CLI and `ingot-build` do not run in a
  user's JVM, and the api-diff needs `java.lang.classfile` (Java 24+): lowering them would mean a
  bytecode library (ASM) or dropping the api-diff.
- **(c) A separate bridge-only core module.** Only `api/` needed a newer Java and the bridges
  never reach it; moving it out (decision 2) is this option with a subset of one package. A
  formal split adds a module boundary for no remaining benefit.
- **(d) Multi-release jars.** A Java 17 base with a `META-INF/versions/24/` copy of the thread
  code. It doubles what is tested for those classes and `ingot.embedded-core` would have to merge
  versioned entries; the `Threads` factory reaches the same result in one class.
- **(e) Resolution out of process.** The bridge would run `ingot lock` and `ingot model` in a
  JDK 25 or the native CLI and read `ingot.model/1`. ADR-0006 still holds (the bridge reads the
  model and never resolves), and start-up is cheap (the JVM CLI answers `ingot model` on a
  locked project without dependencies in 0.11 s, mean of 6 runs). Rejected: the user must install
  the native CLI or a JDK 25, the barrier this ADR removes (and there is no native CLI on Windows
  yet, ADR-0028); binary mode compiles packages and verifies annotation processors in process
  (`OutputCache`, `VerifyProcessors`, `StoreOutput`); a process protocol adds version skew; and
  the bridge must find and trust an executable on the machine, the problem ADR-0005 Amendment 1
  solves for git.

## Release notes and migration

For the release that ships decision 1:

- **Bridges.** "The Gradle plugin and the Maven extension run on JDK 17 or newer (was 25), and
  the Gradle plugin on Gradle 8.8 or newer (was 9.0). The CLI and standalone mode still need
  JDK 25."
- **Default package release (breaking before 1.0).** "A package without `java = ...` in
  `ingot.toml` now compiles for Java 17 (was 25). If your package uses Java 18+ features, add
  `java = "25"` (or the release you need) and tag a new version; a build on an older JDK then
  fails naming your package. Compiled outputs of such packages are rebuilt once. Prebuilt jars
  stated for `java=25` are used only for packages that declare 25; others compile from source."
- **Consumers.** Nothing to do for a project whose dependencies compile for 17. A dependency that
  declares a newer release than the build JVM fails with its name; upgrade the build JDK, pick an
  older version of it, or ask its publisher.
- **`ingot doctor`** checks JDK 17 and Gradle 8.8 for bridge builds and JDK 25 for standalone.

## Migration plan

Issues to open, in this order; none is implemented by this ADR:

1. **Move the api-diff to `ingot-build`.**
2. **`Threads` factory and Java 17 clean core.** All thread sites through `Threads`; `ScopedValue`
   to a restored `ThreadLocal`; `ReentrantLock` where blocking work runs under a lock; the
   mechanical 17 rewrites; native-image metadata for the reflective `Thread.ofVirtual`; a
   CONTRIBUTING.md rule.
3. **Build the four modules for `--release 17`.** `ingot.bridgeRelease`, `check-versions.sh`, a CI
   job on JDK 17 for the four modules and a nightly forced-virtual pinning run.
4. **Default package release 17.** `PackageInfo.DEFAULT_JAVA`, the schema default,
   docs/manifest.md; the consumer override; the `ingot release` lint; error messages that name
   the dependency and the fix; no prebuilt download above the build JVM.
5. **Gradle floor 8.8.** A CI job running the TestKit suite on 8.8, an API compile check against
   the 8.8 API, and the published-plugin check (Kotlin DSL, configuration cache, isolated projects).
6. **Doctor and docs.** Floors from `gradle.properties` (decision 6); README, first-use.md,
   install.md, gradle-plugin.md and maven-extension.md state JDK 17 and Gradle 8.8 for the bridges
   and JDK 25 for standalone; the release notes above.

Acceptance (ING-76): this ADR accepted, and a build on JDK 17 using a released bridge.

## References

- Tracking issue: ING-76 (#155); source: FEB-INGOT-20261204 (A06)
- [ADR-0005](0005-jdk-only-core-and-system-git.md), [ADR-0006](0006-ingot-model-integration-contract.md),
  [ADR-0007](0007-own-build-toolchain-and-namespace.md), [ADR-0027](0027-prebuilt-binaries-bound-to-signed-tags.md),
  [ADR-0028](0028-windows-support.md), [ADR-0029](0029-guided-adoption.md)
- Spikes: draft PRs [#181](https://github.com/romulofebasi/ingot/pull/181) (release 21) and
  [#191](https://github.com/romulofebasi/ingot/pull/191) (release 17); evidence scripts in `scripts/spike-ing76/` there
- JEP 491, Synchronize Virtual Threads without Pinning (Java 24); JEP 506, Scoped Values (Java 25);
  JEP 484, Class-File API (Java 24); JEP 456, Unnamed Variables and Patterns (Java 22)
