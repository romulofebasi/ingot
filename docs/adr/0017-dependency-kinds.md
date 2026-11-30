# ADR 0017: Dependency kinds: compile-only, runtime-only and optional

## Status

Accepted

## Date

2026-11-30

## Context

Every entry of `[dependencies]` is compiled against, run with and inherited by consumers;
`[dev-dependencies]` serve the package's own tests. A library cannot say that the runtime
provides a dependency (`jakarta.servlet-api` in a container), that it needs one only to run
(a logging binding), or that an integration is optional. Every consumer then receives all of
them transitively and has to exclude them in its own build.

In bridge mode the consumer's own build already has scopes: Gradle configurations, Maven
`<scope>`, shading, ProGuard. Ingot must not interfere with them. The gap is inside packages:
what a package declares about its own dependencies, which bridges and standalone mode
(ING-16) must honor when they build it and hand it to consumers.

Prior art:

- **Maven** has the scopes `compile`, `provided`, `runtime`, `test`, `system` and `import`, and
  an `<optional>` flag. `provided` and optional dependencies are not inherited; `runtime` is
  inherited for running only. Maven never compiles a dependency, so it never needs the
  `provided` dependencies of one.
- **Gradle** has `api`, `implementation`, `compileOnly`, `compileOnlyApi` and `runtimeOnly`, and
  publishes them as the `apiElements` and `runtimeElements` variants of a module.
- **Cargo** has optional dependencies enabled by features, which are compile-time switches; a
  crate is compiled once per feature set.

Ingot differs from all three in one respect that drives the design: a package is compiled
from source in the build that consumes it (source mode), or by Ingot once per machine against
the versions that build selected (binary mode, ING-32). What a package compiles against is
therefore part of every build that includes it.

Manifests stay declarative (ADR-0014): no conditions, no features, no hooks.

## Decision

### Syntax

1. A dependency of `[dependencies]`, git or `maven:`, may say how it is used:

   ```toml
   "github.com/acme/servlet-api"     = { version = "4.0.0", kind = "compile-only" }
   "github.com/acme/log-binding"     = { version = "1.0.0", kind = "runtime-only" }
   "github.com/acme/metrics-adapter" = { version = "2.0.0", optional = true }
   "maven:jakarta.servlet:jakarta.servlet-api" = { version = "6.1.0", kind = "compile-only" }
   ```

   `kind` is `compile` (the default), `compile-only` or `runtime-only`. `optional = true`
   applies to `compile` only: a `compile-only` dependency is never inherited already, and an
   optional `runtime-only` one would reach no class path of a consumer. A plain version string
   is `compile`, so every manifest written before this ADR keeps its meaning.
2. `[dev-dependencies]` accept neither key. They are never inherited, which is the only thing
   `optional` and `compile-only` change for consumers; and a test class path that holds a
   runtime-only artifact at compile time compiles and runs the same tests. A dev-dependency is
   on the test compile and test runtime class paths. Gradle's `testRuntimeOnly` remains
   available in the consumer's own build. Adding `kind` there later is additive.

### Meaning

3. | Kind | The package compiles against it | The package runs with it | Consumers compile against it | Consumers run with it |
   | :-- | :-- | :-- | :-- | :-- |
   | `compile` | yes | yes | yes | yes |
   | `compile-only` | yes | no (its tests: yes) | no | no |
   | `runtime-only` | no | yes | no | yes |
   | `optional = true` | yes | yes | no | no |

   "Runs with" matters for the root of a build: standalone `ingot run` and `ingot test`.
   `compile-only` and `optional` differ for the root (the root runs with its optional
   dependencies, not with its compile-only ones) and in the published metadata (Maven
   `provided` against `<optional>`), and they say different things to readers: the runtime
   provides the first, the consumer opts in to the second by declaring it.

### Minimal set

4. These four are what the issue needs and what Maven and Gradle can both express. Left out:
   - Maven `test`: that is `[dev-dependencies]`. `system`: not reproducible, refused. `import`:
     BOMs, a Maven-artifact concern of ING-34.
   - Gradle's `api` and `implementation` split: `compile` stays `api`, today's transitive
     behavior. `implementation` would remove a package's dependencies from its consumers'
     compile class path, which breaks every consumer that uses a type of a dependency through
     the package's API, a change of meaning for existing manifests. A `kind = "implementation"`
     can be added later without changing existing manifests.
   - `compileOnlyApi`: annotations needed by consumers' compiles only; rare, additive later.
   - Cargo's features: conditional compilation needs conditions in the manifest, which ADR-0014
     rules out, and a package is compiled once per build. `optional = true` is the declarative
     half: the package compiles with the integration, and a consumer enables it by declaring
     the same dependency itself.

