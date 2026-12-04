# Install

Ingot is two bridges that bring git packages into Gradle and Maven builds, plus one optional
command-line tool, `ingot`. For Gradle and Maven there is nothing to install: the plugin and
the extension come from Maven Central like any build dependency, with the Ingot core inside,
and the first build writes `ingot.lock`. This guide covers each of them and how to check what
you download.

| You want | Install |
| :-- | :-- |
| Git packages in a Gradle build | Nothing: [the Gradle plugin](#the-gradle-plugin) comes from Maven Central |
| Git packages in a Maven build | Nothing: [the Maven extension](#the-maven-extension) comes from Maven Central |
| A build without Gradle or Maven, or the tools outside a build | [The native binary](#the-native-binary) |
| A change that is not released yet | [From source](#from-source) |

## Do I need the `ingot` CLI?

Not for a Gradle or Maven build: the bridges need git and the JDK 25 your build already runs
on, and lock during the build. Install the CLI for:

- standalone builds: `ingot build`, `test`, `run` and `package` ([standalone mode](standalone.md));
- the tools outside a build: `ingot init`, `outdated` and `update`, `why`, `sbom` and
  `licenses`, `release` and `api-diff`, `vendor`, `store`, `lsp` and `ide sync`
  ([commands](commands.md)).

It is a native binary for macOS and Linux ([the native binary](#the-native-binary)).

Every mode needs `git` 2.30 or newer on `PATH`, with the credentials you already use for
git (SSH agent, `gh auth`, a credential helper). Ingot never asks for a token of its own.

## The native binary

Every release from v0.7.0 on attaches a native `ingot` binary (GraalVM native image, no JVM
needed to start it) as `ingot-<version>-<os>-<arch>.tar.gz`, with a `SHA256SUMS` file:

| System | Archive |
| :-- | :-- |
| macOS, Apple silicon | `ingot-<version>-macos-arm64.tar.gz` |
| macOS, Intel | `ingot-<version>-macos-x64.tar.gz` |
| Linux x64 | `ingot-<version>-linux-x64.tar.gz` |
| Linux arm64 | `ingot-<version>-linux-arm64.tar.gz` |

Windows has no native binary yet; it is planned for v1.0.0 ([ADR-0028](adr/0028-windows-support.md)).
The Gradle plugin and the Maven extension do not need the binary: on any system they need git
and a JDK 25 only, and lock during the build.

The commands that compile (`build`, `test`, `run`, `package`) hand the work to a JDK 25 they
find on the machine; everything else runs in the binary alone
([native image](native-image.md)).

### With the install script

`scripts/install.sh [version]` picks the archive for the current OS and architecture,
verifies it against `SHA256SUMS`, and installs `ingot` to `~/.local/bin` (or
`INGOT_INSTALL_DIR`). It uses the GitHub CLI when it is authenticated and plain `curl`
otherwise.

```console
$ sh scripts/install.sh 0.9.1
```

### By hand

While the repository is private, download with an authenticated
[GitHub CLI](https://cli.github.com) and check the archive before installing it:

```console
$ v=0.9.1; a=ingot-$v-macos-arm64.tar.gz
$ gh release download v$v -R romulofebasi/ingot -p "$a" -p SHA256SUMS
$ grep " $a\$" SHA256SUMS | shasum -a 256 -c -
$ tar -xzf "$a" && install -m 0755 "ingot-$v-macos-arm64/ingot" ~/.local/bin/ingot
$ ingot --version
```

### Homebrew

A Homebrew formula is rendered for every release (`ingot.rb` among the assets). The
`brew install` tap is published when the repository moves to the public Febasi
organization ([ING-18](https://github.com/romulofebasi/ingot/issues/18)), because Homebrew
cannot download private release assets. How the tap is fed: [RELEASING.md](../RELEASING.md#homebrew-tap).

## The Gradle plugin

A settings plugin, `br.com.febasi.ingot`, next to `ingot.toml`:

```kotlin
// settings.gradle.kts
plugins { id("br.com.febasi.ingot") version "0.9.1" }
```

The plugin and its marker are on Maven Central from v0.9.0. The Gradle Plugin Portal lists it
once its one-time review of a new plugin is done; until then, resolve it from Central:

```kotlin
// settings.gradle.kts
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

An unreleased change can be used from a checkout as
[CONTRIBUTING.md](../CONTRIBUTING.md#using-a-local-build) shows. The Gradle daemon needs JDK 25.
Setup and options: [Gradle plugin](gradle-plugin.md).

## The Maven extension

A core extension for Maven 3.9 or newer, next to `ingot.toml`:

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

It is on Maven Central from v0.9.0, so Maven finds it with no extra repository. An unreleased
change can be installed into your local Maven repository from a checkout
([CONTRIBUTING.md](../CONTRIBUTING.md#using-a-local-build)). Maven runs on JDK 25. Setup and
options: [Maven extension](maven-extension.md).

## Checking what you install

- **Binaries**: every archive is listed in the release's `SHA256SUMS`; both ways above check it.
- **JVM artifacts**: the Gradle plugin and the Maven extension are signed with the Febasi
  Releases key `EA88 6FC9 A2E9 4030 F43B 22E0 B7F2 5797 003F 852C`, in [KEYS](../KEYS).
  How to check a signature: [RELEASING.md](../RELEASING.md#verifying-artifacts).

## From source

Requires JDK 25 or newer and git.

```console
$ ./gradlew :ingot-cli:installDist
$ ingot-cli/build/install/ingot/bin/ingot --help
```

The native binary needs GraalVM for Java 25, from `GRAALVM_HOME` or downloaded by Gradle on
first use ([native image](native-image.md)):

```console
$ ./gradlew :ingot-cli:nativeSmokeTest   # ingot-cli/build/native/nativeCompile/ingot
```

The full development setup, tests and conventions are in [CONTRIBUTING.md](../CONTRIBUTING.md).
