# Standalone mode

`ingot build`, `test`, `run` and `package` build a project without Gradle or Maven
([ADR-0009](adr/0009-usage-modes.md), ING-16). It is opt-in and deliberately small: no plugins,
no build scripts, no hooks. A project that needs custom build logic stays on the
[Gradle](gradle-plugin.md) or [Maven](maven-extension.md) bridge; every mode reads the same
`ingot.toml` and `ingot.lock`.

```toml
# ingot.toml
[package]
name = "billing"
java = "25"
main = "com.acme.billing.Main"

[dependencies]
"github.com/acme/money-java" = "1.4.0"
"maven:com.google.code.gson:gson" = "2.11.0"

[dev-dependencies]
"maven:org.junit.jupiter:junit-jupiter" = "6.0.1"
"maven:org.junit.platform:junit-platform-console" = "6.0.1"
```

```console
$ ingot build
compiled billing (12 sources) in 0.61s
built 1 package (1 compiled, 0 up to date) in 1.40s
$ ingot build
billing is up to date
built 1 package (0 compiled, 1 up to date) in 0.05s
$ ingot test --tests 'Money*'
$ ingot run -- --port 8080
$ ingot package          # build/dist/billing.jar and build/dist/lib/
$ ingot package --fat    # build/dist/billing-all.jar
```

## Requirements

A JDK (the one that runs Ingot compiles), `git`, and the standard layout: `src/main/java`,
`src/main/resources`, `src/test/java`, `src/test/resources`.

