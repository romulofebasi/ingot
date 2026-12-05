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
   it was compiled against (`OutputCache.effective`). The lines have one canonical format and
   order, shared by every bridge and by the key computed from the lock (rule 4):
   - `package <group:name:version> <key>`: a package of the output cache, by the key of its
     entry, which already covers what that package was compiled against;
   - `maven <artifact> <version> sha256:<hex>`: a Maven artifact as the host resolved it, the
     artifact written as in `ingot.lock`, with the SHA-256 of its file;
   - `file sha256:<hex>`: anything else (a project of the host build, a file or directory added
     to the class path by hand) by the SHA-256 of its content; its path and name do not enter;
   - `order <n> <hex>`, only when two entries provide the same class (a `.class` entry outside
     `META-INF`, other than `module-info`): each such entry by the SHA-256 of its line, numbered
     in the host's order, since `javac` reads the first one;
   - sorted: `package` lines, then `maven`, then `file`, then `order`, each group in string
     order. Without a class in two entries, the order the host lists the class path in plays no
     part, and the key from the lock (rule 4) is the key the host computes; `javac` always gets
     the host's order.

   A line that does not have this form, such as a `package` line whose key is not 64 hex
   digits, is refused before anything resolves it as a path. The record names the class path
   (`classpath` lines), so the key can be computed again from a lock and the record.
2. **Other keys do not change.** A package without Maven artifacts in its closure is compiled by
   Ingot alone against a class path the plan fixes; its key stays the planned one, the recipe
   stays 1, and existing caches keep their hits. That includes packages with annotation
   processors and no Maven artifact, whose processor jars the key already pins (ADR-0020).
3. **The host passes the class path it resolved** (ADR-0006): the Gradle plugin the resolved
   artifacts of the compile class path with their component identities, plus any file of the
   source set's class path outside a configuration; standalone mode the artifacts of its Maven
   resolution with the SHA-256 the lock recorded. Ingot never resolves it again.
4. **The lock records the class path.** A Gradle build without `ingot.locked` records the Maven
   artifacts of each such package's class path in `ingot.lock`, `[[classpath]]` entries
   (package, artifact, version, hash), as it records processor jars. The configuration computes
   the default effective key from them and from the keys of the closure's outputs, without
   resolving anything, so another checkout of the same lock with a warm `INGOT_HOME` (a CI job)
   consumes the output at once. Standalone mode needs no such entries: its class path is its
   `[[maven]]` section, and its key uses the same line format and order.
5. **The machine records the class path per checkout, outside it, under the lock.**
   `ingotCompile` and `ingotCheck` also record the class path lines under
   `$INGOT_HOME/bindings/<SHA-256 of the checkout's real path>/<planned key>`. A record stands
   for the package only while `ingot.lock` records exactly its Maven artifacts: it is written and
   read only then, and otherwise ignored. It covers what the lock cannot state (a package of the
   closure built from source, the order of entries that provide the same class). A package the
   lock records no class path for is built as a project (pending), and no record of it is
   written or trusted. Nothing is ever read from the checkout, so a committed or planted file
   cannot choose bytecode. `-Pingot.refresh=true` ignores the records.
6. **Locked builds follow the lock.** With `ingot.locked`, a class path whose Maven artifacts
   differ from the lock's `[[classpath]]` entries of the package fails the build on every run,
   in `ingotCheck` or `ingotCompile`, with a message to update `ingot.lock`; nothing compiles
   against the output first. A locked build never writes the lock, and a machine record cannot
   make a later run pass (rule 5).
7. **Checked on every build.** A package consumed this way also has a project without sources
   (its `jar`, `test` and `assemble` disabled) whose `ingotCheck` resolves its class path again,
   as `ingotCompile` would, and compares the key with the output consumed. Every task of the
   build's own projects that compiles or runs against the packages runs after it: any
   `AbstractCompile`, Kotlin compile tasks by type name, `Test` and `JavaExec`, with or without
   the Java plugin. A workspace member skips only the checks of the packages that compile
   against it. The check compares the package's own class path, not a consumer's: a platform
   applied only in a consumer changes the version it runs with, not the package's bytecode. On
   a difference in a build without `ingot.locked` (a platform added, a repository serving other
   bytes), it compiles and records the output of the class path Gradle resolves now and fails
   the build with "run the build again": no task compiles against, or runs, the other output,
   and the next build consumes the right one. In a locked build rule 6 applies. The check is an
   ordinary incremental task, up to date while its class path does not change. So the records
   of rules 4 and 5 are hints: a wrong one can only cost a failed build.
8. **Every output is consumed only with the outputs it was compiled against.** The configuration
   consumes an output only when every package its class path names by key is the output the
   build consumes, or a package the build compiles from source. A package compiled against a
   pending package compiles, in its `ingotCompile`, against that package's stored output instead
   of the project's classes, after that package's `ingotCompile`.
