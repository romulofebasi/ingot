# ADR 0020: Annotation processors: declared by packages, allowed by the consumer, pinned in the lock

## Status

Accepted

## Date

2026-11-30

## Context

A package compiles with `-proc:none` in binary mode and with an empty processor path in source
mode ([Gradle plugin](../gradle-plugin.md#binary-mode)), so a library that uses Lombok, MapStruct,
AutoValue, Immutables or Dagger cannot be an Ingot package. An annotation processor is a jar that
`javac` loads and runs while it compiles: third-party code with the user's permissions, in the
Gradle daemon, the Maven JVM or the `ingot` process. [ADR-0014](./0014-toml-manifests.md) keeps
manifests declarative so that resolution never runs third-party code, and
[docs/security.md](../security.md) promises that a dependency never adds build-time code unless the
consumer enables it per package.

Three forces shape the design:

- **Consent.** Adding a dependency, or updating one, must never silently add code that runs on
  the consumer's machine at build time. The consumer is the root manifest; a package cannot
  consent for its own consumers.
- **Integrity.** A processor is a published artifact. Like a git tag
  ([ADR-0004](./0004-lockfile-as-integrity-record.md)) and like a Maven artifact of standalone mode
  ([ADR-0018](./0018-maven-artifacts-in-standalone-mode.md) rule 6), the bytes that run must be
  the bytes that were locked, or the build must fail.
- **Bridges.** In bridge mode Gradle and Maven resolve every `maven:` coordinate with their own
  repositories, mirrors and credentials ([ADR-0001](./0001-dependency-layer-bridge-first.md),
  [ADR-0009](./0009-usage-modes.md) rule 3); neither loads `ingot-maven-resolver`. Maven core
  exports `org.eclipse.aether` to extensions, so the extension cannot load Maven Resolver 2 next to
  the Maven 3.9 one, and the Gradle plugin would put it on the settings class path that every
  plugin of the build shares.

## Decision

### Syntax: the package declares

1. A package lists the processors its sources need under `[build]`, with optional processor
   options:

   ```toml
   [build]
   annotation-processors = ["maven:org.projectlombok:lombok:1.18.36"]
   processor-options = { "mapstruct.defaultComponentModel" = "spring" }
   ```

   - An entry is `maven:group:artifact:version` with an exact version: no range, snapshot,
     `LATEST` or `RELEASE`, in every mode, because the lock pins it. One entry per
     `group:artifact`. The order is kept: it is the order of the processor path.
   - The processor path is the declared processors and their own runtime dependencies, resolved
     as a separate graph per package. It is never mediated with any class path: Dagger's Guava is
     not the application's Guava.
   - `processor-options` become `-Akey=value`, one argument each. A key is one or more Java
     identifiers separated by dots, as `javac` requires; a value is a string without line breaks
     or control characters. Nothing else reaches `javac`: no `-processor`, no `-Xplugin`, no other
     flag. A processor that needs other configuration reads it from the package's sources (for
     example `lombok.config`), which the content hash already covers.
   - The annotations a package uses are an ordinary dependency, usually compile-only
     ([ADR-0017](./0017-dependency-kinds.md)):
     `"maven:org.projectlombok:lombok" = { version = "1.18.36", kind = "compile-only" }`. The
     processor path is only for `javac`; it reaches no class path.
   - Git packages as processors are left out. A processor built from source needs its own build
     before the package, with a class path that is not the build list (the reason above), and
     its own processors in turn. An entry without `maven:` is an error that says so; adding git
     processors later is additive.
2. With processors, the recipe runs `javac -proc:full` with the processor path set explicitly,
   so a processor that happens to be on the compile class path never runs. Without processors
   nothing changes: binary mode keeps `-proc:none`, source projects keep an empty processor path.
3. `[build]` of the root manifest applies when the root is consumed as a package and in
   standalone mode. In bridge mode the root and the workspace members are the user's own
   projects, whose processors the user configures in `build.gradle.kts` or `pom.xml`, as for
   their dependencies and kinds.

### Consent: the consumer allows

4. The root manifest lists, per package, the processors that package may run:

   ```toml
   [allow-processors]
   "github.com/acme/money-java" = ["maven:org.projectlombok:lombok"]
   ```

   - The key is a package path of the build list, the value the `maven:group:artifact` of each
     declared processor it may run, without a version. There is no wildcard, for packages or for
     processors.
   - Only the root manifest's table counts. A package's `[allow-processors]` is ignored, so no
     dependency can consent for its consumers, and the root decides for the whole build list,
     transitive packages included.
   - The root and the workspace members need no consent: they are the user's code.
5. Granularity. Per package alone would let an update of an allowed package add a new
   processor without any edit by the consumer; per version would require an edit for every patch
   release of Lombok while the lock already shows it. Per package and per processor artifact
   makes every new processor an edit of the root manifest, and every new version or new
   transitive jar a change of `[[processor]]` entries in the lock diff (rule 8), which a
   `locked` build refuses until it is committed.
6. A package of the build list that declares a processor the root does not allow fails the
   build before anything is compiled, with one error that names every such package, its version
   and its processors, says that processors run code at build time, and prints the
   `[allow-processors]` lines that would allow them. The check runs where a build would run them:
   the Gradle plugin's value source, the Maven extension at session start and, in standalone
   mode, right after the lock, before anything is resolved from Maven or compiled. Locking, fetching, the model and the language server never run or
   download a processor; the language server reports the same problem as a diagnostic.

### The lock

7. `ingot.lock` gains an additive section, with no `lock-version` bump: one `[[processor]]` entry
   per jar of each package's processor path.

   ```toml
   [[processor]]
   package = "github.com/acme/money-java"
   artifact = "org.projectlombok:lombok"
   version = "1.18.36"
   hash = "sha256:..."
   ```

   `artifact` has ADR-0018's format (`group:artifact`, then `:extension[:classifier]` for other
   than a plain jar). Entries are sorted by package, artifact and version. Each package with
   entries also has one `[[processor-path]]` record: the processors (`group:artifact:version`, in
   order) its path was resolved for, and the SHA-256 of the package, those processors and its
   entries, as `inputs` covers `[[package]]` and `maven-inputs` covers `[[maven]]`:

   ```toml
   [[processor-path]]
   package = "github.com/acme/money-java"
   processors = ["org.projectlombok:lombok:1.18.36"]
   digest = "sha256:..."
   ```

   The section is part of neither the `inputs` digest nor the package digest of bundles,
   `ingot lock` keeps it when it rewrites the git entries and drops the entries and records of
   packages that left the build list or no longer declare processors (the others stay as they
   are, so a hand edit still fails its digest), and Ingot 0.6 and earlier ignore it.