The JVM distribution (`./gradlew :ingot-cli:installDist`) runs the commands itself. The native
binary cannot run `javac`, so it hands them to a JVM: the jars in `lib/` next to it (the release
archive) or in `../lib/ingot` (an installation), on the JDK of `JAVA_HOME` or `PATH`
([native image](native-image.md#what-runs-native-what-runs-on-a-jvm)).

## What a command does

Every command first brings the lock up to date the way `ingot lock` does, so `--locked`,
`--refresh` and `--verify` mean what they mean there, and `--offline` never contacts a Maven
repository. Then:

1. **Git packages** are compiled once per machine into the output cache of binary mode
   ([store.md](store.md#compiled-outputs), ING-32) and consumed as jars, so a package used by ten
   projects is compiled once. A package that needs a Maven artifact to compile is compiled
   against the jars of its closure and the compile class path of the Maven graph, and stored
   under a key that names that class path with the locked SHA-256 of each artifact
   ([ADR-0032](adr/0032-outputs-keyed-by-the-effective-class-path.md)): it is shared only with
   projects whose Maven class path is the same. With
   `[prebuilt] use = "signed"`, a package whose signed tag vouches for a release asset is
   downloaded instead ([prebuilt binaries](prebuilt.md)).
2. **Maven artifacts** are resolved and pinned by `ingot-maven-resolver`
   ([maven-artifacts.md](maven-artifacts.md)): one graph for the whole build list, SHA-256 in
   `ingot.lock`, the lock answering alone when it can.
3. **The project's packages** (the root package, and each [workspace member](manifest.md#workspace))
   are compiled with `javax.tools` in Ingot's own JVM, with the recipe of binary mode:
   `--release <java> -g -encoding UTF-8 -proc:none`, no implicit source path. Members are
   compiled in parallel once the members they require are built.

Ingot never re-resolves: the class paths come from the core's resolution and the module's Maven
graph.

## Layout

Each package writes into its own `build/` directory:

```
build/
├── classes/main/            classes and resources of src/main
├── classes/test/            the same for src/test
├── libs/<name>.jar          the jar of the package, reproducible
├── test-results/            JUnit XML reports of the last `ingot test`
├── dist/                    `ingot package`
└── .ingot/                  fingerprints and argument files
```

A workspace root without a `src/` directory builds nothing itself; its members do. Jars are
written with sorted entries and a fixed time, `Main-Class` when `[package] main` is set, and
`Automatic-Module-Name` when `[package] module` is set and the package has no `module-info.java`
(the thin jar of `ingot package` too, not the fat one), so the same sources on the same JDK give
the same bytes. Add `build/` to `.gitignore`.

## Incremental builds

A package is compiled again only when its fingerprint changes. The fingerprint is a SHA-256 over:

- the recipe: the JDK's vendor and version, the javac options, `--release`, the main class,
  the module name;
- every file of `src/main/java` and `src/main/resources`, by relative name and content;
- every class path entry by path, size and modification time.

Class path entries are immutable (the output cache and the Maven repository name a file by its
content or version) or jars that Ingot rewrites only when their bytes change. So a member whose
sources changed but whose jar came out identical does not recompile its dependents, and a member
whose jar changed recompiles every package that compiles against it. A no-op build reads the
lock, stats the class path, hashes the sources, and stops.

Tests are compiled the same way, with their own fingerprint (which includes the main jar), and
always run.

Not done yet, and measured first before they are: a persistent javac worker (each command is one
JVM, so the JIT starts cold), compile avoidance by ABI hash (a change to a method body of a
member recompiles its dependents today), and per-file incremental compilation.

## Class paths

The class paths follow the dependency kinds ([ADR-0017](adr/0017-dependency-kinds.md) rule 7):

| Class path | Git packages | Maven artifacts (scope) |
| :-- | :-- | :-- |
| Compile | `compile`, `compile-only`, `optional` edges, then `compile` edges transitively | `compile`, `provided` |
| Run | `compile`, `runtime-only`, `optional` edges, then `compile` and `runtime-only` transitively | `compile`, `runtime` |
| Test compile | the compile class path, the package's jar and `[dev-dependencies]` | every scope |
| Test run | every edge, compile-only ones included, and `[dev-dependencies]` | every scope |

The order is: the package's own classes, the members it requires, git packages by path, then
Maven artifacts in Maven's order.

In a workspace, each member's git class path is its own: it sees the packages its manifest and
the members it requires reach. Maven artifacts form one graph for the workspace (members request
theirs through the root, [maven-artifacts.md](maven-artifacts.md#how-resolution-works)), so a
member's Maven class path for a scope is the workspace's: a member can compile against an
artifact that only another member declared. Declare what you use.

### Modules

A package or member with `src/main/java/module-info.java` is compiled as that module, and its
descriptor `requires` what it uses by module name. A git package or member with its own
`module-info.java` is that module; one with `[package] module` is an automatic module of that
name; any other jar is an automatic module named after its file (`util-1.0.0.jar` is `util`).
The jars of the compile class path above that the descriptor requires, directly or through the
descriptors of the modules it requires, go on the module path; the rest stay on the class path,
which automatic modules read. So a jar the module does not require cannot break its compile, even
when two jars share a name, a file name is no module name, or two jars split a package. A package
without `module-info.java` compiles on the class path, where a modular dependency is an ordinary
jar.

When the descriptor requires a name two jars share, the build fails and names both; when a
required module is missing, javac's error is followed by the module names the jars have. Give a
git package a name with `[package] module`. Only `src/main/java/module-info.java` is a descriptor,
and a module's `src/main/java` must hold no links: javac reads it through the source path.

Only compilation follows the descriptor. Tests, `ingot run` and `ingot package` use the class
path, where the descriptor is ignored, so the program runs in the unnamed module. The jars keep
the descriptor, so another modular project can put them on its module path.

## Tests

`ingot test` compiles `src/test/java` and runs it with the JUnit Platform **console launcher**
in a forked JVM (`-ea`), in the package's directory. Ingot bundles no test framework: the
launcher and the engines are Maven artifacts from `[dev-dependencies]`, pinned in `ingot.lock`
like any other. Without `org.junit.platform:junit-platform-console` on the test class path the
command fails and says what to add. Any test engine for the JUnit Platform written in Java
works (Jupiter, Vintage, jqwik); tests are compiled with javac only.

| Option | Meaning |
| :-- | :-- |
| `--tests <pattern>` | Only classes whose name matches; `*` is any text, and a pattern without a dot matches the simple name (`Money*`, `com.acme.*IT`). Repeatable |
| `--tag <expr>` | JUnit tag expression (`fast`, `!slow`, `integration & !flaky`). Repeatable |
| `-- <args>` | Passed to the console launcher as written, for example `-- --select-method com.acme.MoneyTest#adds` |

The launcher prints a tree of results; XML reports go to `build/test-results`. The exit code is 0
when every test passed and 1 when a test failed or a filter matched no test. Packages without
`src/test/java` are skipped; a project without tests succeeds.

## Running

`ingot run [--member <name>] [-- <args>]` builds, then runs `[package] main` on the runtime class
path in a forked JVM, in the package's directory, with standard input inherited. Its standard
output is the program's (build progress goes to standard error), and its exit code is the
program's. In a workspace, `--member` picks the package when more than one has a main class; run in
a member's directory, `ingot run` and `ingot package` pick that member
([workspace discovery](manifest.md#commands-in-a-member-directory)).

## Packaging

`ingot package [--member <name>]` writes `build/dist/<name>.jar` with a `Class-Path` to the
runtime class path copied into `build/dist/lib/`: copy the directory, run
`java -jar <name>.jar`. With `--fat` it writes one `build/dist/<name>-all.jar` that merges every
runtime jar instead: the first jar that has an entry wins, `META-INF/services/` files are
concatenated, and the inputs' manifests, signatures and `module-info.class` are dropped.

There is no shading or relocation, and there will be no hook for it: standalone mode has no
plugins. Shading (relocating packages), ProGuard or R8, signing, and native images run on the
jar as separate steps of your release, the same way you would run them on any jar.

## Annotation processors

A package runs the annotation processors it declares under `[build]`
([manifest](manifest.md#annotation-processors), [ADR-0020](adr/0020-annotation-processors.md)):

- A git package of the build list runs them only when the root manifest allows each one under
  `[allow-processors]`; otherwise every command fails before anything is downloaded or compiled.
  The root package and the workspace members are your code and need no consent.
- `ingot-maven-resolver` resolves each package's processor path as its own graph (the declared
  processors and their runtime dependencies) from `[maven-repositories]`, separate from the
  `[[maven]]` graph. Every jar is pinned in the `[[processor]]` entries of `ingot.lock`, under the
  package path, or `.` for the root package ([lockfile](lockfile.md#annotation-processors)); a
  jar with other bytes fails the build and never runs. When the lock pins every jar and the files
  are in `$INGOT_HOME/maven/repository`, nothing is resolved or contacted.
- `javac` gets `-proc:full`, that processor path and `-Akey=value` for each option, which enter
  the fingerprint. Generated sources go to `build/generated/main`, not into the jar. Without
  processors, `javac` gets `-proc:none`, so no code from a dependency runs at build time; when a
  compile then fails and a class path jar declares processors, the error says so.
- Test sources compile without processors.

## Limits

- One recipe: no per-project javac flags (`-Xlint`, `-Werror`, `-parameters`), no test JVM
  options or system properties.
- No code generation steps and no test fixtures shared between members.
- A module (`module-info.java`) is compiled on the module path, but its tests are not patched
  into it, and `run`, `test` and `package` start it on the class path ([modules](#modules)).
- Only Java sources in `src/main/java` are compiled, and no build step of a library runs:
  [which libraries Ingot can build](eligibility.md).
- The `run` and `test` JVMs are the JDK that runs Ingot.

## Building Ingot itself

The issue's acceptance criterion "Ingot builds itself" is not met, by design rather than by
effort. What it would take, module by module:

| Module | Blocker in standalone mode |
| :-- | :-- |
| `ingot-core`, `ingot-lsp`, `ingot-maven-resolver`, `ingot-build` | Compile today as a workspace with Maven dependencies; their tests need test fixtures shared from `ingot-core` and `ingot-maven-resolver`, system properties for the test JVM (`ingot.schemas`, `ingot.docs`, the JUnit jars), and `-Xlint:all -Werror` |
| `ingot-cli` | Also a generated `version.properties` (a build-time step), the `application` start scripts and the GraalVM native image |
| `ingot-gradle-plugin` | Compiles against `gradleApi()`, which is not published to Maven Central; its functional tests run Gradle TestKit |
| `ingot-maven-extension` | Bundles the core into its jar and its functional tests unpack Maven distributions |
| `ingot-bench` | JMH's annotation processor can be declared in `[build]` (ADR-0020); its benchmarks also need the JMH runner and the build logic around it |

The first row is within reach with three additive features: test fixtures between members,
per-package javac options, and test JVM properties. The others need build logic, which ADR-0009
keeps in the bridges, so Ingot keeps building with Gradle.

## Measurements

The comparison harness of ING-25 has an `ingot-build` variant ([benchmarks.md](benchmarks.md#standalone-build-ing-16)).
On its small task (a consumer of one git library that depends on another), on an Apple M3 Pro,
median of 3 runs, Gradle on a warm daemon:

| | cold | warm | no-op |
| :-- | --: | --: | --: |
| `ingot build` | 814 ms | 345 ms | 115 ms |
| Gradle 9.9.3 (`compileJava`) | 1.42 s | 394 ms | 354 ms |
| Maven 3.9.16 (`compile`) | 1.38 s | 1.34 s | 1.04 s |

`cold` clones and compiles both libraries from source, where Gradle and Maven download jars;
`warm` compiles the consumer against cached dependencies; `no-op` changes nothing. Every
`ingot build` is a fresh JVM, so the numbers do not depend on a daemon being warm.
