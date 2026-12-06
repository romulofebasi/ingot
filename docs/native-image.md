# Native image

The `ingot` CLI ships as a GraalVM native image ([ADR-0010](adr/0010-implementation-language.md),
ING-17), so commands, git hooks and the language server start without a JVM. The same
code runs on the JVM (`./gradlew :ingot-cli:installDist`); the native image changes start-up
time, not behavior.

## Build it locally

```console
$ ./gradlew :ingot-cli:nativeCompile      # ingot-cli/build/native/nativeCompile/ingot
$ ./gradlew :ingot-cli:nativeSmokeTest    # builds, then runs scripts/native-smoke.sh on it
```

Neither task is part of `./gradlew check`, so contributors without GraalVM are not affected.

The GraalVM JDK comes from one of two places:

1. `GRAALVM_HOME`, when it is set: any native-image capable GraalVM for Java 25 (GraalVM
   Community or Oracle GraalVM). The release workflow uses this path through
   `graalvm/setup-graalvm`.
2. Otherwise a Gradle toolchain: vendor GraalVM, Java `ingot.javaRelease`, native-image
   capable. If none is installed, the foojay resolver in `settings.gradle.kts` downloads one
   into `~/.gradle/jdks` on the first native build (about 300 MB).

A build takes one to two minutes on an Apple M3 Pro and needs a few GB of memory.

Extra `native-image` flags go through a Gradle property, for example:

```console
$ ./gradlew :ingot-cli:nativeCompile -PingotNativeArgs="-march=compatibility"
```

Release builds pass `-march=compatibility`, so a binary runs on older CPUs of its
architecture.

## What runs native, what runs on a JVM

Every `ingot` command except the standalone build, `release` and `api-diff` runs in the native image: `init`, `resolve`,
`lock`, `fetch` (with `--export` and `--import`), `vendor`, `tree`, `model`, `outdated`,
`update`, `lsp`, `ide sync`, `store status` and `store prune`. None of them needs a JVM at run
time.

The standalone build commands (`build`, `test`, `run`, `package`, ING-16,
[standalone.md](standalone.md)) compile Java, and `javax.tools` inside a native image has no
system compiler. They also need Maven Resolver (`ingot-maven-resolver`), about 3.5 MB of
reflective code that the image would have to describe. So the image does not contain them:
`ingot-build` is on the JVM distribution's class path only (the `standalone` configuration of
`ingot-cli`), and `Main` loads it by name. `ingot release` and `ingot api-diff` (ING-51,
[release.md](release.md)) build both versions they compare with the same engine, so they live in
`ingot-build` too and take the same path; the class-file API they read classes with would run in
the image, the compiler would not. When the class is absent, the native binary hands the
whole command line to a JVM:

- the JVM jars are the `lib/` directory next to the binary (the release archive's layout, which
  `scripts/install.ps1` and Scoop keep) or `../lib/ingot` relative to it (where
  `scripts/install.sh` and the Homebrew formula put them);
- the JVM is `JAVA_HOME/bin/java`, or `java` on `PATH` (`java.exe` on Windows); it must be a
  JDK, since it compiles;
- `ingot -C <dir> <command> <args>` runs there with the same standard streams and environment,
  and its exit code is the binary's;
- the arguments travel in a temporary `ingot-args-*` file, not on the JVM's command line, so
  spaces, quotes and backslashes reach the command unchanged on every system (a Windows command
  line is one string each program splits by its own rules); no shell is involved. The system
  property `ingot.delegated.args` names the file and marks the JVM as delegated, so it never
  delegates again. It is a property, not an environment variable, so nothing the JVM starts
  (the program of `ingot run`, a test JVM, git and its hooks) inherits it. The JVM reads only an
  `ingot-args-*` file directly in the temporary directory (owned by the user, on macOS and
  Linux) and deletes it once read;
- if the binary is interrupted (Ctrl-C) or, on macOS and Linux, sent `SIGTERM`, the JVM and
  every process it started end with it, children included (Windows has no process group that
  would reach them). The image is built with `--install-exit-handlers`, so these signals run
  its shutdown hooks; `native-smoke.sh` stops `ingot run` with `SIGTERM` and checks that no JVM
  is left. Windows has no `SIGTERM`: Ctrl-C in a console reaches every process attached to it,
  and a binary ended with `TerminateProcess` (Task Manager, `Stop-Process`), like one killed
  with `kill -9`, cannot clean up.