8. Verification, in the core (JDK only): before a package's processors run, the integration
   hands the core the package and its resolved processor path, each jar with its artifact,
   version and file. The core hashes every file with SHA-256 and then:
   - a jar whose artifact and version have an entry, for this package or another one, with
     another hash is refused, always, whatever `locked` says: a released processor was replaced,
     or the cache was tampered with. Accepting it means deleting the entries by hand, as for a
     moved tag;
   - a jar without an entry is recorded, or with `locked` fails ("not locked");
   - an entry of the package that the path no longer has is removed, or with `locked` fails;
   - a record that does not name exactly the declared processors, or whose digest does not
     match the path, is rewritten, or with `locked` fails.

   The lock answers for a processor path without resolving it (standalone mode's fast path) only
   when the package's record names exactly the processors the manifest declares now, its digest
   matches the entries, and every declared processor is an entry. A lock-only edit (an entry
   added, swapped or removed, for a package or for the root) therefore never puts a jar on a
   processor path: the path is resolved again from the declared processors, and a `locked`
   build fails on the difference. The digest is not a signature: an editor who recomputes it is
   caught by review of the lock diff, as for `inputs` and `maven-inputs`. Consent to a processor
   covers its whole processor path, its own dependencies included, and javac runs every
   processor any jar of that path declares in `META-INF/services`.

   The update is written atomically under an operating system lock, because Gradle verifies
   several packages in parallel. The first resolution of a processor trusts the repository that
   served it, as the first `ingot lock` trusts a git host and ADR-0018 trusts a repository on a
   cold resolution.
9. `[[maven]]` is not reused: it is one graph with one version per artifact, mediated with the
   class paths, scoped, written only by `ingot-maven-resolver` and covered by its
   `maven-inputs` digest. A processor path is a separate graph per package, and in bridge mode
   it comes from the host tool. The new section keeps `[[maven]]`'s fields and its rule that a
   locked version with other bytes is an error, never an update.

### Who obtains the jars

10. Bridges take the processor path from the host tool's own resolution of the declared
    coordinates, as every `maven:` dependency in bridge mode, and the core verifies it (rule 8)
    before any processor runs. Ingot never resolves a Maven graph in a bridge:
    - **Gradle**: the package's project gets the declared coordinates as `annotationProcessor`
      dependencies and the options as compiler arguments. Its `ingotProcessors` task hands the
      resolved `annotationProcessor` artifacts to the core; `compileJava` and `ingotCompile`
      depend on it. The task reads the configuration through providers and keeps no state, so the
      configuration cache stores it and it runs on every build (ING-28, ING-32).
    - **Maven**: the extension resolves the declared coordinates with Maven's repository system
      and the top-level project's repositories after the projects are read, hands the files to
      the core, and the synthesized POM lists the coordinates in the `maven-compiler-plugin`'s
      `annotationProcessorPaths` and the options in `compilerArgs`. The compiler plugin resolves
      the same coordinates from the same repositories into the same local repository. Every
      package module pins `maven-compiler-plugin` 3.13.0, and a module without processors sets
      `<proc>none</proc>`, so no processor on its class path runs whatever the plugin's or
      javac's defaults, or a `maven.compiler.proc` property, say.
    - **Standalone (ING-16)**: `ingot-maven-resolver` resolves each package's processor path as
      its own graph (the declared processors as direct dependencies, runtime scope, Maven 3
      semantics), from the root's `[maven-repositories]` with their pinned groups, into
      `$INGOT_HOME/maven/repository`; the core verifies it with the same call; a git package is
      compiled with the binary-mode recipe and key below. The root and the members compile with
      their own `[build]`, without consent; the root's entries use the package key `.`. When the
      lock answers for a path (rule 8) and every file is present with its hash, no repository is
      contacted.

    The cost: the entries record the host's mediation. A processor with dependencies (Dagger)
    can resolve to other transitive versions in Gradle and in Maven, so a project built by both
    keeps the entries of the last one, and a `locked` build in the other fails until it is
    committed. Single-jar processors (Lombok, MapStruct, AutoValue, Immutables) resolve the same
    everywhere.

### Compile key and outputs (ING-32)

11. The output key gains one `processor group:artifact:version` line per declared processor, in
    order, one `processor-option key=value` line per option, sorted, and one
    `processor-jar <artifact>:<version> sha256:<hex>` line per jar of the processor path as the
    lock pins it, when the lock answers for that path (rule 8). They are absent without
    processors, so every existing key is unchanged. Two projects on one machine whose processor
    jars differ (a mirror, Gradle against Maven mediation, an accepted replaced release) never
    share an output. While the path is not pinned the key cannot name its bytes, so the output is
    compiled but never stored; an output is stored only when the files of the verified
    processor path have exactly the hashes its key names. A package with processors, and every
    package that compiles against it, needs the host to resolve the processor path, so in
    Gradle's binary mode it is built as a project and stored by `ingotCompile`, like a package
    with Maven artifacts: the first build pins the path, the second stores the output, the third
    consumes it.
12. Generated sources are compiled with the package and included in its sources jar under their
    package path: types that processors generate (`AutoValue_Money`, `ImmutableMoney`,
    `MoneyMapperImpl`) are part of what consumers call and what IDEs open. Files a processor
    writes as class output (`META-INF/services/...`) go into the jar. Everything is kept in
    memory and written with sorted entries and a fixed time, so a deterministic processor gives
    byte-identical jars. Nothing is written into the read-only source tree.

### Integrations

13. `schemas/ingot.toml.schema.json` describes `[build]` and `[allow-processors]`. The language
    server completes the keys of `[build]` and the `[allow-processors]` line of each package of
    the cached build list that declares processors, and reports `processors-not-allowed` on the
    dependency (or on `[dependencies]` for a transitive package) from the cache alone.
14. Compatibility: Ingot 0.6 and earlier reject `[build]` and `[allow-processors]` as unknown
    keys, so a package that declares processors needs consumers on Ingot 0.7 or newer, and its
    release notes should say so.

## Consequences

### Positive

- Libraries that use Lombok, MapStruct, AutoValue, Immutables or Dagger can be Ingot packages,
  in Gradle binary and source mode, in Maven, and in standalone mode.
- Nothing runs at build time without an edit of the root manifest that names the package and
  the processor, and every byte that runs is pinned in the lock and visible in its diff.
- Bridges keep resolving with the user's repositories, mirrors and credentials, and do not load
  Maven Resolver.

### Negative

- Processors run unsandboxed in the build JVM with the user's permissions. Consent is trust, as
  for any build plugin.
- In bridge mode a build without `ingot.locked`, not only `ingot lock`, records `[[processor]]`
  entries on first use, because only the host tool resolves the processor path. CI must build
  locked, so the only processor bytes it runs are the ones a reviewed lock pins.
- Gradle's binary mode builds a package with processors as a project in its first two builds
  (one pins the path, one stores the output), as for packages with Maven artifacts.
- Bridges verify jars in the host tool's caches (`~/.gradle`, `~/.m2`) and the compiler then
  loads them again: a process of the same user that writes those caches between the two can
  swap a jar. Ingot does not defend against code that already runs as the user.
- An IDE that builds with its own compiler (IntelliJ without "Build and run using Gradle") can
  run a package project's `annotationProcessor` path without `ingotProcessors`: delegate builds
  to Gradle.

### Risks

- A consumer allows a processor without reading what it does. Mitigation: the error and the
  documentation say that processors run code at build time; consent is per processor, and a new
  processor needs a new edit.
- A first resolution serves a malicious processor (dependency confusion, compromised
  repository). Mitigation: as for Maven artifacts, the lock makes every later change loud;
  standalone mode pins groups to repositories; release signatures are planned for v1.0.0.
- A processor writes outside the compiler's file manager (`java.io`), which breaks
  reproducibility or writes into the source tree. Mitigation: the tree is read-only; such a
  processor is a defect of that processor, outside what Ingot can control.

## Alternatives Considered

- Hashes in the package manifest, written by the package author: the author vouches for the
  bytes and no build writes the lock, but every author must compute hashes for every transitive
  jar, and a consumer still needs its own record. Rejected for now; the lock keeps the record.
- Consent per package (`allow-processors = ["github.com/acme/money-java"]`): an update of the
  package could add a processor silently. Per processor with version: an edit per patch release.
- A wildcard (`"*"`): any new dependency could run code at build time, which is what consent
  exists to prevent.
- Allowing the root's direct dependencies implicitly: a transitive update still adds code, and
  being direct is not consent.
- `ingot-maven-resolver` in the bridges: Maven's exported `org.eclipse.aether` packages conflict
  with Maven Resolver 2 in the extension, the Gradle settings class path is shared with every
  plugin, and bridges would ignore the user's repository configuration for one kind of artifact.
- Reusing `[[maven]]`: see rule 9.
- Running processors in a separate, sandboxed JVM: Java has no sandbox since the Security
  Manager was removed, and a process boundary alone does not restrict file or network access.
- Git packages as processors: see rule 1.
- Code generation beyond annotation processors (protobuf, OpenAPI): out of scope; the host
  build's plugins remain the place for them.

## References

- Tracking: [ING-43](https://github.com/romulofebasi/ingot/issues/75), [ING-16](https://github.com/romulofebasi/ingot/issues/16)
- [ADR-0012](./0012-global-content-addressed-store.md) (ING-32 amendment), [ADR-0014](./0014-toml-manifests.md),
  [ADR-0017](./0017-dependency-kinds.md), [ADR-0018](./0018-maven-artifacts-in-standalone-mode.md),
  [ADR-0004](./0004-lockfile-as-integrity-record.md), [ADR-0001](./0001-dependency-layer-bridge-first.md)
- [Manifest reference](../manifest.md#annotation-processors), [lockfile](../lockfile.md#annotation-processors),
  [security](../security.md#annotation-processors)
