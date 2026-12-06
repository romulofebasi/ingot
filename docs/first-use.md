# First use

Adopt Ingot in a project you already have. Every project starts the same way, then takes
the lane of the build it already uses: Maven, Gradle, or no build tool at all
([ADR-0009](adr/0009-usage-modes.md) defines the three modes). On Maven and Gradle there is
nothing to install beyond the git and JDK your build already needs: the plugin or extension
comes from Maven Central. Only the standalone lane needs the `ingot` CLI.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/first-use/first-use-dark.svg">
  <img src="assets/first-use/first-use-light.svg" width="880" alt="First pour. Every lane starts the same: write ingot.toml by hand or with ingot init, the first build writes ingot.lock, and you commit both. Already on Maven: bridge mode, nothing to install; add .mvn/extensions.xml and a dependency in pom.xml, run mvn verify, and each git package becomes a reactor module built from source. Already on Gradle: hybrid mode, nothing to install; add the plugin to settings.gradle.kts and implementation(ingot(...)) to build.gradle.kts, run ./gradlew build, and each git package is compiled once per machine into a jar with sources. Fresh, or no custom build logic: standalone mode, which needs the ingot CLI; keep src/main/java, no build scripts, run ingot build for a reproducible jar in build/libs.">
</picture>

| Your project | Lane | First command | You get |
| :-- | :-- | :-- | :-- |
| Already on Maven | [Bridge](#bridge-maven) | `mvn verify` | Each git package as a reactor module, built from source |
| Already on Gradle | [Hybrid](#hybrid-gradle) | `./gradlew build` | Each git package as a jar with sources, compiled once per machine |
| Fresh, or no custom build logic | [Standalone](#standalone-no-build-tool) | `ingot build` | A reproducible jar in `build/libs`, without build scripts |

Every lane reads the same `ingot.toml` and `ingot.lock`, so changing lanes later changes
build files, not dependencies.

A git dependency must be an Ingot package: an `ingot.toml` in its tree and `v` tags. Ingot
never runs a library's build, so a library with generated sources, Kotlin or an unusual layout
needs adapting or is not supported: [which libraries Ingot can build](eligibility.md) lists the
shapes, each checked weekly against real libraries.

## Try it locally

Before touching a real project, see the whole loop in two minutes with the `ingot` CLI
([install](install.md#the-native-binary)) and a JDK 25 or newer. A local git repository
stands in for the library's host, so no account or server is needed: the script tags a
library, `money`, at `v1.0.0`, and creates an app that depends on it through an absolute
`git` path ([git URLs](security.md#git-urls) lists the accepted forms).

```sh
mkdir ingot-demo && cd ingot-demo && git init -q money && cd money && mkdir -p src/main/java/money
echo 'package money; public record Money(long cents) {}' > src/main/java/money/Money.java
printf '[package]\nname = "money"\njava = "25"\n' > ingot.toml
git add . && git commit -qm "money 1.0.0" && git tag v1.0.0 && cd ..

mkdir -p app/src/main/java/app && cd app
echo 'package app; public class Main { public static void main(String[] a) { System.out.println(new money.Money(1999)); } }' > src/main/java/app/Main.java
printf '[package]\nname = "app"\nmain = "app.Main"\n\n[dependencies]\n"example.com/you/money" = { version = "1.0.0", git = "%s" }\n' "$(cd ../money && pwd)" > ingot.toml
```

Then run the app, ask why that version was chosen, and move the tag behind Ingot's back:

```console
$ ingot run                         # resolves, writes ingot.lock, compiles, runs
compiled example.com/you/money 1.0.0 into the output cache
compiled app (1 source) in 0.05s
Money[cents=1999]

$ ingot why example.com/you/money   # which requirement chose this version
example.com/you/money 1.0.0 (54296f2)
selected by MVS: the highest version any requirement names

root
└── example.com/you/money 1.0.0  ingot.toml:6  <- decisive

$ (cd ../money && git commit -q --allow-empty -m "rewrite history" && git tag -f v1.0.0)
$ ingot lock --refresh              # the tag moved: Ingot refuses it
error: tag v1.0.0 of example.com/you/money moved: ingot.lock has commit 54296f2..., the repository now has efd14b6...
If the new commit is legitimate, delete that [[package]] entry from ingot.lock and run `ingot lock` again, so the change is visible in review.
```

The commits differ on your machine. Without `--refresh`, `ingot lock` answers from
`ingot.lock` and the cache and does not ask the host; `ingot outdated` reports the moved tag
too ([freshness](freshness.md)).

## Try it with a public package

On a real host no `git` key is needed: the package path is the repository, read over HTTPS
with your git credentials, or with none for a public repository
([package paths](manifest.md#package-paths)). Ingot's reference package,
[touchstone](https://github.com/romulofebasi/ingot-touchstone), is a tiny public library for
gold fineness and karats with signed tags `v1.0.0` and `v1.1.0`
([ADR-0030](adr/0030-public-reference-package.md)). An app that uses it, without an account:

```sh
mkdir -p touchstone-demo/src/main/java/app && cd touchstone-demo
cat > src/main/java/app/Main.java <<'EOF'
package app;

import br.com.febasi.touchstone.Fineness;

public class Main {
    public static void main(String[] args) {
        System.out.println(Fineness.parse("18K"));
    }
}
EOF
printf '[package]\nname = "app"\nmain = "app.Main"\n\n[dependencies]\n"github.com/romulofebasi/ingot-touchstone" = "1.0.0"\n' > ingot.toml
```

```console
$ ingot run                         # fetches https://github.com/romulofebasi/ingot-touchstone.git
compiled github.com/romulofebasi/ingot-touchstone 1.0.0 into the output cache
compiled app (1 source) in 0.06s
750 (18K)

$ ingot outdated                    # the newer release, read from the host
package                                   locked              compatible          latest
github.com/romulofebasi/ingot-touchstone  1.0.0 (2026-12-05)  1.1.0 (2026-12-05)  -
...

$ ingot why github.com/romulofebasi/ingot-touchstone
github.com/romulofebasi/ingot-touchstone 1.0.0 (72a6758)
selected by MVS: the highest version any requirement names

root
└── github.com/romulofebasi/ingot-touchstone 1.0.0  ingot.toml:6  <- decisive

$ ingot update github.com/romulofebasi/ingot-touchstone
updated github.com/romulofebasi/ingot-touchstone from 1.0.0 to 1.1.0 in ingot.toml
wrote ingot.lock
```

To accept only tags signed by touchstone's key, add the
[trust policy of the example](trust.md#a-public-example-touchstone) to `ingot.toml`. The same
dependency works in the Gradle and Maven lanes below; a weekly job checks all three
(`scripts/touchstone-e2e.sh`).

## Every lane starts the same

1. **Write `ingot.toml`** at the root of the build, next to `settings.gradle.kts` or `.mvn`:
   by hand, or with `ingot init` if you have the CLI, which also sets up the build
   ([below](#with-the-cli-ingot-init-and-ingot-doctor)). Add your git dependencies:

   ```toml
   # ingot.toml
   [package]
   name = "billing"
   java = "25"

   [dependencies]
   "github.com/romulofebasi/ingot-touchstone" = "1.0.0"
   ```

2. **Add Ingot to your build**, in the lane below that matches it.
3. **Build.** The first `./gradlew build`, `mvn verify` or `ingot build` resolves and writes
   `ingot.lock`. Commit it with `ingot.toml`. With the CLI, `ingot lock` does the same without
   building.

Every key of the manifest is in the [manifest reference](manifest.md).

### What you install

| Lane | Install | Already on the machine |
| :-- | :-- | :-- |
| Bridge (Maven) | Nothing: the extension comes from Maven Central, with the Ingot core inside | git 2.30 or newer, Maven 3.9 or newer, JDK 25 |
| Hybrid (Gradle) | Nothing: the plugin comes from Maven Central, with the Ingot core inside ([until the Plugin Portal lists it](install.md#the-gradle-plugin)) | git 2.30 or newer, Gradle 9.0 or newer, JDK 25 |
| Standalone | The [`ingot` CLI](install.md#the-native-binary), a native binary for macOS and Linux | git 2.30 or newer, JDK 25 to compile |

git uses the credentials you already have (SSH agent, `gh auth`, a credential helper). In the
bridge and hybrid lanes the CLI is optional: install it for the tools outside a build listed
in [install](install.md#do-i-need-the-ingot-cli).

### With the CLI: `ingot init` and `ingot doctor`

`ingot doctor` checks the machine first: git 2.30 or newer, a JDK 25 for your build, the build
tool version and the Ingot home, each with a fix when something is missing
([install](install.md#check-the-setup)).

Run `ingot init` at the root of the build, next to `settings.gradle.kts`,
`pom.xml` or `src/`. It detects the lane from the files (it never runs the build) and
prints every change as a unified diff; `ingot init --yes` applies it:

```console
$ ingot init
detected: Gradle (Kotlin DSL), settings.gradle.kts
  name    billing (rootProject.name in settings.gradle.kts)
  java    25 (the toolchain in build.gradle.kts)
  module  (not set)

--- /dev/null
+++ b/ingot.toml
@@ -0,0 +1,9 @@
...
--- a/settings.gradle.kts
+++ b/settings.gradle.kts
@@ -1,11 +1,13 @@
 pluginManagement {
     repositories {
         gradlePluginPortal()
+        mavenCentral()
     }
 }

 plugins {
     id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
+    id("br.com.febasi.ingot") version "0.11.1"
 }

 rootProject.name = "billing"

ingot.toml           new: package billing, java 25
settings.gradle.kts  the plugin br.com.febasi.ingot 0.11.1 in plugins {}, Maven Central in pluginManagement
dry run: 2 files would change; run `ingot init --yes` with the same options to apply
...
$ ingot init --yes
```

- **What it writes.** `ingot.toml`, plus the setup of the lane below: the settings plugin
  (and Maven Central in `pluginManagement` while the Plugin Portal review is pending;
  `--no-plugin-repository` leaves it out), `.mvn/extensions.xml`, or `.gitignore` entries.
  The package name, the module and the Java release come from the build only when it
  states them literally (`rootProject.name`, a toolchain, `<artifactId>`,
  `<maven.compiler.release>`, `module-info.java`); a computed value is flagged for you to set.
- **Multi-project builds.** Gradle `include` and Maven `<modules>` become a
  [workspace](manifest.md#workspace): the diff lists the members, each with its own
  `ingot.toml`, and the repository path comes from the `origin` remote. `--single` sets up
  the root alone.
- **What it does not do.** It never edits dependencies, and it never edits a file whose
  shape it does not know (a computed `plugins` block, a block on one line, an edit that would
  land in a comment): it prints the
  snippet to add and where instead, applies the other files, and exits with 1 so a script
  or CI job notices. It reads build files as UTF-8 only, and refuses one that is not, and it
  never writes through a symbolic link. With `--yes` it refuses a tracked file with uncommitted
  changes unless `--force`. JitPack coordinates and Gradle `sourceControl` blocks get a hint
  with the matching `ingot.toml` line, not an edit; the line works once that repository has an
  `ingot.toml` and `v` tags ([eligibility](eligibility.md)).
- **Again.** Run twice, it reports "nothing to change". `--mode gradle|maven|standalone`
  overrides the detection. It ends with the offline `ingot doctor`.
- **A library.** `ingot init --library` adds what a library needs to ship through git: a
  release workflow with the API diff gate, a locked CI job, a `TRUST.md` for consumers and the
  badge ([publishing a library](release.md#publishing-a-library)).

The sections below show what `ingot init` sets up in each lane, to read before applying it or
to do by hand.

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
    <version>0.11.1</version>
  </extension>
</extensions>
```

```xml
<!-- pom.xml -->
<dependency>
  <groupId>github.com.romulofebasi</groupId>
  <artifactId>ingot-touchstone</artifactId>
  <version>1.0.0</version>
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
plugins { id("br.com.febasi.ingot") version "0.11.1" }
```

```kotlin
// build.gradle.kts
dependencies {
    implementation(ingot("github.com/romulofebasi/ingot-touchstone"))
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
"github.com/romulofebasi/ingot-touchstone" = "1.0.0"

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
[build customization](build-customization.md). Locked builds: [CI recipes](ci.md). Pull request builds without
the libraries' git credentials: [pull request builds](pr-builds.md).
