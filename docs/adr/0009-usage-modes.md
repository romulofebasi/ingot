# ADR 0009: Three usage modes: bridge, hybrid and standalone

## Status

Accepted

## Date

2026-11-29

## Context

ADR-0001 makes Ingot a dependency layer delivered through Gradle and Maven first. Teams also asked whether Ingot could replace those tools entirely, taking ideas from pnpm (a shared, content-addressed store) and from fast build systems. Replacing a build tool for everyone is the trap ADR-0001 avoids; offering it to the projects that can use it is not.

## Decision

Ingot supports three modes, chosen per project:

| Mode | Who compiles | Default for |
| :-- | :-- | :-- |
| **Bridge** | Gradle or Maven; git packages are source projects (ING-8) | Existing projects, first adoption |
| **Hybrid** | Gradle or Maven, consuming jars that Ingot compiled once per machine (binary mode, ING-32) | Projects that want speed without migrating |
| **Standalone** (opt-in) | `ingot build`, `test`, `run`, `package` (ING-16) | Services, libraries and tools without custom build logic |

1. Binary mode becomes the bridge default once it exists; source mode stays available per dependency for working on it.
2. Standalone mode has no plugin system and no build scripts. It uses a persistent javac worker, compile avoidance by ABI hash, parallel module builds and the global store. Projects that need custom logic stay on a bridge.
3. Maven artifacts in standalone mode are resolved by a separate module (ING-34), never by the core.

Amended 2026-11-30 (ING-32), with the design in [gradle-plugin.md](../gradle-plugin.md#binary-mode):

- Binary mode is the Gradle bridge default. `ingot { mode = "source" }` (or `-Pingot.mode=source`) restores source mode for a build, and `ingot { source("<path>") }` builds one package from source while the others stay binary. The substitution of module coordinates makes the two interchangeable per package.
- Ingot, not Gradle, compiles a binary package: `javax.tools` in the Gradle daemon, during configuration, in the thread of the plugin's value source. A fixed recipe keeps the output independent of the consumer's build logic, so it can be shared by every project; compiling before dependency resolution means an IDE sync sees jars at once.
- Rule 3 holds for the hybrid mode too: the core does not resolve Maven artifacts. A package that needs one to compile is built as a source project by the first build that needs it, whose `ingotCompile` task compiles it with Ingot's recipe against the class path Gradle resolved and stores it; later builds consume the jar. The Maven bridge (ING-13) is out of scope.

Amended 2026-11-30 (ING-34), with the design in [ADR-0018](./0018-maven-artifacts-in-standalone-mode.md) and [maven-artifacts.md](../maven-artifacts.md):

- Rule 3 is implemented by `ingot-maven-resolver`, which depends on the core and is never a dependency of it. It reads the core's resolution, resolves the `maven:` requests of the build list with Maven Resolver, and pins every artifact by SHA-256 in an additive `[[maven]]` section of `ingot.lock`. Bridges and hybrid mode are unchanged: they still hand `maven:` coordinates to Gradle or Maven.

Amended 2026-11-30 (ING-16), with the design in [standalone.md](../standalone.md):

- Standalone mode is `ingot build`, `test`, `run` and `package` in the `ingot-build` module. Git
  packages are compiled once per machine into the output cache of binary mode and consumed as
  jars; the root package and workspace members are compiled with `javax.tools` in the CLI's JVM,
  with the same recipe, into reproducible jars in `build/`. A unit is skipped when a fingerprint
  of its sources, resources, class path and recipe is unchanged; members build in parallel once
  the members they require are built.
- Tests run on the JUnit Platform console launcher in a forked JVM, resolved like any Maven
  artifact from the project's `[dev-dependencies]`; Ingot bundles no test framework.
- Rule 2 holds: no plugins, no build scripts, no hooks. Shading, obfuscation and code generation
  run on the jars as separate steps. Annotation processors stay off until ING-43 defines
  consented processors.
- The persistent javac worker and compile avoidance by ABI hash of rule 2 are not implemented
  yet: each command is one JVM, and a dependent recompiles when the bytes of a jar it compiles
  against change. They are follow-ups, measured first.

## Consequences

### Positive

- Teams adopt at their own pace; the opt-in path to dropping Gradle or Maven exists.
- One store and one compiled-output cache serve every mode.

### Negative

- Three paths to test and document.
- Standalone mode will not cover every project.

### Risks

- Standalone grows a plugin system by accretion. Mitigation: any extension point needs its own ADR.

## Alternatives Considered

- Bridge only: leaves the performance of a declarative build on the table.
- Standalone first: the adoption problem of every alternative build tool.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-8](https://github.com/romulofebasi/ingot/issues/8), [ING-32](https://github.com/romulofebasi/ingot/issues/34), [ING-16](https://github.com/romulofebasi/ingot/issues/16), [ING-34](https://github.com/romulofebasi/ingot/issues/36)
- [Architecture](../architecture.md)