### Resolution and minimal version selection

5. Kinds never change the build list. MVS (ADR-0003) traverses every dependency of every
   package it reaches, whatever its kind, and every requirement takes part in selection:
   - A package `P` of the build list is compiled in that build (source mode) or against the
     versions it selected (binary mode, whose key names them). So what `P` compiles against is
     needed whenever `P` is present, and it is resolved, selected and locked.
   - The class path holds one version of each package (ADR-0003 rule 4), and a source-mode
     build has one project per package. A requirement that came only through `P`'s compile-only
     edge on `Q 1.5` therefore raises `Q` to 1.5 for a consumer that also requires `Q 1.0`, and
     that consumer runs with 1.5: the version `P` was compiled against, never one below it.
   - A requirement that is not part of the build never counts: `[dev-dependencies]` of a
     package that is not the root are not read, as before.
   - Rule 3 of ADR-0003 still holds: every selected version was asked for by a manifest of the
     build.

   The alternative, requirements through non-transitive edges that do not raise versions,
   would need two versions of `Q` in one build (one to compile `P`, one for the consumer's
   class path), which neither the class path nor source mode can hold, and would run `P`
   against an older `Q` than it was compiled against.

### The lock

6. `ingot.lock` records no kind and is unchanged: `lock-version` stays 1, every package it held
   it still holds, and a lock written before this ADR keeps its meaning. Kinds are not inputs
   of resolution, so the `inputs` digest does not cover them: changing a kind leaves the lock
   and its fast path valid. The model reads kinds from the manifests, the root's from
   `ingot.toml` and the others' at their locked commits, which the lock already fixes.

### Class paths

7. The core computes the class paths from the build list and the edges' kinds
   (`br.com.febasi.ingot.resolve.Classpaths`):
   - **Compile** of a package or of the root: its edges that compile (`compile`,
     `compile-only`, `optional`), then from every package reached its `compile` edges,
     transitively.
   - **Runtime** of the root: its edges that run (`compile`, `runtime-only`, `optional`), then
     from every package reached its `compile` and `runtime-only` edges, transitively.
   - **Tests** of the root: the compile class path plus `[dev-dependencies]` and what they
     export to compiles; at run time every edge of the root, compile-only ones included as
     Maven's `provided`, plus `[dev-dependencies]` and their runtime closure.
   - A class path is a union: a package reached through any qualifying path is on it. A
     consumer that declares `Q` compile-only does not remove `Q` from its runtime when a
     dependency needs `Q` at run time (Maven's nearest declaration would remove it, and the
     dependency would fail at run time).
   - Maven artifacts on a class path are those of the starting manifest whose kind qualifies
     for a direct edge, then those of the packages on it whose kind qualifies for an inherited
     one; the host resolves their own dependencies for the same use.
8. A `maven:` dependency on a coordinate that a package of the build list `provides` is an edge
   to that package with the entry's kind. When a manifest also has a git dependency on that
   package, the two kinds must agree, or one must be `compile`, which covers every other kind
   and wins; any other pair is an error that names both, raised when the resolution is built.

### The integration contract

9. `ingot.model/1` grows additively (ADR-0006): each `maven[]` entry may have `kind`
   (`compile-only`, `runtime-only`) and `optional` (`true`), and the root, every package and
   every member may have `dependencyKinds`, an object from a package path of `dependencies` to
   `{ "kind": ..., "optional": ... }`. Each field is written only when it differs from
   `compile` and `false`, so kinds add nothing to the document of a manifest without them, and a
   consumer that ignores the new fields sees the graph it saw before.

### Mappings