The hand-off costs one JVM start-up (71 ms for `ingot --version` on the JVM launcher in the
table below) on top of what the JVM distribution measures in
[standalone.md](standalone.md#measurements); it was not measured through a native binary for
ING-16, whose native build runs in CI. Binary mode
(ING-32) also compiles with `javax.tools`, inside Gradle's or Maven's JVM. The native CLI only
reads and removes compiled packages (`store status`, `store prune`), which needs no compiler.

## Reachability metadata

Native image needs to know ahead of time which resources and reflective accesses the
program uses. Ingot keeps that list in
`ingot-cli/src/main/resources/META-INF/native-image/br.com.febasi.ingot/ingot-cli/reachability-metadata.json`.
It is recorded by the GraalVM tracing agent, not written by hand, and holds:

- the `version.properties` resource that `ingot --version` reads;
- the SPDX License List (`spdx-licenses.tsv`) that `ingot sbom` and `ingot licenses` read
  ([SBOM and licenses](sbom.md));
- the JDK security providers behind `MessageDigest` SHA-256 (content hashes, record keys)
  and the `SecureRandom` that names temporary files (with the SHA-1 it mixes in);
- the CLDR locale data the JDK loads for number and date formatting;
- one JNI entry the JDK itself needs.
- `Thread.ofVirtual()` and `Thread.Builder.factory()`, which the core's thread factory
  (`parallel.Threads`) calls by reflection, since the core compiles for Java 17
  ([ADR-0031](adr/0031-bridge-runtime-baseline.md)). Without them the image cannot start a
  virtual thread, and the first command that starts a thread fails rather than quietly using
  platform threads, so the smoke test below catches an omission.

Apart from that thread factory, the core and the language server use no reflection, no
`ServiceLoader` and no JSON or TOML library (ADR-0005), so nothing from Ingot's own classes
appears. The shared GraalVM metadata
repository is disabled because Ingot has no third-party runtime dependency.

### Recording it again

After a change that may add a resource, a reflective call, a proxy or a new JDK service,
run the JVM distribution through the smoke tour with the tracing agent of a GraalVM JDK and
replace the file with the result:

```console
$ ./gradlew :ingot-cli:installDist
$ JAVA_HOME="$GRAALVM_HOME" \
  JAVA_OPTS="-agentlib:native-image-agent=config-merge-dir=build/native-agent" \
  sh scripts/native-smoke.sh ingot-cli/build/install/ingot/bin/ingot
$ cp build/native-agent/reachability-metadata.json \
  ingot-cli/src/main/resources/META-INF/native-image/br.com.febasi.ingot/ingot-cli/
```

Review the diff: an entry for an Ingot class means new reflection, which ADR-0005 discourages.

`nativeSmokeTest` exists to catch an omission: it runs the binary through every command
(`--version`, `--help`, a usage error, `init`, `lock` with `--locked` and `--refresh`,
`resolve` and `resolve --json`, `tree`, `fetch` with `--verify`, `--refresh`, `--export` and
`--import`, `model` and `model --no-fetch`, `vendor` and `vendor --verify`, `ide sync`, the
three store link modes, `store status`, `store prune`, `outdated` in text, JSON and
`--exit-code`, `update`, `sbom` in both formats, `licenses` with `--json` and a `--policy` that
fails, an `lsp` session with `didOpen`, completion and hover, and the
standalone `build`, a no-op `build --locked`, `run` with its exit code, `package` and `test`,
and `api-diff` (text and JSON), a refused `release minor` and `release --yes`, which go through
the JVM hand-off with the jars `nativeSmokeTest` copies to
`build/native/nativeCompile/lib`) against git repositories it builds in a temporary directory. A new command belongs in that script.

## Start-up budget

ADR-0011 sets 50 ms for `ingot --version` and 100 ms for a warm no-op `ingot lock --locked`
over 50 packages, both native. Measured for ING-17 on an Apple M3 Pro, GraalVM Community
25.0.5, release 0.5.0:

| Measurement | Native | JVM launcher | Budget |
| :-- | --: | --: | --: |
| `ingot --version`, median of 100 | 6 ms | 71 ms | 50 ms native |
| No-op, 50 packages, 0 ms latency, median (p95) of 20 | 13 ms (15 ms) | 107 ms (123 ms) | 100 ms native, 400 ms JVM |
| Peak RSS of the no-op | 16.5 MiB | 68.6 MiB | |
| Binary size (gzip) | 15.5 MB (6.2 MB) | | |

The no-op comes from the benchmark harness pointed at the native binary:

```console
$ ./gradlew :ingot-bench:installDist
$ ingot-bench/build/install/ingot-bench/bin/ingot-bench --ingot ingot-cli/build/native/nativeCompile/ingot \
    --out build/bench/native.json --scenarios no-op --sizes 50 --latencies 0,50 --runs 20
```

Measured again for the v0.7.0 language review (ING-35), on the same kind of laptop under
load: `--version` 5.3 ms native against 55.7 ms on the JVM launcher, and the no-op 11 to 26 ms
native against about 110 ms on the JVM
([benchmarks.md](benchmarks.md#language-review-ing-35)).

The continuous benchmarks are ING-24 and ING-26.

## Platforms

Release archives are built for macOS arm64 and x64, Linux x64 and arm64, and, from v1.0.0,
Windows x64 on GitHub-hosted runners (`.github/workflows/native.yml`). Linux builds run on
Ubuntu 22.04 and need glibc 2.35 or newer. Every platform needs `git` on `PATH` at run time,
as the JVM distribution does.

Windows x64 ([ADR-0028](adr/0028-windows-support.md), ING-66):

- the archive is `ingot-<version>-windows-x64.zip`, with `ingot.exe` and `lib/` in the same
  layout as the other archives; `native-image` builds it with the MSVC toolchain, so a local
  build needs Visual Studio or its Build Tools with the C++ workload;
- the JVM hand-off looks for `java.exe` in `JAVA_HOME\bin`, then on `Path`;
- the smoke test is `scripts/native-smoke.ps1`, the PowerShell twin of `native-smoke.sh`, which
  `nativeSmokeTest` runs on Windows;
- output to a pipe or a file is UTF-8 as everywhere else; output to a Windows console follows
  the console's code page (`chcp`), so a console set to UTF-8 (`chcp 65001`) gets UTF-8;
- Windows on Arm64 runs the x64 binary under emulation: GraalVM has no Windows Arm64 target.
