# Maven core extension

The `ingot-maven-extension` core extension is the Maven bridge of
[ADR-0001](adr/0001-dependency-layer-bridge-first.md), in the source mode of
[ADR-0009](adr/0009-usage-modes.md). It reads `ingot.toml` next to the `.mvn` directory,
locks and fetches through `ingot-core`, and adds every git package of the build list to the
reactor as a module whose sources are the read-only tree in the Ingot cache. Maven compiles
the packages with its own plugins, in the same build as your project, and a workspace
reader serves them to dependency resolution.

## Requirements

- Maven 3.9 or newer. The extension compiles against the Maven 3.9 API; the functional tests run on Maven 3.9.16, 3.10.2 and 4.0.0-rc-5.
- Maven runs on JDK 25 or newer, because the extension and the core target Java 25
  ([ADR-0007](adr/0007-own-build-toolchain-and-namespace.md)). Point `JAVA_HOME` at it;
  `mvn --version` shows the Java version Maven uses.
- git 2.30 or newer on the `PATH`, with your usual credentials (see
  [architecture.md](architecture.md#credentials)). No `settings.xml` token is needed to read
  a private git package.

## Getting the extension

The release pipeline publishes the extension to Maven Central, from v0.9.0 (an unreleased change
can be used from a [local build](../CONTRIBUTING.md#using-a-local-build)). Register it in `.mvn/extensions.xml`
at the root of your project, next to `ingot.toml`:

```xml
<extensions>
  <extension>
    <groupId>br.com.febasi.ingot</groupId>
    <artifactId>ingot-maven-extension</artifactId>
    <version>0.9.1</version>
  </extension>
</extensions>
```

The jar carries `ingot-core` inside it and has no dependencies, so this one artifact is all
Maven needs, from Central or a mirror of it in `settings.xml`. Every artifact is signed with
the Febasi Releases key in [KEYS](../KEYS); [RELEASING.md](../RELEASING.md#verifying-artifacts)
shows how to check it. To use an unreleased extension from a checkout of this repository, see
[CONTRIBUTING.md](../CONTRIBUTING.md#using-a-local-build).

Maven loads core extensions before it reads any POM, so the extension resolves the
packages first and every module of the build can use them.

## Using packages

```toml
# ingot.toml, next to .mvn
[package]
name = "billing"

[dependencies]
"github.com/acme/money-java" = "1.4.0"
```

```xml
<!-- pom.xml of any module of the build -->
<dependency>
  <groupId>github.com.acme</groupId>
  <artifactId>money-java</artifactId>
  <version>1.4.2</version>
</dependency>
```

Every package of the build list can be used this way, including transitive ones.

### Module coordinates

Each package is a module with the same coordinate as in the
[Gradle plugin](gradle-plugin.md#module-coordinates): the last path segment is the
`artifactId` and the rest, with `/` replaced by `.`, is the `groupId`.
`github.com/acme/money-java` is `github.com.acme:money-java`, and a package in a repository
subdirectory, `github.com/acme/mono/lib`, is `github.com.acme.mono:lib`. The module's
`version` is the version minimum version selection picked, as recorded in `ingot.lock` (`rev`
for a root `rev` requirement).

Maven requires a version on every dependency, but the version you write does not choose
anything: `ingot.toml` and the lock do. A dependency on a package coordinate with any
version is pointed at the selected module, so the reactor builds the package first, also in
a parallel build (`-T`). Write the locked version anyway: an IDE that reads the POM without
running the extension matches modules by exact version.

A dependency on the coordinate that is not written by you, for example in the POM of a
published artifact, also lands on the module: the workspace reader answers any other
version of the coordinate with a relocation POM to the selected one.

### Maven dependencies of packages

A package's `maven:` dependencies are written into its module POM unchanged, in the
`compile` scope unless their [kind](#dependency-kinds) says otherwise, so its consumers get
them transitively. Maven resolves them with its own
repositories, mirrors and version rules. A package module uses the repositories of the
top-level project of the build, which include those of `settings.xml`, so declare
repositories where you already do.

The `maven:` entries of the root `ingot.toml` are recorded in the lock and the model but are
not added to any POM: the root is your own build, so declare its Maven dependencies in
`pom.xml` as usual.

### Dependency kinds

The [kinds](manifest.md#dependency-kinds) a package gives its dependencies, package paths and
`maven:` coordinates alike, become scopes in its module POM
([ADR-0017](adr/0017-dependency-kinds.md)):

| Kind in the package's `ingot.toml` | Module POM |
| :-- | :-- |
| `compile` (default) | no `<scope>` (Maven's `compile`) |
| `compile-only` | `<scope>provided</scope>` |
| `runtime-only` | `<scope>runtime</scope>` |
| `optional = true` | no `<scope>`, `<optional>true</optional>` |

The package's module compiles against its compile-only and optional dependencies, which are
modules of the reactor or artifacts from your repositories like any other, and Maven applies
its own rules to its consumers: `provided` and optional dependencies are not inherited, and
`runtime` ones are on a consumer's runtime class path only. To use an optional integration,
declare the same dependency in your POM. Where Maven's nearest-wins mediation meets one
artifact through two paths, its scope comes from the nearer one, as for any POM.

The kinds of the root `ingot.toml` change nothing in your POMs: you choose the scope of each
dependency, as before.

### Annotation processors

A package that declares annotation processors under `[build]` runs them only when your
`ingot.toml` allows them under `[allow-processors]`
([manifest](manifest.md#annotation-processors), [ADR-0020](adr/0020-annotation-processors.md)).
Otherwise the build fails when the session starts, before any module is built, and the error
prints the lines to add.

- The package's module POM configures `maven-compiler-plugin` 3.13.0 with the declared
  coordinates as `annotationProcessorPaths`, which makes them the only processors that run, and
  the options as `-Akey=value` in `compilerArgs`. A module of a package without processors pins
  the same plugin with `<proc>none</proc>`, so no processor on its class path runs, whatever
  the plugin's or javac's defaults, or `-Dmaven.compiler.proc`, say.
- After the projects are read, the extension resolves the same coordinates with Maven's
  repository system and the repositories of your top-level POM, and hands the jars to the core:
  a jar whose SHA-256 differs from its `[[processor]]` entry in `ingot.lock` fails the build
  before anything is compiled; a new jar is recorded, or with `-Dingot.locked=true` fails
  ([lockfile](lockfile.md#annotation-processors)). The compiler plugin then resolves the same
  artifacts from the same local repository.
- IDEs that import the POMs under `.ingot/maven` see the processor configuration too.

### Forks: `provides`

A package that lists a Maven coordinate in `provides` (see
[manifest.md](manifest.md#package)) replaces that artifact in the whole build:

```toml
# ingot.toml of github.com/acme/money-fork
[package]
name     = "money-fork"
provides = ["maven:com.acme:money"]
```

- A dependency on `com.acme:money`, with any version, in a POM of the reactor is pointed at
  the module of `money-fork`.
- A package that lists `maven:com.acme:money` depends on the module of `money-fork` instead.
- A published artifact whose POM depends on `com.acme:money` gets the fork as well: the
  workspace reader answers `com.acme:money` with a relocation POM to the fork.

The class path then holds the fork and never the published `com.acme:money` jar, so the two
copies of the same classes cannot clash.

The build fails, naming the packages involved, when:

- two packages of the build list provide the same coordinate;
- a package provides a coordinate it also lists in its own `[dependencies]`;
- a package provides the module coordinate of another package of the build list.

## Workspaces

When `ingot.toml` next to `.mvn` has a [`[workspace]`](manifest.md#workspace), its members are
your own modules: list each member directory as a `<module>` of the build, with the POM you
choose. A dependency on a member's coordinate (`github.com.acme.mono:lib` for the member
`lib` of `github.com/acme/mono`), with any version, is pointed at the module of the build in
that member's directory, so a member requires another one the way consumers of the published
packages do. A dependency on a member that no module of the build holds fails with the
directory to add. One `ingot.lock` at the root holds what the root and every member require
from git.

## Layout

For a build list with
 `github.com/acme/money-java` and `github.com/acme/decimal-java`:

| Path under the root | What it is |
| :-- | :-- |
| `.ingot/maven/pom.xml` | Aggregator `ingot:ingot-packages:0` that lists every package module |
| `.ingot/maven/money-java/pom.xml` | Module `github.com.acme:money-java` |
| `.ingot/maven/money-java/target/` | Its build directory: classes and `money-java-1.4.2.jar` |
| `.ingot/maven/decimal-java/pom.xml` | Module `github.com.acme:decimal-java` |
| `.ingot/maven/.relocations/` | Relocation POMs written on demand for other versions and provided artifacts |

- The extension writes these POMs on every build, before Maven reads any POM. Do not edit
  them. Add `.ingot/` to your `.gitignore`: everything under it is generated.
- A module's sources are the cached tree: `sourceDirectory` is
  `~/.ingot/src/<path>@<version>-<commit>/src/main/java` and its resources are
  `src/main/resources` there. Nothing is ever written to the cache; outputs go to
  `.ingot/maven/<name>/target`. The build directory is outside your project's `target`, so
  `mvn clean` of the root project cannot delete a package while the build uses it; each
  package module cleans its own `target`, with `maven-clean-plugin` 3.5.0 and `force`: on
  Windows the resources copied from the read-only tree keep their read-only mark, which older
  clean plugins cannot delete ([store](store.md#the-read-only-mark-on-windows), ING-89). Maven
  3.9 and 4.0 ship an older default, so the first build downloads this plugin; an offline build
  (`-o`) needs it in the local repository first, for example from one online `mvn clean`.
- The module directory is the package `name`. When two packages share a name, both use a
  name derived from the full path, such as `github-com-a-util`.
- The package's tests are not compiled: they need its dev-dependencies, which consumers
  never inherit. `maven.compiler.release` is the package's `java` key (default 25).
- Dependencies between packages come from the resolution graph, in the `compile` scope.
- A build file a package ships (`pom.xml`, `build.gradle.kts`) is never read. The module
  POM is written by the extension and only its source roots point into the cache, so a
  dependency cannot run code at build time, except annotation processors the root manifest
  allows ([architecture.md, Integrity](architecture.md#integrity)).
- Package modules are never installed or deployed (`maven.install.skip` and
  `maven.deploy.skip`): `mvn deploy` publishes your artifacts, not copies of someone else's
  library under its git path. A library you deploy with Maven that depends on a git package
  therefore names a coordinate that only an Ingot build can resolve.
- `INGOT_HOME` selects the cache (default `~/.ingot`). `-Dingot.home=<dir>` overrides it for
  one build.
- `INGOT_JOBS` bounds the concurrent git operations per host (default 8), as for the CLI
  ([parallel resolution](architecture.md#parallel-resolution)). The build list never
  depends on it.

The package modules are always part of the build, also when you select projects with `-pl`,
because the selected projects need them.

## The lock and CI

On every build the extension resolves `ingot.toml` with the core, verifies `ingot.lock`
(moved tags and content hashes, see [lockfile.md](lockfile.md)) and materializes the
sources. Locally it writes `ingot.lock` when the resolution changed, like `ingot lock`, and
logs `ingot: wrote .../ingot.lock`.

In CI, never let a build change the lock. Pass `ingot.locked`, the equivalent of
`--locked`:

```console
$ mvn verify -Dingot.locked=true
```

The build then fails when there is no `ingot.lock` or when it is out of date, and names the
difference. To make it the default on a CI machine, set `MAVEN_ARGS=-Dingot.locked=true` in
that machine's environment. Do not put it in the project's `.mvn/maven.config`, or local
builds can no longer update the lock.

When the project opts in (`transport = "vendor"` or `transport = "import"` under
`[package]`) and has a vendored tree (`ingot vendor`, see [vendor.md](vendor.md)) or an
imported bundle (`ingot fetch --import`, see [trusted-export.md](trusted-export.md)), the
module POMs point at `vendor/ingot/<package>@<version>` or
`.ingot/import/<package>@<version>` instead of the cache. The extension
verifies every vendored file on each build, and a locked build from a vendored tree needs
neither the git hosts nor `INGOT_HOME`. The same holds for an imported bundle.

When `ingot.toml` is unchanged and every locked commit is cached, the build takes the
[lock fast path](lockfile.md#the-fast-path): no `git ls-remote`, no fetch, and every tree
answered by its [verification record](lockfile.md#verify-once) without reading its files.
It reads no tags, so a moved tag cannot change what is built, and it is reported by the
next build that asks the hosts. After an edit of `ingot.toml`, the packages the lock still
settles are answered from the cache as well, and only the packages the edit touches are read
from their hosts ([settled packages](lockfile.md#settled-packages)). Force a read of every
host with `-Dingot.refresh=true`, the equivalent of
`ingot lock --refresh`. Pass `-Dingot.verify=true`, the equivalent of `--verify`, to hash
every cached tree again instead of trusting its record: a file edited in the cache then
fails the build with "do not match commit".

Recommended in CI:

```console
$ mvn verify -Dingot.locked=true -Dingot.verify=true
```

When CI restores `INGOT_HOME` from a cache, also run a build with `-Dingot.refresh=true` on
a schedule, so a moved tag is reported even though the fast path never asks the hosts.

## IDEs

There are two ways for an IDE to see the packages as modules.

1. **Through the extension.** IntelliJ IDEA and Eclipse m2e can load core extensions from
   `.mvn/extensions.xml` during import. Whether the modules the extension adds appear in
   the IDE depends on how the IDE runs Maven; check it with the steps below.
2. **Through the aggregator.** List the aggregator the extension writes as a module of your
   root POM (which then has `pom` packaging):

   ```xml
   <modules>
     <module>.ingot/maven</module>
     <module>app</module>
   </modules>
   ```

   The packages are then ordinary modules of your POM tree, and every IDE that imports
   Maven shows them with their cached sources, whether or not it runs extensions. The
   extension notices that the reactor already holds them and adds nothing. Run any Maven
   build once (`mvn validate`) after cloning and after changing `ingot.toml`, so the POMs
   under `.ingot/maven` exist and are current before the IDE reimports. The IDE does not
   run the extension's repository logic, so in this mode declare the repositories that
   package `maven:` dependencies need in `settings.xml`.

### Manual check: IntelliJ IDEA and Eclipse m2e import

The functional tests cover Maven on the command line; IDE import is checked by hand before
a release.

1. Create a consumer: `.mvn/extensions.xml` (see Getting the extension), an `ingot.toml`
   with at least one package that has a transitive dependency, a `pom.xml` that depends on
   the package coordinate with the locked version, and a `Main` class that calls the
   package. Run `mvn package` once.
2. IntelliJ IDEA: File, Open, select the consumer's `pom.xml`, Open as Project. Check
   Settings, Build, Execution, Deployment, Build Tools, Maven, Runner: the JRE is 25 or
   newer. In the Maven tool window, check whether `example.com/...` modules appear next to
   the consumer. If not, switch to the aggregator (step 2 of IDEs) and reload.
3. Project tool window: each package is a module whose source root is the `src/main/java`
   directory under `~/.ingot/src/`.
4. In `Main`, Go to Declaration on a package class lands in the `.java` file of that
   directory, not in a decompiled class. The editor marks the file read-only.
5. Set a breakpoint inside the package method, Debug `Main`: execution stops there.
6. Eclipse: File, Import, Maven, Existing Maven Projects, select the consumer. Repeat steps
   3 to 5 with Open Declaration and the Debug perspective.
7. Add a new package to `ingot.toml`, run `mvn validate`, reload the Maven project: the new
   module appears and `ingot.lock` gains its entry.

Record the IDE versions, which of the two ways worked, and the result in the release pull
request.

## Limits

- The workspace reader takes the `ide` slot of Maven's repository session. A tool that
  installs its own `ide` workspace reader, as an IDE embedding Maven may, replaces it; the
  aggregator route does not depend on it.
- Maven 4 is tested at a release candidate (4.0.0-rc-5). The extension uses the Maven 3 API,
  which Maven 4 keeps.
