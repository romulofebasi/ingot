# ADR 0032: Compiled outputs keyed by the effective class path

## Status

Accepted (ING-74, [#153](https://github.com/romulofebasi/ingot/issues/153)).

## Date

2026-12-05

## Context

Binary mode ([ADR-0012](./0012-global-content-addressed-store.md) rule 3, ING-32) shares each
compiled package across every project of a machine under a key computed from the lock: the
package, its closure and, for a package that needs Maven artifacts, the artifacts' **declared**
coordinates. Ingot does not resolve Maven artifacts in the bridges
([ADR-0009](./0009-usage-modes.md) rule 3), so such a package is compiled by the host: in the
Gradle plugin, `ingotCompile` compiles it against the class path Gradle resolved for the
synthesized project; in standalone mode, against the Maven class path of the project
([ADR-0018](./0018-maven-artifacts-in-standalone-mode.md)).

That class path is not a function of the declared coordinates. A platform or a constraint the
consumer applies to every project (a BOM imported by a convention, a `resolutionStrategy`) raises
an artifact's version; another repository can serve other bytes; a range resolves differently
over time. The first project to compile the package decided the bytecode every other project on
the machine reused: a constant `javac` inlined from `helper 1.0.0` ran next to `helper 2.0.0`, and
which version won depended on the build order (the evaluation FEB-INGOT-20261204). The previous
documentation called this "the usual contract of a published library"; a published library is
not recompiled per consumer, but it is also not silently shared by a cache that claims "same
inputs, same bytes".

The difficulty is timing. The Gradle plugin decides during configuration, in a value source,
whether a package is consumed as a jar or built as a project, and that is before Gradle resolves
anything. Only a task knows the class path Gradle resolved.

## Decision

1. **The effective key.** A package whose compile closure has Maven artifacts is stored under
   its effective key: the SHA-256 of the planned key and one line per entry of the class path
   it was compiled against, in class path order (`OutputCache.effective`). An entry is a Maven
   artifact as the host resolved it with the SHA-256 of its file, a package of the output cache
   by the key of its entry (which already covers what that package was compiled against), or any
   other file or directory by its SHA-256. The record names the class path (`classpath` lines),
   so the key can be computed again from a lock and the record.
2. **Other keys do not change.** A package without Maven artifacts in its closure is compiled by
   Ingot alone against a class path the plan fixes; its key stays the planned one, the recipe
   stays 1, and existing caches keep their hits. That includes packages with annotation
   processors and no Maven artifact, whose processor jars the key already pins (ADR-0020).
3. **The host passes the class path it resolved** (ADR-0006): the Gradle plugin the resolved
   artifacts of the compile class path with their component identities, standalone mode the
   artifacts of its Maven resolution with the SHA-256 the lock recorded. Ingot never resolves it
   again.
4. **Gradle remembers the class path per build.** `ingotCompile` records the class path lines of
   the output it stored, or found already stored, in `.gradle/ingot/classpaths/<planned key>` of
   the root project. The next configuration reads that record, computes the effective key and
   consumes the entry when it exists, and when every package the record names by key is the
   output this build consumes. Without a record the package is built as a project once more,
   and its `ingotCompile` finds the entry another project stored when the class paths agree,
   compiling nothing with Ingot. `-Pingot.refresh=true` ignores the records, so a change of
   build logic that changes the class path of packages takes effect.
5. **A package compiled against a pending package** compiles, in its `ingotCompile`, against
   that package's stored output instead of the project's classes, after that package's
   `ingotCompile`. Its output is then the same whether its dependency was pending or binary.
6. **Cache directories carry the semantics** (ING-33): export and import compute an entry's key
   again from the lock and the recorded class path; a record whose class path does not give its
   name, or a record of a package with Maven artifacts without a class path, is not this lock's
   and is not imported. An output is imported only when every package its class path names by
   key is imported with it or present. The class path lines are a claim of the writer, trusted
   on the same terms as the output (`--trust-outputs`).
7. **Prebuilt jars are unchanged** (ADR-0027): only a package Ingot compiles alone is eligible,
   so its statement's closure digest and its key are both planned. A package with Maven
   artifacts is never eligible, as before.
8. **Old entries.** An entry of a package with Maven artifacts under its planned key, written
   before this decision, is never read again; prune removes it after the grace period even
   while its trees are locked.

## Consequences

### Positive
- No build-order dependence: a project consumes bytecode compiled against the class path its
  own build resolves, in every order and with a clean or a shared cache.
- Projects whose effective class paths agree still share one output (the same entry, written
  once).
- Standalone mode, which compiles against the whole project's Maven class path, gets the same
  guarantee.
- Packages without Maven artifacts, the common case of the generated benchmark graphs, keep
  their keys and their hits.

### Negative
- The first build of each project compiles its packages that need Maven artifacts as Gradle
  projects once, even when another project already stored the same output. Before, it consumed
  the jar at once (and could consume the wrong one). A fresh CI checkout pays this on every run,
  since `.gradle/` is not part of the checkout; outputs restored with a cache directory are found
  by `ingotCompile` instead of compiled by Ingot, but the Gradle compile remains.
- Standalone projects with different Maven class paths no longer share outputs of packages with
  Maven artifacts, even when the package's own artifacts are the same: the class path is the
  project's.

### Risks
- A record can go stale within one project: changing build logic that changes a package's class
  path (adding a platform to every project) keeps the recorded output until
  `-Pingot.refresh=true` or a deleted `.gradle/`. Mitigation: documented; the cross-project case,
  the reported bug, cannot happen, since every project resolves its own record. Checking the
  record on every build would need the synthesized project and a resolution per package.
- The class path lines of a cache directory cannot be checked without the artifacts. Mitigation:
  outputs of a cache directory are trusted only from a trusted writer (ING-33), as before.

## Alternatives Considered

- Keep the declared coordinates and document the trade-off: rejected, the result depends on
  build order and the cache promises "same inputs, same bytes".
- Resolve the class path during configuration: rejected, Ingot does not resolve Maven artifacts
  in the bridges (ADR-0009, ADR-0006), and Gradle cannot resolve the synthesized project's
  configuration in the value source.
- One record per machine (in `$INGOT_HOME`) keyed by the planned key: rejected, it reintroduces
  the bug, the last project to build would decide for the others.
- Always build packages with Maven artifacts as projects and swap the compile for the cached
  jar at execution: rejected for now, it changes what IDEs import and how Gradle wires project
  variants, a larger change than this fix.
- Hash path, size and modification time of each jar (the issue's first sketch): rejected, paths
  differ between machines and projects, which would split outputs of identical class paths.

## References

- ING-74 ([#153](https://github.com/romulofebasi/ingot/issues/153)), ADR-0012 rule 3 and its
  ING-32 and ING-33 amendments, ADR-0018, ADR-0020, ADR-0027
- `ingot-core`: `output/OutputCache.java` (`effective`), `output/CompileClasspath.java`,
  `output/OutputTransport.java`
- `ingot-gradle-plugin`: `StoreOutput.java`, `ClasspathBindings.java`, `ResolveBuild.java`
- `ingot-build`: `StandaloneBuild.java`
- [gradle-plugin.md](../gradle-plugin.md#binary-mode), [store.md](../store.md#compiled-outputs),
  [cache.md](../cache.md)
