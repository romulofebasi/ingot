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
- the tools outside a build: `ingot init`, `doctor`, `outdated` and `update`, `why`, `sbom` and
  `licenses`, `release` and `api-diff`, `vendor`, `store`, `lsp` and `ide sync`
  ([commands](commands.md)).

It is a native binary for macOS and Linux, and for Windows x64 from v0.11.1
([the native binary](#the-native-binary)).

Every mode needs `git` 2.30 or newer on `PATH`, with the credentials you already use for
git (SSH agent, `gh auth`, a credential helper). Ingot never asks for a token of its own.

## Supported platforms

| Platform | `ingot` binary | Gradle plugin and Maven extension |
| :-- | :-- | :-- |
| macOS arm64 and x64 | Yes | Yes |
| Linux x64 and arm64 | Yes | Yes |
| Windows x64 | From v0.11.1 ([the native binary](#the-native-binary)) | Yes, tested on every change to them and nightly |

On Windows the bridges need Git for Windows 2.30 or newer on `PATH` and JDK 25, as elsewhere.
Packages whose trees hold names Windows cannot hold are refused on every system
([security.md](security.md#names-windows-cannot-hold)); what else differs on Windows is in
[security.md](security.md#windows) and [store.md](store.md#windows).

## The native binary

Every release from v0.7.0 on attaches a native `ingot` binary (GraalVM native image, no JVM
needed to start it) as `ingot-<version>-<os>-<arch>.tar.gz`, with a `SHA256SUMS` file. From
v0.11.1 a Windows x64 build is attached as a `.zip` ([ADR-0028](adr/0028-windows-support.md)):

| System | Archive |
| :-- | :-- |
| macOS, Apple silicon | `ingot-<version>-macos-arm64.tar.gz` |
| macOS, Intel | `ingot-<version>-macos-x64.tar.gz` |
| Linux x64 | `ingot-<version>-linux-x64.tar.gz` |
| Linux arm64 | `ingot-<version>-linux-arm64.tar.gz` |
| Windows x64 (from v0.11.1) | `ingot-<version>-windows-x64.zip` |

Each archive holds one directory, `ingot-<version>-<os>-<arch>/`, with the binary (`ingot.exe`
on Windows) and a `lib/` directory of JVM jars that the compiling commands use. Windows on Arm64
runs the x64 binary under emulation. The Gradle plugin and the Maven extension do not need the
binary: on any system they need git and a JDK 25 only, and lock during the build.

The commands that compile (`build`, `test`, `run`, `package`) hand the work to a JDK 25 they
find on the machine; everything else runs in the binary alone
([native image](native-image.md)).

### With the install script

Two scripts do the same job: they pick the archive for the machine, verify it against
`SHA256SUMS`, install it and print `ingot --version`. Both take the version from
`INGOT_VERSION` (default: the latest release) and the target directory from
`INGOT_INSTALL_DIR`, so they also run as one-liners.

| | macOS and Linux | Windows (from v0.11.1) |
| :-- | :-- | :-- |
| Script | `scripts/install.sh` (POSIX `sh`) | `scripts/install.ps1` (Windows PowerShell 5.1 or PowerShell 7) |
| Installs to | `~/.local/bin/ingot`, jars in `~/.local/lib/ingot` | `%LOCALAPPDATA%\Programs\ingot\ingot.exe`, jars in its `lib\` |
| `PATH` | Prints a hint if the directory is not on it | Adds the directory to the user `PATH` (`HKCU\Environment`), keeping every other entry |
| Downloads with | `gh` when authenticated, otherwise `curl` | `gh` when authenticated, otherwise `Invoke-WebRequest` |

The release assets download anonymously, so these one-liners install the latest release:

```console
$ curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | sh
```

```powershell
PS> irm https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.ps1 | iex
```

A specific version: `curl -fsSL .../install.sh | INGOT_VERSION=0.11.1 sh` on macOS and Linux,
`$env:INGOT_VERSION = '0.11.1'` before the one-liner on Windows. The script looks the latest
release up through the GitHub API, which limits anonymous requests per address; if that lookup
fails, set `INGOT_VERSION`, or authenticate the [GitHub CLI](https://cli.github.com) and the
script downloads with `gh`.

From a checkout: `sh scripts/install.sh 0.11.1`, or
`powershell -ExecutionPolicy Bypass -File scripts\install.ps1` on Windows.

`install.ps1` marks its directory with a `.ingot-install` file and refuses a directory that
holds anything else, since an update replaces `lib\`. `INGOT_BASE_URL` points it at a mirror of
the release assets; the mirror is fully trusted (it serves `SHA256SUMS` too) and must be https,
except on `127.0.0.1` or `localhost`.

### By hand

Download the archive and `SHA256SUMS` from the
[release page](https://github.com/romulofebasi/ingot/releases) (or with
`gh release download`) and check the archive before installing it:

```console
$ v=0.11.1; a=ingot-$v-macos-arm64.tar.gz; u=https://github.com/romulofebasi/ingot/releases/download/v$v
$ curl -fsSLO "$u/$a" -O "$u/SHA256SUMS"
$ grep " $a\$" SHA256SUMS | shasum -a 256 -c -
$ tar -xzf "$a" && install -m 0755 "ingot-$v-macos-arm64/ingot" ~/.local/bin/ingot
$ ingot --version
```

On Windows, keep `ingot.exe` and `lib\` together, as the archive has them:

```powershell
PS> $v = '1.0.0'; $a = "ingot-$v-windows-x64.zip"
PS> $u = "https://github.com/romulofebasi/ingot/releases/download/v$v"
PS> Invoke-WebRequest "$u/$a" -OutFile $a; Invoke-WebRequest "$u/SHA256SUMS" -OutFile SHA256SUMS
PS> (Get-FileHash $a -Algorithm SHA256).Hash.ToLower()   # must match the line for $a in SHA256SUMS
PS> Expand-Archive $a -DestinationPath .
PS> .\ingot-$v-windows-x64\ingot.exe --version
```

### Homebrew

A Homebrew formula is rendered for every release (`ingot.rb` among the assets). The
`brew install` tap is not created yet: it is set up with the move to the public organization
([ING-18](https://github.com/romulofebasi/ingot/issues/18)). Until then, use the install script
or install by hand. How the tap is fed: [RELEASING.md](../RELEASING.md#homebrew-tap).

### Scoop

From v0.11.1 a [Scoop](https://scoop.sh) manifest is rendered for every release (`ingot.json`
among the assets), with the Windows archive, its SHA-256, and `checkver` and `autoupdate`
entries that follow GitHub releases. Like the Homebrew tap, the bucket is set up with the
move to the public organization (ING-18); this guide will then give its `scoop bucket add` line. How the bucket is fed: [RELEASING.md](../RELEASING.md#scoop-bucket).

## The Gradle plugin

A settings plugin, `br.com.febasi.ingot`, next to `ingot.toml`:

```kotlin
// settings.gradle.kts
plugins { id("br.com.febasi.ingot") version "0.11.1" }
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
    <version>0.11.1</version>
  </extension>
</extensions>
```

It is on Maven Central from v0.9.0, so Maven finds it with no extra repository. An unreleased
change can be installed into your local Maven repository from a checkout
([CONTRIBUTING.md](../CONTRIBUTING.md#using-a-local-build)). Maven runs on JDK 25. Setup and
options: [Maven extension](maven-extension.md).

## Check the setup

`ingot doctor` checks the machine and the project in the current directory, and prints a fix
for each problem. It is read-only and offline: it never writes a file or installs anything,
and the only process it starts is `git --version`.

```console
$ ingot doctor
ok    git        git 2.50.1 at /usr/bin/git (not macOS)
fail  jdk        Maven runs on JDK 21 at /usr/lib/jvm/java-21 (JAVA_HOME); 25 or newer is needed
                 fix: set JAVA_HOME to a JDK 25 or newer; `mvn --version` shows the Java Maven uses (docs/maven-extension.md#requirements)
ok    maven      Maven 3.9.11 (.mvn/wrapper/maven-wrapper.properties)
ok    home       INGOT_HOME /home/dev/.ingot, writable, ext4
ok    link       the store places files by hardlink (INGOT_STORE_LINK=auto)
ok    space      41.2 GiB free on the volume of INGOT_HOME
ok    project    ingot.toml: package billing
warn  lock       ingot.lock is out of date with ingot.toml
                 fix: run `ingot lock`, or the build, and commit ingot.lock; a build with --locked fails until then
doctor: 6 ok, 1 warning, 1 failure
```

| Check | What it looks at |
| :-- | :-- |
| `git` | `git --version` is 2.30 or newer, and which git runs: the one on `PATH`, the one behind the macOS shim, or `INGOT_GIT` ([security](security.md#the-git-binary)) |
| `jdk` | A JDK 25 for the build the project uses: the Gradle daemon criteria (`gradle/gradle-daemon-jvm.properties`) or `JAVA_HOME`, the JDK Maven runs on, or `javac` for standalone builds. The release is read from the JDK's `release` file |
| `gradle`, `maven` | The version in the wrapper's `distributionUrl` (Gradle 9.0, Maven 3.9 or newer); without a wrapper it is a warning, since the version is not known without running the build |
| `home`, `link`, `space` | `INGOT_HOME` can be written, is not on a FAT or exFAT volume on macOS, how the store places files (`INGOT_STORE_LINK`), and the free space |
| `long-paths` | Windows only: whether long paths are enabled cannot be read without starting a process, so it is reported as unknown with the `reg query` that tells |
| `project`, `lock` | `ingot.toml` parses, and `ingot.lock` is up to date with it (the check the fast path makes) |
| `trust` | With a [trust policy](trust.md): `ssh-keygen` or `gpg` on `PATH` for the signature kinds its signers use |

Each line is `ok`, `warn` or `fail`; the command exits with 1 when any check fails. `--json`
prints the same as `ingot.doctor/1` for tools
([`schemas/ingot.doctor-1.schema.json`](../schemas/ingot.doctor-1.schema.json)). `--online` adds
one `git ls-remote` per distinct host of the manifests, with the git credentials you already
use, to show that they reach every host; it prints the host, never the URL, and removes user
information from git's messages. git runs without a terminal prompt, and SSH in batch mode
unless you set an SSH command yourself (`GIT_SSH_COMMAND`, `GIT_SSH` or `core.sshCommand`,
which are left as they are). A host that has not answered after 15 seconds is a warning, and
git is stopped with every process it started (on Windows, not the processes that Git for Windows'
`ssh` starts in turn, such as a `ProxyCommand`: see [trust](trust.md)).

## Checking what you install

- **Binaries**: every archive is listed in the release's `SHA256SUMS`; the install scripts
  and the steps by hand check it, and the Homebrew formula and the Scoop manifest carry the same
  checksums. A checksum downloaded next to the archive only shows that the transfer worked; the
  [build provenance attestation](#build-provenance) shows where the archive was built.
- **JVM artifacts**: the Gradle plugin and the Maven extension are signed with the Febasi
  Releases key `EA88 6FC9 A2E9 4030 F43B 22E0 B7F2 5797 003F 852C`, in [KEYS](../KEYS).
  How to check a signature: [RELEASING.md](../RELEASING.md#verifying-artifacts).

### Build provenance

Releases after v0.12.0 carry a build provenance attestation (ING-105) for every
`ingot-<version>-<os>-<arch>` archive and for `SHA256SUMS`: a
[SLSA provenance](https://slsa.dev/spec/v1.0/provenance) statement signed through Sigstore by
the release workflow (its `attest` job, before the GitHub Release is published, so a release
never lacks them) and stored with GitHub's attestations API. v0.12.0 and earlier have none. Check an archive with the
[GitHub CLI](https://cli.github.com), recent enough to have `--signer-workflow` and
`--source-ref`, and authenticated:

```console
$ gh attestation verify ingot-1.0.0-macos-arm64.tar.gz --repo romulofebasi/ingot \
    --signer-workflow romulofebasi/ingot/.github/workflows/release.yml \
    --source-ref refs/tags/v1.0.0 --deny-self-hosted-runners
```

`--repo` alone accepts any workflow of the repository; `--signer-workflow` requires the one
that builds releases, and `--source-ref` the release's tag. The command exits non-zero when no
attestation matches the file's SHA-256, so a changed archive fails. The same works for
`SHA256SUMS`, and for a `.zip` on Windows.

The install scripts verify it when you ask: `INGOT_VERIFY_ATTESTATION=1` runs the same
`gh attestation verify` after the checksum, and the install fails when `gh` is missing or the
verification fails. `0` or unset leaves them as before, and any other value is an error. The
identity checked is always `romulofebasi/ingot` and its `release.yml`: with
`INGOT_VERIFY_ATTESTATION=1` the scripts refuse another `INGOT_REPO`, since a fork's release
workflow can attest its own archives.

```console
$ curl -fsSL https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.sh | INGOT_VERIFY_ATTESTATION=1 sh
```

```powershell
PS> $env:INGOT_VERIFY_ATTESTATION = '1'; irm https://raw.githubusercontent.com/romulofebasi/ingot/main/scripts/install.ps1 | iex
```

The attestation is looked up by the archive's digest, so it also covers an archive from the
`INGOT_BASE_URL` mirror of `install.ps1`. The workflows `ingot init --library` writes run the
same check on the Ingot they install, once they pin a release that has an attestation
([publishing a library](release.md#publishing-a-library)).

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

On Windows the native build also needs Visual Studio or its Build Tools with the C++ workload,
and `nativeSmokeTest` runs `scripts/native-smoke.ps1` with PowerShell 7.

The full development setup, tests and conventions are in [CONTRIBUTING.md](../CONTRIBUTING.md).