10. | Kind | Maven POM (extension modules, binary-mode POMs) | Gradle source project | Gradle module metadata (binary mode) | Standalone (ING-16) |
    | :-- | :-- | :-- | :-- | :-- |
    | `compile` | default scope (`compile`) | `api` | `apiElements` and `runtimeElements` | compile and runtime class paths, inherited for both |
    | `compile-only` | `provided` | `compileOnly` | neither variant | compile class path (and tests), not inherited |
    | `runtime-only` | `runtime` | `runtimeOnly` | `runtimeElements` only | runtime class path, inherited for running |
    | `optional = true` | default scope with `<optional>true</optional>` | `compileOnly` | neither variant | compile and runtime class paths, not inherited |

    The bridges map; Gradle and Maven apply transitivity with their own rules, and neither
    resolves anything again. Gradle's rules are rule 7. Maven's agree with it except where its
    nearest-wins mediation picks one scope for an artifact reached twice: when a package
    declares `Q` runtime-only and another path makes `Q` compile, a Maven consumer gets the
    nearer, narrower scope. That is Maven's documented behavior for any POM, and the Maven
    bridge keeps it.
    The root manifest's kinds do not touch the consumer's own build in bridge mode: the user
    declares the root's dependencies in `build.gradle.kts` or `pom.xml` with the scopes they
    want, as before. They apply when the root is consumed as a package, and in standalone mode.

### Binary mode (ING-32)

11. A package is compiled against its compile class path (rule 7), so the closure of an output
    and its key hold every package that class path reaches: compile-only and optional
    dependencies enter the key like compile ones. A runtime-only dependency is not compiled
    against, so its content does not enter the key; a `kind` line with its kind and selected
    version does, because the output's metadata names both. Every edge that is not `compile`
    has such a line. The Maven artifacts of the key, and the test of whether the host must
    build the output, are those of the compile class paths of the package and of every package
    it compiles against. Without kinds the closure, the artifacts and the key are exactly those
    of Ingot 0.6, so existing outputs are reused.

### Standalone mode (ING-16)

12. `ingot build` compiles each package and the root against their compile class paths, runs
    `ingot run` with the root's runtime class path and `ingot test` with the root's test class
    paths, all from `Classpaths`. Maven artifacts are requested from ING-34's resolver with the
    scope of the class path (compile for compile, runtime for runtime), so their own
    `provided`, `runtime` and optional dependencies follow Maven's rules. ING-34's mediation of a
    coordinate requested by several packages uses the widest use (a coordinate that any package
    needs at run time is on the runtime class path).

### Compatibility

13. Manifests and locks written before this ADR keep their meaning, models gain no field for
    them, and outputs keep their keys. Ingot 0.6 and earlier reject `kind` and `optional` as
    unknown keys, so a package that adopts them needs consumers on Ingot 0.7 or newer; its
    release notes should say so.

## Consequences

### Positive

- A library can depend on an API its runtime provides, on a binding it needs only to run, or
  on an optional integration, without forcing any of them on consumers.
- One resolution, one lock and one version per package, as before; kinds are a view over the
  build list, computed once in the core and mapped by each bridge.
- Bridges hand Gradle and Maven their native scopes, so the consumer's own scopes, shading and
  dependency reports keep working.

### Negative

- A compile-only or optional dependency is still fetched and locked in every build that
  includes the package, as a Maven `provided` dependency of a module of the reactor is.
- A compile-only requirement can raise a consumer's version of a package the consumer also
  uses (rule 5).
- Packages that adopt kinds cannot be consumed by Ingot 0.6.

### Risks

- Users expect Gradle's `implementation`. Mitigation: rule 4 explains why `compile` stays
  `api`, and an `implementation` kind is additive.
- Kinds of one edge declared twice through `provides` disagree. Mitigation: rule 8 makes it an
  error with both spellings in the message.

## Alternatives Considered

- Maven's names (`provided`, `runtime`): tied to one tool and unclear to Gradle users; the
  parser suggests `compile-only` when it reads `provided`.
- Separate tables (`[compile-only-dependencies]`): one key moves between tables to change its
  kind, and every table needs the full value grammar again.
- Requirements through non-transitive edges that do not raise versions: two versions of one
  package per build (rule 5).
- Kinds in `ingot.lock`: the lock would change for an edit that does not change what is
  fetched or verified, and older Ingot releases would reject it.
- Cargo-style features: conditions in manifests (ADR-0014).

## References

- Tracking: [ING-42](https://github.com/romulofebasi/ingot/issues/74)
- [ADR-0003](0003-minimal-version-selection.md), [ADR-0004](0004-lockfile-as-integrity-record.md),
  [ADR-0006](0006-ingot-model-integration-contract.md), [ADR-0009](0009-usage-modes.md),
  [ADR-0014](0014-toml-manifests.md)
- [Manifest reference](../manifest.md#dependency-kinds), [`ingot.model/1`](../model.md),
  [Gradle plugin](../gradle-plugin.md), [Maven extension](../maven-extension.md)
