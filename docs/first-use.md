# First use

Adopt Ingot in a project you already have. Every project starts the same way, then takes
the lane of the build it already uses: Maven, Gradle, or no build tool at all
([ADR-0009](adr/0009-usage-modes.md) defines the three modes).

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/first-use/first-use-dark.svg">
  <img src="assets/first-use/first-use-light.svg" width="880" alt="First pour. Every lane starts with ingot init, ingot lock and committing both files. Already on Maven: bridge mode; add .mvn/extensions.xml and a dependency in pom.xml, run mvn verify, and each git package becomes a reactor module built from source. Already on Gradle: hybrid mode; add the plugin to settings.gradle.kts and implementation(ingot(...)) to build.gradle.kts, run ./gradlew build, and each git package is compiled once per machine into a jar with sources. Fresh, or no custom build logic: standalone mode; keep src/main/java, no build scripts, run ingot build for a reproducible jar in build/libs.">
</picture>

| Your project | Lane | First command | You get |
| :-- | :-- | :-- | :-- |
| Already on Maven | [Bridge](#bridge-maven) | `mvn verify` | Each git package as a reactor module, built from source |
| Already on Gradle | [Hybrid](#hybrid-gradle) | `./gradlew build` | Each git package as a jar with sources, compiled once per machine |
| Fresh, or no custom build logic | [Standalone](#standalone-no-build-tool) | `ingot build` | A reproducible jar in `build/libs`, without build scripts |

Every lane reads the same `ingot.toml` and `ingot.lock`, so changing lanes later changes
build files, not dependencies.

## Every lane starts the same

1. **Install `ingot`** and check that `git` 2.30 or newer is on `PATH`, with the git
   credentials you already use ([install](install.md)).
2. **Declare.** `ingot init` writes an `ingot.toml` for the current directory, at the root of
   the build, next to `settings.gradle.kts` or `.mvn`. Add your git dependencies:

   ```toml
   # ingot.toml
   [package]
   name = "billing"
   java = "25"

   [dependencies]
   "github.com/acme/money-java" = "1.4.0"
   ```

3. **Lock.** `ingot lock` resolves and writes `ingot.lock`. Commit both files.

The Gradle plugin and the Maven extension also write `ingot.lock` when the resolution
changes, so step 3 can be your first build. Every key of the manifest is in the
[manifest reference](manifest.md).

## Bridge: Maven

For a Maven build: Maven 3.9 or newer, running on JDK 25. The core extension adds every git
package of the build list to the reactor as a module whose sources are the read-only tree in
the Ingot cache, and Maven compiles it with its own plugins in the same build.

| File | Change |
| :-- | :-- |
| `ingot.toml` | New: your git dependencies |
| `.mvn/extensions.xml` | New: the Ingot core extension, next to `ingot.toml` |
| `pom.xml` | Changed: a `<dependency>` per git package you use |

```xml
<!-- .mvn/extensions.xml -->
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>0.9.1</version>
  </extension>
</extensions>
```

```xml
<!-- pom.xml -->
<dependency>
  <groupId>github.com.acme</groupId>
  <artifactId>money-java</artifactId>
  <version>1.4.2</version>
</dependency>
```

The coordinate is the package path: the last segment is the `artifactId`, the rest with `/`
replaced by `.` is the `groupId`. The version comes from `ingot.lock`; write the locked one
so an IDE that reads the POM alone matches the module.

```console
$ mvn verify                      # writes ingot.lock when the resolution changed
$ mvn verify -Dingot.locked=true  # in CI: fail instead of changing ingot.lock
```

In depth: [Maven extension](maven-extension.md).

## Hybrid: Gradle

For a Gradle build: Gradle 9.0 or newer, with the daemon on JDK 25. The settings plugin runs
in binary mode by default: each git package is compiled once per machine and consumed as a
jar with a sources jar, so your IDE navigates and debugs into it.

| File | Change |
| :-- | :-- |
| `ingot.toml` | New: your git dependencies |
| `settings.gradle.kts` | Changed: the `br.com.febasi.ingot` plugin, next to `ingot.toml` |
| `build.gradle.kts` | Changed: `implementation(ingot("<path>"))` in the projects that use a package |

```kotlin
// settings.gradle.kts
plugins { id("br.com.febasi.ingot") version "0.9.1" }
```

```kotlin
// build.gradle.kts
dependencies {
    implementation(ingot("github.com/acme/money-java"))
}
```

```console
$ ./gradlew build                      # writes ingot.lock when the resolution changed
$ ./gradlew build -Pingot.locked=true  # in CI: fail instead of changing ingot.lock
```

To work on a dependency, `ingot { source("<path>") }` builds that one package from source
while the others stay binary; `ingot { mode = "source" }` builds all of them from source,
the bridge mode on Gradle. Pinning the daemon to JDK 25 and every option:
[Gradle plugin](gradle-plugin.md).

## Standalone: no build tool

For services, libraries and tools without custom build logic, that can drop Gradle or Maven.
It is opt-in: no plugins, no build scripts, no hooks. The project keeps the standard layout
(`src/main/java`, `src/main/resources`, `src/test/java`, `src/test/resources`) and needs a JDK
25 on the machine to compile.

| File | Change |
| :-- | :-- |
| `ingot.toml` | New: dependencies, `[package] main` for `ingot run`, test libraries in `[dev-dependencies]` |
| `src/main/java` | Unchanged |
| Build scripts | Not needed |

```toml
# ingot.toml
[package]
name = "billing"
java = "25"
main = "com.acme.billing.Main"

[dependencies]
"github.com/acme/money-java" = "1.4.0"

[dev-dependencies]
"maven:org.junit.jupiter:junit-jupiter" = "6.0.1"
"maven:org.junit.platform:junit-platform-console" = "6.0.1"
```

```console
$ ingot build             # javac into build/libs, skipped when nothing changed
$ ingot test              # JUnit Platform
$ ingot run -- --port 8080
$ ingot package --fat     # one runnable jar
```

Git packages are compiled once per machine, as in hybrid mode; your own packages are
compiled into reproducible jars in `build/`. In depth: [standalone mode](standalone.md).

## Where things live in each lane

Where scopes, exclusions, shading, ProGuard and signing live in each lane:
[build customization](build-customization.md). Locked builds and CI without credentials:
[CI recipes](ci.md).