9. **Cache directories carry the semantics** (ING-33): export and import compute an entry's key
   again from the lock and the recorded class path; a record whose class path does not give its
   name, has a malformed line, or belongs to a package with Maven artifacts without a class path,
   is not imported. An output is imported only when every package its class path names by key is
   imported with it or present. The class path lines are a claim of the writer, trusted on the
   same terms as the output (`--trust-outputs`).
10. **Prebuilt jars are unchanged** (ADR-0027): only a package Ingot compiles alone is eligible,
   so its statement's closure digest and its key are both planned. A package with Maven
   artifacts is never eligible, as before.
11. **Old entries.** An entry of a package with Maven artifacts under its planned key, written
    before this decision, is never read again; prune removes it after the grace period even
    while its trees are locked, as it removes an entry whose record cannot be read. Every other
    entry whose trees are locked is kept.

## Consequences

### Positive
- No build-order dependence and no stale bytecode: a build consumes only an output compiled
  against the class path it resolves, in every order, with a clean or a shared cache, and after
  build logic changes.
- Projects whose effective class paths agree share one output (the same entry, written once),
  and a fresh checkout of a lock with recorded class paths consumes it without compiling.
- Standalone mode, which compiles against the whole project's Maven class path, gets the same
  guarantee.
- Packages without Maven artifacts, the common case of the generated benchmark graphs, keep
  their keys and their hits.

### Negative
- Each binary package with Maven artifacts has a project without sources and an `ingotCheck`
  task: configuration of one more project, and a resolution and a hash of its class path when
  the check is not up to date. IDEs show these empty projects.
- A project whose lock records no class path for a package (its first build, or another lock)
  compiles the package as a Gradle project once, even when the machine holds the same output.
- A build without `ingot.locked` writes `[[classpath]]` entries into `ingot.lock`, as it writes
  processor entries; the diff is reviewed and committed.
- **Known limit: standalone over-keying.** Standalone mode compiles a package against the whole
  project's Maven compile class path, not the package's own artifacts, so two standalone
  projects share an output of a package with Maven artifacts only when their whole Maven class
  paths agree. The key states what was compiled against; narrowing the class path to the
  package's own graph is a separate change.

### Risks
- A check that never runs before a task: a custom task of another type that reads the jar
  (neither a compile task, `Test` nor `JavaExec`) is not ordered after `ingotCheck`. Mitigation:
  documented.
- A member of the workspace that a binary package compiles against cannot wait for that
  package's check, since the check needs the member's classes; it still waits for the checks of
  every other package.
- Two entries that provide the same class put their order in the key, which the lock cannot
  state: a fresh checkout builds such a package as a project once, then uses its record.
- The class path lines of a cache directory cannot be checked without the artifacts. Mitigation:
  outputs of a cache directory are trusted only from a trusted writer (ING-33), as before, and
  `ingotCheck` checks the output consumed against what Gradle resolves.

## Alternatives Considered

- Keep the declared coordinates and document the trade-off: rejected, the result depends on
  build order and the cache promises "same inputs, same bytes".
- Resolve the class path during configuration: rejected, Ingot does not resolve Maven artifacts
  in the bridges (ADR-0009, ADR-0006), and Gradle cannot resolve the synthesized project's
  configuration in the value source.
- One record per machine keyed by the planned key alone: rejected, it reintroduces the bug, the
  last project to build would decide for the others.
- Records in the checkout (`.gradle/ingot/classpaths`, the first iteration): rejected, a file the
  project controls chose bytecode, and a stale record ran old bytecode after build logic changed.
- Check against the consumer's own compile class path instead of the package's: rejected, a
  consumer that depends on a newer version directly would never match the package's class path,
  and the check would fail on every other build.
- Class path order in the key (the first iteration): rejected, the lock cannot state the order a
  host resolves, so a key from the lock would never match.
- Hash path, size and modification time of each jar (the issue's first sketch): rejected, paths
  differ between machines and projects, which would split outputs of identical class paths.

## References

- ING-74 ([#153](https://github.com/romulofebasi/ingot/issues/153)), ADR-0012 rule 3 and its
  ING-32 and ING-33 amendments, ADR-0018, ADR-0020, ADR-0027
- `ingot-core`: `output/OutputCache.java` (`effective`), `output/CompileClasspath.java`,
  `output/OutputTransport.java`
- `ingot-gradle-plugin`: `StoreOutput.java` (`ingotCompile`, `ingotCheck`), `ClasspathBindings.java`,
  `ResolveBuild.java`, `ConfigureProject.java`
- `ingot-core`: `lock/ClasspathLockEntry.java`, `output/ClasspathPins.java`
- `ingot-build`: `StandaloneBuild.java`
- [gradle-plugin.md](../gradle-plugin.md#binary-mode), [store.md](../store.md#compiled-outputs),
  [cache.md](../cache.md), [lockfile.md](../lockfile.md#class-paths-of-compiled-packages)
