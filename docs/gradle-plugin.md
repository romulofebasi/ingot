# Gradle settings plugin

The `br.com.febasi.ingot` settings plugin is the Gradle bridge of
[ADR-0001](adr/0001-dependency-layer-bridge-first.md), in the bridge and hybrid modes of
[ADR-0009](adr/0009-usage-modes.md). It reads `ingot.toml` next to `settings.gradle.kts` and
locks and fetches through `ingot-core`. In [binary mode](#binary-mode), the default, every git
package of the build list is compiled once per machine and consumed as a jar with its
sources jar; in [source mode](#source-mode) a package is a `java-library` project of the
build. IDEs that import Gradle see a binary package as a library with attached sources and a
source package as a module with real sources.

## Requirements

- Gradle 8.8 or newer ([ADR-0031](adr/0031-bridge-runtime-baseline.md)). The plugin uses
  `Gradle.getLifecycle().beforeProject`, new in 8.8, and refuses an older Gradle when it is
  applied: "the Ingot plugin needs Gradle 8.8 or newer, and this build runs Gradle 8.7. Upgrade
  the wrapper: ./gradlew wrapper --gradle-version 8.8". CI runs the TestKit suite on 8.8 with the
  configuration cache, compiles the plugin against the 8.8 API, and builds a Kotlin DSL project
  with the published plugin on an 8.8 daemon, with the configuration cache and with isolated
  projects (`scripts/gradle-floor-e2e.sh`), besides the suite on the Gradle this repository
  builds with.

  Isolated projects on Gradle 8.8: a build that consumes, in binary mode, a package with Maven
  artifacts fails, because the plugin makes the consumer's compile and run tasks wait for that
  package's check task in another project, which Gradle 8.8 does not allow under isolated
  projects (Gradle 9.9.3 does). Use a newer Gradle or leave isolated projects off for such a build.
- The Gradle daemon runs on JDK 25 or newer, because the plugin and the core target Java 25
  ([ADR-0007](adr/0007-own-build-toolchain-and-namespace.md)). Pin it with Gradle's daemon
  JVM criteria, which IntelliJ honors too:

  ```console
  $ ./gradlew updateDaemonJvm --jvm-version=25
  ```

  This writes `gradle/gradle-daemon-jvm.properties`; commit it. Without it, a daemon on an
  older JDK fails with "Dependency requires at least JVM runtime version 25".
  The task needs a toolchain download repository in the build (for example the foojay
  resolver plugin) and fails with "No toolchain download repositories configured" without
  one. A build without it can write the file by hand instead; Gradle then picks a JDK 25
  installed on the machine:

  ```properties
  # gradle/gradle-daemon-jvm.properties
  toolchainVersion=25
  ```
- git 2.30 or newer on the `PATH`, with your usual credentials (see
  [architecture.md](architecture.md#credentials)).

## Getting the plugin

The release pipeline publishes the plugin to the Gradle Plugin Portal and Maven Central, so one
line in `settings.gradle.kts` is all the setup. Until the Portal finishes its one-time review of
the new plugin, add `mavenCentral()` to `pluginManagement` as shown below. An unreleased change
can be used from a [local build](../CONTRIBUTING.md#using-a-local-build).

```kotlin
// settings.gradle.kts
plugins {
    id("br.com.febasi.ingot") version "0.9.1"
}
```

The plugin jar carries `ingot-core` inside it and has no dependencies. Its plugin marker and
jar are also on Maven Central, so a build whose `pluginManagement` repositories are Maven
Central only, or a company mirror of it, resolves the plugin too:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        mavenCentral()
    }
}
```

Every artifact is signed with the Febasi Releases key in [KEYS](../KEYS); Gradle's
[dependency verification](https://docs.gradle.org/current/userguide/dependency_verification.html)
can require it, and [RELEASING.md](../RELEASING.md#verifying-artifacts) shows how to check a
download by hand. To use an unreleased plugin from a checkout of this repository, see
[CONTRIBUTING.md](../CONTRIBUTING.md#using-a-local-build).

## Using packages

```toml
# ingot.toml, next to settings.gradle.kts
[package]
name = "billing"

[dependencies]
"github.com/acme/money-java" = "1.4.0"
```

```kotlin
// build.gradle.kts of any project in the build
dependencies {
    implementation(ingot("github.com/acme/money-java"))
}
```

`ingot` is an extension the plugin adds to every project. `ingot("<path>")` returns a
dependency on that package: its compiled module with the selected version in binary mode
(`github.com.acme:money-java:1.4.2`), its synthesized project in source mode. Kotlin calls it
through the `invoke` operator, Groovy through `call`, so the Groovy DSL reads the same:

```groovy
dependencies {
    implementation ingot('github.com/acme/money-java')
}
```

A path that is not in the build list fails the build and lists the packages that are.
Every package of the build list is accepted, including transitive ones.

`ingot("<path>")` is a module dependency (a project dependency in source mode), so Gradle's own
configuration block applies, for example
`implementation(ingot("<path>")) { exclude(group = "github.com.acme", module = "decimal-java") }`
to drop a transitive package from that dependency. Where scopes, shading, ProGuard and signing
live is in [build customization](build-customization.md).

The extension also offers:

| Member | Returns |
| :-- | :-- |
| `ingot.dependency("<path>")` | The same dependency as `ingot("<path>")` |
| `ingot.projectPath("<path>")` | The Gradle project path, such as `:ingot:money-java`, or a workspace member's project, such as `:lib`; fails for a package in binary mode, which has no project |
| `ingot.coordinate("<path>")` | The module coordinate, such as `github.com.acme:money-java` |
| `ingot.packages` | Every package path of the build list, sorted |

### Module coordinates

Each package also has a module coordinate: the last path segment is the name and the rest,
with `/` replaced by `.`, is the group. `github.com/acme/money-java` is
`github.com.acme:money-java`. A package in a repository subdirectory has the subdirectory in
its path, so `github.com/acme/mono/lib` is `github.com.acme.mono:lib`, distinct from the
repository root's package `github.com.acme:mono`. In every configuration of every project, a dependency on that
coordinate, with any version, is substituted by the package as the build consumes it: the
compiled module with the selected version in binary mode, the synthesized project in source
mode:

```kotlin
dependencies {
    implementation("github.com.acme:money-java:1.4.0")   // resolved to the selected 1.4.2
}
```

Prefer `ingot(...)`; the substitution exists so that coordinates written elsewhere, for
example by a convention plugin or the metadata of a compiled package, land on the package
whichever mode it is in. It is what makes the two modes interchangeable per package.

### Maven dependencies of packages

A package's `maven:` dependencies reach its consumers transitively, as their
[kind](#dependency-kinds) allows: in binary mode they are listed in the POM and Gradle module
metadata of the compiled package, in source mode they are added to its project unchanged, as
`api` dependencies (or the configuration of their kind). Either way Gradle resolves them
with its own repositories, mirrors and version conflict rules; Ingot never downloads a Maven
artifact. A synthesized project has no build script, so declare the repositories once in
`settings.gradle.kts`, where every project of the build uses them:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
```

The `maven:` entries of the root `ingot.toml` are recorded in the lock and the model but
are not added to any project: the root is your own build, so declare its Maven
dependencies in `build.gradle.kts` as usual.

### Dependency kinds

The [kinds](manifest.md#dependency-kinds) a package gives its dependencies become Gradle's own
configurations and variants ([ADR-0017](adr/0017-dependency-kinds.md)), for package paths and
`maven:` coordinates alike:

| Kind in the package's `ingot.toml` | Source mode: configuration of its project | Binary mode: variants of its module metadata | POM scope |
| :-- | :-- | :-- | :-- |
| `compile` (default) | `api` | `apiElements` and `runtimeElements` | `compile` |
| `compile-only` | `compileOnly` | neither | `provided` |
| `runtime-only` | `runtimeOnly` | `runtimeElements` | `runtime` |
| `optional = true` | `compileOnly` | neither | `compile`, `<optional>true</optional>` |

So a consumer's `compileClasspath` holds what a package exports to compiles, its
`runtimeClasspath` adds the runtime-only dependencies, and neither holds a compile-only or
optional dependency of a package, in both modes. The package itself still compiles against
them: every kind is resolved and locked, and in binary mode they are on its compile class
path. To use an optional integration, declare the same dependency in your build, with
`ingot("<path>")` or its Maven coordinate.

The kinds of the root `ingot.toml` change nothing in your build: you choose the configuration
of each dependency in `build.gradle.kts`, as before.

### Annotation processors

A package that declares annotation processors under `[build]` runs them only when your
`ingot.toml` allows them under `[allow-processors]`
([manifest](manifest.md#annotation-processors), [ADR-0020](adr/0020-annotation-processors.md)).
Otherwise the build fails during configuration, before anything is downloaded or compiled, and
the error prints the lines to add.

- The package's project gets the declared coordinates as `annotationProcessor` dependencies and
  its options as `-Akey=value` compiler arguments. Gradle resolves them from your repositories,
  like any `maven:` dependency of a package. The substitutions of packages and `provides` do not
  apply to that configuration: a processor path is its own graph.
- Its `ingotProcessors` task hands the resolved jars to the core before `compileJava` (and
  `ingotCompile`) runs: a jar whose SHA-256 differs from its `[[processor]]` entry in `ingot.lock`
  fails the build and never runs; a new jar is recorded, or with `-Pingot.locked=true` fails
  ([lockfile](lockfile.md#annotation-processors)). The task reads its inputs through providers
  and keeps no state, so the configuration cache stores it and it runs on every build.
- In binary mode a package with processors, and every package that compiles against it, needs
  Gradle to resolve the processor path, so the first build compiles it as a project and
  `ingotCompile` stores Ingot's compile of it, with `-proc:full` and that processor path, as for
  [packages that need Maven artifacts](#binary-mode). Generated sources are in its sources jar.
  The key names the SHA-256 of every pinned processor jar, so the build that first pins the path
  stores nothing; the next one stores the output, and the one after consumes the jar and runs no
  processor.
- The processors, their options and their pinned bytes are part of the output's key, so a new
  processor version, or other bytes for it on another project, is another output.
- Let IntelliJ IDEA build with Gradle (Build and run using Gradle, the default): its own
  compiler would run a package project's `annotationProcessor` path without `ingotProcessors`.

### Forks: `provides`

A package that lists a Maven coordinate in `provides` (see
[manifest.md](manifest.md#package)) replaces that artifact in every configuration of every
project, synthesized ones included. A dependency on the coordinate, with any version,
whether you wrote it, a convention plugin did or another package declared it, resolves to
the package (its compiled module in binary mode, its project in source mode):

```toml
# ingot.toml of github.com/acme/money-fork
[package]
name     = "money-fork"
provides = ["maven:com.acme:money"]
```

```kotlin
dependencies {
    implementation("com.acme:money:2.3.0")   // resolved to github.com.acme:money-fork:1.0.0
}
```

The class path then holds the fork and never the published `com.acme:money` jar, so the
two copies of the same classes cannot clash. `gradle dependencyInsight` shows the reason,
`ingot: github.com/acme/money-fork 1.0.0 provides maven:com.acme:money`.

The build fails, naming the packages involved, when:

- two packages of the build list provide the same coordinate;
- a package provides a coordinate it also lists in its own `[dependencies]`;
- a package provides the module coordinate of another package of the build list.

A package that depends on a provided coordinate compiles against the fork in binary mode
too: the fork is part of what it is compiled against, and no Maven repository is involved.

### Workspaces

When `ingot.toml` next to `settings.gradle.kts` has a [`[workspace]`](manifest.md#workspace),
every member is a project of the build: the project the settings script already includes for
the member's directory, or a new one named after its subdirectory (`lib` is `:lib`,
`tools/cli` is `:tools:cli`). Members keep their own build scripts; they are this
repository's code, not dependencies.

```text
mono/
  settings.gradle.kts      plugins { id("br.com.febasi.ingot") }
  ingot.toml               [workspace] repository = "github.com/acme/mono", members = ["lib", "app"]
  ingot.lock               one lock for the root and both members
  lib/ingot.toml, lib/build.gradle.kts
  app/ingot.toml, app/build.gradle.kts
```

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(ingot("github.com/acme/mono/lib"))   // the project :lib
}
```

`ingot("<member path>")` is the member's project, and a dependency on the member's module
coordinate (`github.com.acme.mono:lib`), with any version, is substituted by it.

## Modes


```kotlin
// settings.gradle.kts, after the plugins block
ingot {
    mode = "binary"                        // the default; "source" builds every package from source
    source("github.com/acme/money-java")   // this package from source, the others binary
}
```

The Gradle property `ingot.mode` sets the default of `mode`, for example
`./gradlew build -Pingot.mode=source` for one build. A path given to `source(...)` must be in
the build list. ADR-0009 makes binary mode the bridge default; source mode stays for working
on a dependency.

### Binary mode

Each package version is compiled once per machine into the output cache under
`$INGOT_HOME/build` ([store.md](store.md#compiled-outputs)) and the build consumes the jar.
A second project with the same dependency does not compile it again; nothing of the package
is built under the project's `build/` directory, and no `:ingot:<name>` project exists for it,
except a project without sources for a package that needs Maven artifacts, which checks its
class path (below).

**When packages are compiled.** During configuration, in the plugin's value source, when the
output is missing. Ingot compiles with `javax.tools` in the Gradle daemon, in the thread that
evaluates the value source, so the files `javac` reads are not configuration cache inputs. An
IDE sync therefore sees jars at its first import. A build whose outputs are all present only
checks one directory per package; the configuration cache is reused as before, and a pruned
output is compiled again by the next build without invalidating it.

**What is compiled.** The package's `src/main/java` against the jars of its compile class
path: the packages it requires except runtime-only ones, and what they export to compiles,
transitively ([ADR-0017](adr/0017-dependency-kinds.md)), with `javac --release <java> -g -proc:none -encoding UTF-8`, where
`<java>` is the package's `java` key (default 25), as in source mode. Annotation processors
do not run, as in source mode, where a package's processor path is empty, unless the package
declares them and you allow them ([annotation processors](#annotation-processors)).
`src/main/resources` goes into the jar. Jars have sorted entries and a fixed time, so the same inputs on the same
JDK give the same bytes. Tests of a package are not compiled.

**The key.** An output is identified by the SHA-256 of: the version of Ingot's compile
recipe; the vendor and version of the JDK that compiles (the daemon's); the options and the
release; the package's path, version, commit and content hash; the same for every package it
compiles against, transitively, compile-only and optional dependencies included; the Maven
artifacts of that closure; for each dependency that is not `compile`, its kind and
selected version, which its metadata states (a runtime-only dependency enters the key only
this way); and the package's annotation processors with their versions and options. A package compiled
against another version of one of its dependencies, or by another JDK, is another output. A
package that needs Maven artifacts adds the class path Gradle resolved for it
(packages that need Maven artifacts, below). So:

- Two projects that select the same versions share every output. A project that selects
  `decimal-java 0.9.1` where another selects `0.9.0` gets its own `money-java` output, even
  when the two `decimal-java` releases differ only in a README.
- Two projects whose daemons run different JDKs (25.0.1 and 25.0.5, or two vendors) compile
  separately and keep both outputs: `javac` output is not guaranteed identical across JDK
  builds, and a key that ignored the JDK would break "same inputs, same bytes". Upgrading the
  JDK compiles every package once more. Pin the daemon JDK (see Requirements) to share.
- The consumer's Java toolchain plays no part. The module metadata of an output declares
  `org.gradle.jvm.version` = the package's release, as `java-library` does in source mode, so
  a consumer whose toolchain is older than a package's release fails Gradle's variant
  selection in both modes instead of failing at run time.

**How it is exposed.** Each output is a small Maven repository with the jar, a sources jar,
a POM and Gradle module metadata. The plugin adds one file repository per package to
`dependencyResolutionManagement`, as exclusive content for that module, so the module is
looked up nowhere else and the repository serves nothing else. A project that declares its own
`repositories { }` ignores the settings repositories under Gradle's default
`PREFER_PROJECT` mode; the plugin adds the same repositories to such a project. The metadata
lists the package's dependencies: other packages by module coordinate and the version
selected in this build, and its `maven:` artifacts as declared. Gradle resolves the latter
from your repositories with correct transitive metadata, exactly as in source mode.

**Packages that need Maven artifacts to compile.** Ingot does not resolve Maven artifacts
(ADR-0009 rule 3), so a package whose compile class path, or that of a package it compiles
against, has a `maven:` dependency that no package `provides` cannot be compiled during
configuration. A runtime-only `maven:` dependency does not count: nothing is compiled against
it. The first build that needs it (and every package that compiles against it) builds it as a source project, and its `ingotCompile` task, which
runs after `compileJava`, compiles it again with Ingot's recipe against the class path Gradle
resolved and stores the output. The next build of this project consumes the jar.

Such an output is keyed by the class path it was compiled against, not by the declared Maven
coordinates ([ADR-0032](adr/0032-outputs-keyed-by-the-effective-class-path.md)): the key
above plus each class path entry, a Maven artifact as Gradle resolved it with the SHA-256 of
its file, a package by the key of its output, and any other file or directory (a file added to
the class path by hand) by the SHA-256 of its content. A platform or a constraint that raises
an artifact's version for every project, the synthesized ones included, therefore gives that
project its own output, whatever order projects build in. Packages without Maven artifacts are
unaffected: their class path is fixed by the lock.

- **Recorded class path.** `ingotCompile` records the Maven artifacts of the class path in
  `ingot.lock` (`[[classpath]]`, [lockfile.md](lockfile.md#class-paths-of-compiled-packages),
  not in a locked build) and the whole class path for this checkout under
  `$INGOT_HOME/bindings/`, never in the checkout. The next configuration computes the key from
  the lock, or from the machine's record when the lock records the same Maven artifacts (a
  record differs from the lock's key only in what the lock cannot state: a package of the
  closure built from source, or the order of two entries that provide the same class), and
  consumes the output without resolving anything. Another checkout of the same lock, such as a
  CI job with a warm `INGOT_HOME`, consumes it at once. A package the lock records no class path
  for is built as a project, and its record is neither written nor read until the lock records
  one; its `ingotCompile` finds the stored output when the class path is the same.
- **Locked builds.** With `-Pingot.locked=true`, a class path that differs from the one
  `ingot.lock` records fails the build on every run, in `ingotCheck` or `ingotCompile`, with a
  message to update `ingot.lock`: build once without `ingot.locked`, review the `[[classpath]]`
  entries and commit them. A locked build never writes the lock, and never passes on the
  strength of a machine record.
- **Checked on every build.** A package consumed this way also has a project without sources,
  `:ingot:<name>`, whose `ingotCheck` resolves its class path again and compares its key with the
  output consumed. Every task of the build's own projects that compiles or runs against the
  packages runs after it: any `AbstractCompile` (Java, Groovy, Scala), Kotlin compile tasks
  (recognized by their type name, so the plugin does not depend on the Kotlin plugin), `Test`
  and `JavaExec`, in projects with or without the Java plugin. A workspace member skips only
  the checks of packages that compile against it, since those checks need its classes. When the
  keys differ (build logic added a platform, a repository serves other bytes), the check
  compiles and records the output of the class path Gradle resolves now and fails the build
  with "run the build again": nothing compiles against, or runs, the other output. The check is
  up to date while its class path does not change. A custom task of another type that reads
  the jar is not ordered after it.
- **The cost of the check projects.** They appear in the IDE as empty projects, and Gradle
  resolves their compile class path on each build (the check itself is skipped while it is up to
  date). Their `jar`, `test` and `assemble` tasks are disabled.
- **The package's own class path is what counts.** The check compares the class path Gradle
  resolves for the package's project, which build logic applied to every project changes. A
  platform or constraint applied only in your own project changes the version your project runs
  with, not the bytecode of the package: the package stays compiled against its own class path,
  as a published library is compiled against its declared versions.
- `-Pingot.refresh=true` also ignores the machine's records.

**Errors.** A package that does not compile fails the build during configuration with
`javac`'s errors, the file and line inside the package, and the JDK used. Nothing is
cached for it. To see the errors in the IDE, build that package from source with
`ingot { source("<path>") }`.

**Concurrency.** Two builds that compile the same output at once, in one or two projects,
each write it to `$INGOT_HOME/build/tmp/` and rename it into place; the second rename finds
the entry published and drops its copy. Both wrote the same bytes.

**Integrity.** `-Pingot.verify=true` also checks every output's jars against the SHA-256 in
its record; one that differs is removed with a warning and compiled again.

**Prebuilt jars.** With `[prebuilt] use = "signed"` in the root `ingot.toml`, a missing output
of a package whose signed tag states its jar's SHA-256 is downloaded from the package's GitHub
release instead of compiled, after the core verifies the tag again and the digests; anything
that does not match is compiled as above ([prebuilt binaries](prebuilt.md)). The plugin never
resolves for it and never writes the lock.

### Source mode

A package in source mode is a `java-library` project of the build, compiled by Gradle in
every project that uses it, the behavior of ING-8 (layout below). Use it to work on a
dependency: set breakpoints, read it as a module, or see its compile errors in the IDE. The
cached tree is still read-only. Packages compiled in binary mode that depend on a source
package are compiled by Ingot from the same commit, and the substitution hands them the
source project at run time.

## Source mode layout

For a build list with `github.com/acme/money-java` and `github.com/acme/decimal-java`:

| Gradle project | Project directory | Build directory |
| :-- | :-- | :-- |
| `:ingot` | `build/ingot` | (groups the packages, builds nothing) |
| `:ingot:money-java` | `~/.ingot/src/github.com/acme/money-java@1.4.2-a91f3c0b2d4e` | `build/ingot/money-java` |
| `:ingot:decimal-java` | `~/.ingot/src/github.com/acme/decimal-java@0.9.1-5be27d4a1b2c` | `build/ingot/decimal-java` |

- The project directory is the read-only source tree in the Ingot cache. Nothing is ever
  written there; outputs go to `build/ingot/<name>` under the root project, so `clean`
  removes them.
- The project name is the package `name`. When two packages share a name, both use a name
  derived from the full path, such as `github-com-a-util`.
- Each project gets `group` and `version` from its coordinate and resolved version, so
  `money-java-1.4.2.jar` says what it is.
- Sources follow the standard layout: `src/main/java` and `src/main/resources`. The
  package's tests are not compiled: they need its dev-dependencies, which consumers never
  inherit.
- `javac --release` is the package's `java` key (default 25).
- Dependencies between packages come from the resolution graph and are `api`
  dependencies, because a package has no api and implementation split: a consumer that
  depends on `money-java` also compiles against `decimal-java`. A compile-only or optional
  dependency is `compileOnly` and a runtime-only one `runtimeOnly`
  ([dependency kinds](#dependency-kinds)). A dependency compiled in
  binary mode is a module dependency on its coordinate and selected version. `maven:` dependencies of a
  package are passed to Gradle unchanged, also as `api` (see
  [Maven dependencies of packages](#maven-dependencies-of-packages)).
- A build script a package ships (`build.gradle.kts`, `build.gradle`) is never evaluated.
  Dependencies cannot run code at build time, except annotation processors the root manifest
  allows ([architecture.md, Integrity](architecture.md#integrity)). A `gradle.properties` in a
  package directory is still read by Gradle as project properties of that project.
- `INGOT_HOME` selects the cache (default `~/.ingot`). The Gradle property `ingot.home`
  overrides it for one build.
- The plugin resolves, fetches, materializes and, in binary mode, compiles sequentially and ignores `INGOT_JOBS`. The
  configuration cache leaves untracked only the file system access of the thread that
  evaluates the plugin's value source; work on other threads would turn every mirror check
  and every hashed source file into a configuration input. The warm path makes no network
  call, so this only costs time on a cold or `-Pingot.refresh=true` build; CI that starts
  cold can run `ingot fetch` (parallel, see
  [parallel resolution](architecture.md#parallel-resolution)) before Gradle.

## The lock and CI

On every build the plugin resolves `ingot.toml` with the core, verifies `ingot.lock` (moved
tags and content hashes, see [lockfile.md](lockfile.md)) and materializes the sources.
Locally it writes `ingot.lock` when the resolution changed, like `ingot lock`, and logs
`ingot: wrote .../ingot.lock`.

In CI, never let a build change the lock. Pass `ingot.locked`, the equivalent of
`--locked`:

```console
$ ./gradlew build -Pingot.locked=true
```

The build then fails when there is no `ingot.lock` or when it is out of date, and names the
difference. To make it the default on a CI machine instead of passing it per command, put
`ingot.locked=true` in that machine's `~/.gradle/gradle.properties`. Do not put it in the
project's `gradle.properties`, or local builds can no longer update the lock.

When the project opts in (`transport = "vendor"` or `transport = "import"` under
`[package]`) and has a vendored tree (`ingot vendor`, see [vendor.md](vendor.md)) or an
imported bundle (`ingot fetch --import`, see [trusted-export.md](trusted-export.md)), the
synthesized projects point at `vendor/ingot/<package>@<version>` or
`.ingot/import/<package>@<version>` instead of the cache. The
plugin verifies every vendored file on each build, and a locked build from a vendored tree
needs neither the git hosts nor `INGOT_HOME`. The same holds for an imported bundle.

## Configuration cache

The plugin is compatible with the configuration cache. Resolution runs as a Gradle value
source, so it runs again on every build and a cached configuration is reused only when the
result is the same. A changed `ingot.toml`, a changed lock or a tampered cache is therefore
never hidden by a cached configuration.

When `ingot.toml` is unchanged and every locked commit is cached, the build takes the
[lock fast path](lockfile.md#the-fast-path): no `git ls-remote`, no fetch, and every tree
answered by its [verification record](lockfile.md#verify-once) without reading its files. It reads no tags, so a moved tag cannot change what is
built, and it is reported by the next build that asks the hosts. After an edit of
`ingot.toml`, the packages the lock still settles are answered from the cache as well, and
only the packages the edit touches are read from their hosts
([settled packages](lockfile.md#settled-packages)). Both happen inside the value source, so
the configuration cache inputs do not change: the result is still the build list. Force a
read of every host with
`-Pingot.refresh=true`, the equivalent of `ingot lock --refresh`, which also ignores the class
paths this machine recorded for packages that need Maven artifacts; CI that restores
`INGOT_HOME` from a cache should run it on a schedule, and pass `-Pingot.verify=true`
(the equivalent of `--verify`) so every cached tree is hashed again instead of trusting
its record. In binary mode the value source also checks one output directory per package,
so a pruned output is compiled again on the next build while the cached configuration is
still reused: its result, the repository paths, does not change.

## Manual check: IntelliJ IDEA import

The functional tests cover Gradle, including the artifact resolution query IntelliJ uses to
download sources (`BinaryModeTest.theSourcesJarIsAttachedForIdes`); the IDE itself is
checked by hand before a release. An IDE import is a Gradle build, so it resolves, verifies,
fetches and, in binary mode, compiles exactly like `./gradlew`.

1. Create a consumer: a `settings.gradle.kts` with the plugin (see Getting the plugin), an
   `ingot.toml` with at least one package that has a transitive dependency, a
   `build.gradle.kts` with `implementation(ingot("..."))`, and a `Main` class that calls the
   package. Run `./gradlew updateDaemonJvm --jvm-version=25` and `./gradlew run` once.
2. In IntelliJ IDEA, File, Open, select the consumer's `settings.gradle.kts`, Open as
   Project. Check Settings, Build, Execution, Deployment, Build Tools, Gradle: Gradle JVM is
   25 or newer (the daemon JVM criteria select it), Build and run using Gradle.

Binary mode (the default):

3. Gradle tool window: no `ingot` project. Project tool window, External Libraries: one
   library per package, such as `Gradle: github.com.acme:money-java:1.4.2`, whose class root
   is the jar under `~/.ingot/build/<key>/repo/` and whose sources root is the
   `-sources.jar` next to it (Project Structure, Libraries, or the library's context menu).
4. In `Main`, Go to Declaration on a package class lands in the `.java` file of the sources
   jar, not in a decompiled class: the editor shows no "Decompiled .class file" banner and
   no "Download Sources" or "Choose Sources" prompt.
5. Set a breakpoint inside the package method in that file, Debug `Main`: execution stops
   there, and the variables view shows local variables (the jar is compiled with `-g`).
6. Add `ingot { source("<that package>") }` to `settings.gradle.kts` and reload the Gradle
   project: the package becomes the module `:ingot:<name>` (the source mode steps below
   apply), the other packages stay libraries. Remove it and reload: it is a library again.

Source mode (`ingot { mode = "source" }`, or a package listed in `source(...)`):

7. Gradle tool window: the project tree shows `ingot` with one child per source package
   (`:ingot:money-java`, ...).
8. Project tool window: each such package is a module whose content root is the directory
   under `~/.ingot/src/` and whose `src/main/java` is a source root.
9. In `Main`, Go to Declaration on a package class lands in the `.java` file of that
   directory. The editor marks the file read-only.
10. Set a breakpoint inside the package method, Debug `Main`: execution stops there.

Both modes:

11. Add a new package to `ingot.toml`, reload the Gradle project: the new library (binary)
    or module (source) appears and `ingot.lock` gains its entry.

Record the IntelliJ version, the mode and the result in the release pull request.
