# Gradle settings plugin

The `br.com.febasi.ingot` settings plugin is the Gradle bridge of
[ADR-0001](adr/0001-dependency-layer-bridge-first.md), in the source mode of
[ADR-0009](adr/0009-usage-modes.md). It reads `ingot.toml` next to `settings.gradle.kts`,
locks and fetches through `ingot-core`, and includes every git package of the build list
as a `java-library` project. IDEs that import Gradle see each dependency as a module with
real sources.

## Requirements

- Gradle 9.0 or newer.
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

The plugin is not published to the Gradle Plugin Portal yet. Consume it from a checkout of
this repository with a composite build:

```kotlin
// settings.gradle.kts
pluginManagement {
    includeBuild("../ingot")   // path to a checkout of romulofebasi/ingot
}

plugins {
    id("br.com.febasi.ingot")
}
```

Gradle builds the plugin from source the first time and reuses it afterwards. Once the
plugin is published, the `pluginManagement` block goes away and the plugin line gains a
version: `id("br.com.febasi.ingot") version "0.3.0"`.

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
dependency on the synthesized project of that package. Kotlin calls it through the
`invoke` operator, Groovy through `call`, so the Groovy DSL reads the same:

```groovy
dependencies {
    implementation ingot('github.com/acme/money-java')
}
```

A path that is not in the build list fails the build and lists the packages that are.
Every package of the build list is accepted, including transitive ones.

The extension also offers:

| Member | Returns |
| :-- | :-- |
| `ingot.dependency("<path>")` | The same dependency as `ingot("<path>")` |
| `ingot.projectPath("<path>")` | The Gradle project path, such as `:ingot:money-java` |
| `ingot.coordinate("<path>")` | The module coordinate, such as `github.com.acme:money-java` |
| `ingot.packages` | Every package path of the build list, sorted |

### Module coordinates

Each package also has a module coordinate: the last path segment is the name and the rest,
with `/` replaced by `.`, is the group. `github.com/acme/money-java` is
`github.com.acme:money-java`. In every configuration of every project, a dependency on that
coordinate, with any version, is substituted by the synthesized project:

```kotlin
dependencies {
    implementation("github.com.acme:money-java:1.4.0")   // resolved to :ingot:money-java
}
```

Prefer `ingot(...)`; the substitution exists so that coordinates written elsewhere, for
example by a convention plugin, still land on the source project.

### Maven dependencies of packages

A package's `maven:` dependencies are added to its project unchanged, as `api`
dependencies, so its consumers get them transitively. Gradle resolves them with its own
repositories, mirrors and version conflict rules. A synthesized project has no build
script, so declare the repositories once in `settings.gradle.kts`, where every project of
the build uses them:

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

### Forks: `provides`

A package that lists a Maven coordinate in `provides` (see
[manifest.md](manifest.md#package)) replaces that artifact in every configuration of every
project, synthesized ones included. A dependency on the coordinate, with any version,
whether you wrote it, a convention plugin did or another package declared it, resolves to
the package's project:

```toml
# ingot.toml of github.com/acme/money-fork
[package]
name     = "money-fork"
provides = ["maven:com.acme:money"]
```

```kotlin
dependencies {
    implementation("com.acme:money:2.3.0")   // resolved to :ingot:money-fork
}
```

The class path then holds the fork and never the published `com.acme:money` jar, so the
two copies of the same classes cannot clash. `gradle dependencyInsight` shows the reason,
`ingot: github.com/acme/money-fork 1.0.0 provides maven:com.acme:money`.

The build fails, naming the packages involved, when:

- two packages of the build list provide the same coordinate;
- a package provides a coordinate it also lists in its own `[dependencies]`;
- a package provides the module coordinate of another package of the build list.

## Layout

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
  depends on `money-java` also compiles against `decimal-java`. `maven:` dependencies of a
  package are passed to Gradle unchanged, also as `api` (see
  [Maven dependencies of packages](#maven-dependencies-of-packages)).
- A build script a package ships (`build.gradle.kts`, `build.gradle`) is never evaluated.
  Dependencies cannot run code at build time
  ([architecture.md, Integrity](architecture.md#integrity)). A `gradle.properties` in a
  package directory is still read by Gradle as project properties of that project.
- `INGOT_HOME` selects the cache (default `~/.ingot`). The Gradle property `ingot.home`
  overrides it for one build.
- The plugin resolves, fetches and materializes sequentially and ignores `INGOT_JOBS`. The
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
built, and it is reported by the next build that asks the hosts. Force that with
`-Pingot.refresh=true`, the equivalent of `ingot lock --refresh`; CI that restores
`INGOT_HOME` from a cache should run it on a schedule, and pass `-Pingot.verify=true`
(the equivalent of `--verify`) so every cached tree is hashed again instead of trusting
its record.

## Manual check: IntelliJ IDEA import

The functional tests cover Gradle; IDE import is checked by hand before a release. An IDE
import is a Gradle build, so it resolves, verifies and fetches exactly like `./gradlew`.

1. Create a consumer: a `settings.gradle.kts` with the plugin (see Getting the plugin), an
   `ingot.toml` with at least one package that has a transitive dependency, a
   `build.gradle.kts` with `implementation(ingot("..."))`, and a `Main` class that calls the
   package. Run `./gradlew updateDaemonJvm --jvm-version=25` and `./gradlew run` once.
2. In IntelliJ IDEA, File, Open, select the consumer's `settings.gradle.kts`, Open as
   Project. Check Settings, Build, Execution, Deployment, Build Tools, Gradle: Gradle JVM is
   25 or newer (the daemon JVM criteria select it), Build and run using Gradle.
3. Gradle tool window: the project tree shows `ingot` with one child per package
   (`:ingot:money-java`, ...).
4. Project tool window: each package is a module whose content root is the directory under
   `~/.ingot/src/` and whose `src/main/java` is a source root.
5. In `Main`, Go to Declaration on a package class lands in the `.java` file of that
   directory, not in a decompiled class. The editor marks the file read-only.
6. Set a breakpoint inside the package method, Debug `Main`: execution stops there.
7. Add a new package to `ingot.toml`, reload the Gradle project: the new module appears
   and `ingot.lock` gains its entry.

Record the IntelliJ version and the result in the release pull request.
