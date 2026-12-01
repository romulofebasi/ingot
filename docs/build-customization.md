# Build customization: where each step lives

Ingot is a dependency layer, not a build tool ([ADR-0001](adr/0001-dependency-layer-bridge-first.md)).
Inside Gradle or Maven, your scopes, shading, ProGuard or R8, signing, resource filtering and code
generation stay in your build and keep working: Ingot adds packages to your class paths and adds
no task or plugin execution to your own projects. Inside a package, what can be declared is
declarative only: [dependency kinds](manifest.md#dependency-kinds) and
[annotation processors](manifest.md#annotation-processors); packages carry no build scripts and no
hooks ([ADR-0014](adr/0014-toml-manifests.md), [GOVERNANCE.md](../GOVERNANCE.md#what-ingot-will-not-do)).
[Standalone mode](standalone.md) has no plugins and no hooks by design
([ADR-0009](adr/0009-usage-modes.md) rule 2): a step it does not do runs on the jar from
`ingot package` as a separate step, or the project stays on a bridge.

## The matrix

"As usual" means your own build does it exactly as without Ingot. Cells marked "Verified" are
covered by the tests named under [Verified examples](#verified-examples); cells marked "Manual"
are documented and have a [manual check](#manual-checks).

| Need | Gradle bridge | Maven bridge | Standalone | Recommended path |
| :-- | :-- | :-- | :-- | :-- |
| Consumer scopes: compile-only or provided, runtime-only, test | As usual: `compileOnly(ingot("..."))`, `runtimeOnly`, `testImplementation`. Verified for `compileOnly` | As usual: `<scope>provided</scope>`, `runtime`, `test` on the package coordinate. Verified for `provided` | Ingot feature: `kind = "compile-only"` or `"runtime-only"` on the root's dependency, test-only in `[dev-dependencies]` ([class paths](standalone.md#class-paths)). Verified | The scope mechanism of the mode you build with |
| Exclude a transitive package | As usual: `implementation(ingot("...")) { exclude(group = "...", module = "...") }` with the package's [module coordinate](gradle-plugin.md#module-coordinates), binary and source mode. Verified | As usual: `<exclusions>` with the package's coordinate. Verified | Not supported: `ingot.toml` has no exclusion key. A Maven artifact's own POM exclusions are honored | Ask the package to declare the dependency `optional` or `compile-only` ([kinds](manifest.md#dependency-kinds)), replace it with a fork through [`provides`](manifest.md#forks-and-provides), or exclude it in a bridge |
| Dependency kinds inside a package | Ingot feature: kinds become configurations and variants ([Gradle](gradle-plugin.md#dependency-kinds)). Verified | Ingot feature: kinds become scopes of the module POM ([Maven](maven-extension.md#dependency-kinds)). Verified | Ingot feature: kinds select the class paths ([class paths](standalone.md#class-paths)). Verified | `kind` and `optional` in the package's `ingot.toml` ([ADR-0017](adr/0017-dependency-kinds.md)) |
| Annotation processors | Your code: as usual (`annotationProcessor`). A package's: Ingot feature, declared under `[build]`, run only with your `[allow-processors]` consent, jars pinned in the lock ([Gradle](gradle-plugin.md#annotation-processors)). Verified | Your code: as usual (`annotationProcessorPaths`). A package's: the same Ingot feature ([Maven](maven-extension.md#annotation-processors)). Verified | Ingot feature for the root, members and packages ([standalone](standalone.md#annotation-processors)). Verified | `[build]` and `[allow-processors]` ([ADR-0020](adr/0020-annotation-processors.md)) |
| Code generation (protobuf, OpenAPI) | Your code: as usual (the generator's plugin). Inside a package: not supported by design, a package's build script is never evaluated. Manual | Your code: as usual. Inside a package: not supported by design, a package's `pom.xml` is never read. Manual | Not supported by design: no generation step ([limits](standalone.md#limits)) | Package authors commit the generated sources, or generate with an annotation processor. Standalone projects run the generator as a separate step that writes under `src/main/java` before `ingot build`, or stay on a bridge |
| Resource filtering | Your code: as usual (`processResources { expand(...) }`). A package's `src/main/resources` is copied unchanged. Manual | Your code: as usual (`<filtering>true</filtering>`). A package's resources are copied unchanged. Manual | Not supported by design: resources are copied unchanged | Write the resource in a separate step before the build, or read the value at run time |
| Shading or fat jars | As usual (Shadow plugin or your own `Jar` task): packages are ordinary jars of `runtimeClasspath`. Fat jar verified; Shadow manual | As usual (`maven-shade-plugin`, `maven-assembly-plugin`): packages are reactor modules. Manual | Ingot feature: `ingot package --fat` merges every runtime jar into one runnable jar. Verified. Relocation is not supported by design | No relocation needed: `ingot package --fat`. Relocation: a bridge's shading plugin, or a relocation tool run on the jar as a separate step |
| ProGuard or R8, obfuscation | As usual (the ProGuard Gradle plugin or R8 on your jar). Manual | As usual (`proguard-maven-plugin`). Manual | Not supported by design: run ProGuard on the jar from `ingot package` (the thin jar with `lib/` as library jars, or `--fat`). Manual | A bridge plugin, or a separate step after `ingot package` |
| Signing jars | As usual (`signing` plugin, `jarsigner`). Manual | As usual (`maven-gpg-plugin`, `maven-jarsigner-plugin`). Manual | Not supported by design: run `jarsigner` or `gpg` on the jar from `ingot package`. `--fat` drops the signatures of the jars it merges. Manual | A bridge plugin, or a separate step after `ingot package` |
| Reproducible builds | Your jars: as usual (`isPreserveFileTimestamps = false`, `isReproducibleFileOrder = true`). Packages in binary mode: same inputs and JDK give the same bytes ([binary mode](gradle-plugin.md#binary-mode)) | Your jars: as usual (`project.build.outputTimestamp`). Package modules are built by your Maven plugins and never installed or deployed | Ingot feature, always on: sorted entries, fixed time ([layout](standalone.md#layout)). Verified | Pin the JDK; versions are pinned by `ingot.lock` in every mode |
| Publishing your own artifact | As usual (`maven-publish`). Your POM names package coordinates, which only an Ingot build resolves. Manual | As usual (`mvn deploy`). The same limit applies ([layout](maven-extension.md#layout)) | No publish command | An Ingot package is published by pushing a semver tag of a repository with `ingot.toml` ([manifest](manifest.md)). Publish to a Maven repository only artifacts whose dependencies are published there too |
| Multi-module or workspace builds | Your subprojects: as usual. A `[workspace]` makes each member a project of the build ([workspaces](gradle-plugin.md#workspaces)). Verified | Your `<modules>`: as usual. Workspace members are your modules ([workspaces](maven-extension.md#workspaces)). Verified | Ingot feature: `[workspace]` members, built in parallel ([standalone](standalone.md)). Verified | `[workspace]` in `ingot.toml` ([manifest](manifest.md#workspace)), with the build tool's own modules on a bridge |

## Verified examples

Each example runs a real build in the repository's tests and asserts on class paths, build
outcomes or program output.

### Gradle: a compile-only package, an excluded package, a fat jar

```kotlin
// build.gradle.kts
dependencies {
    compileOnly(ingot("example.com/acme/money"))              // compiled against, absent at run time
}
```

```kotlin
dependencies {
    implementation(ingot("example.com/acme/money")) {
        exclude(group = "example.com.acme", module = "decimal") // money's own dependency, a package
    }
}
```

`ingot(...)` returns a module dependency (a project dependency in source mode), so Gradle's
configuration block applies to it. A consumer's own fat jar task picks the packages up from
`runtimeClasspath` like any other jar:

```kotlin
tasks.register<Jar>("fatJar") {
    archiveClassifier = "all"
    manifest { attributes["Main-Class"] = "com.acme.app.Main" }
    from(sourceSets.main.map { it.output })
    from(configurations.runtimeClasspath.flatMap { it.elements }.map { jars -> jars.map { zipTree(it.asFile) } })
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
```

Tests: `ConsumerCustomizationTest` in `ingot-gradle-plugin`, each in binary and source mode. The
compile-only consumer compiles against `money` and `decimal` and its `runtimeClasspath` is empty;
the excluded `decimal` is on neither class path; the fat jar runs with `java -jar` from another
directory and loads both packages.

### Maven: a provided package and an excluded package

```xml
<dependency>
  <groupId>example.com.acme</groupId>
  <artifactId>money</artifactId>
  <version>1.4.0</version>
  <scope>provided</scope>
</dependency>
```

```xml
<dependency>
  <groupId>example.com.acme</groupId>
  <artifactId>money</artifactId>
  <version>1.4.0</version>
  <exclusions>
    <exclusion>
      <groupId>example.com.acme</groupId>
      <artifactId>decimal</artifactId>
    </exclusion>
  </exclusions>
</dependency>
```

Tests: `IngotMavenExtensionTest.aProvidedPackageIsCompiledAgainstAndAbsentAtRunTime` and
`anExcludedTransitivePackageIsOnNoClassPath`. The provided consumer compiles against both packages
and runs without them; with the exclusion, code that uses `decimal` fails to compile and the
program runs without it.

### Standalone: a fat jar

```console
$ ingot package --fat
$ cp build/dist/app-all.jar /somewhere/else && java -jar /somewhere/else/app-all.jar x
hello x
```

Tests: `StandaloneCommandsTest.packageFatWritesOneJarThatRunsWithJavaJarAnywhere` in `ingot-cli`,
and `StandaloneBuildTest.packageWritesARunnableThinJarWithLibAndARunnableFatJar` in
`ingot-build`. The other standalone rows: `compileOnlyIsAbsentAtRunTimeAndRuntimeOnlyIsAbsentAtCompileTime`,
`buildCompilesAgainstGitPackagesAndMavenArtifactsIntoAReproducibleJar` and
`aWorkspaceBuildsEveryMemberAfterTheMembersItRequires` in `StandaloneBuildTest`, and
`StandaloneProcessorsTest`.

### Kinds, processors and workspaces in the bridges

`DependencyKindsTest`, `AnnotationProcessorsBuildTest` and `SubdirectoryAndWorkspaceTest` in
`ingot-gradle-plugin`; `IngotMavenExtensionTest.kindsBecomeScopesSoTheConsumerRunsOnlyWithWhatLibExports`,
`workspaceMembersAreTheBuildsOwnModules` and `AnnotationProcessorsMavenTest` in
`ingot-maven-extension`.

## Manual checks

These rows need third-party plugins that the tests do not download, so they are documented and
checked by hand. Use a consumer whose `ingot.toml` requires a package with a transitive package
dependency, and a `Main` that calls both.

- **Shading (Gradle).** Apply `com.gradleup.shadow`, run `./gradlew shadowJar`, then
  `java -jar build/libs/<name>-all.jar` from another directory: it runs, and `jar tf` lists the
  classes of both packages. Repeat with `-Pingot.mode=source`.
- **Shading (Maven).** Add `maven-shade-plugin` with a `ManifestResourceTransformer` for `Main`,
  run `mvn package`, then `java -jar target/<name>-<version>.jar`: it runs, and `jar tf` lists the
  classes of both packages.
- **ProGuard or R8.** Run ProGuard on the shaded jar (bridges) or on `build/dist/<name>-all.jar`
  (standalone) with `-keep` for `Main`, then `java -jar` the output: it runs, and `jar tf` shows
  renamed package classes.
- **Signing.** `jarsigner` the jar, then `jarsigner -verify` it: "jar verified".
- **Code generation and resource filtering.** Add the generator plugin, or `expand(...)` in
  `processResources` (Gradle) or `<filtering>true</filtering>` (Maven), to the consumer: the
  generated classes and the filtered value are present, and the package's classes are unchanged.
- **Publishing.** Run `./gradlew publishToMavenLocal` or `mvn install` on a library that depends
  on a package: the published POM names the package coordinate (`example.com.acme:money`), which
  a build without Ingot cannot resolve.

Record the plugin versions and the result in the release pull request.

## CI: re-resolve from the manifests

Offline checks compare the build with what `ingot.lock` says. The lock's digests (`inputs`,
`maven-inputs`, `[[processor-path]]`) are not keyed: someone who edits the lock by hand can
recompute them, and an offline check then accepts the edit. CI should run
`ingot build --locked --refresh`, or the scheduled [drift job](ci.md#drift-watch) with that
command, so processor paths, Maven artifacts and packages are re-resolved from the manifests and
any difference with the lock fails. The bridges' equivalent and the exact commands are in
[CI recipes](ci.md#re-resolving-from-the-manifests).
