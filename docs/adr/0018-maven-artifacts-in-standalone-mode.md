# ADR 0018: Maven artifacts in standalone mode: Maven Resolver in its own module, pinned by SHA-256

## Status

Accepted

## Date

2026-11-30

## Context

In bridge and hybrid mode a `maven:` dependency is handed to Gradle or Maven, which resolve it
with their own repositories ([ADR-0001](./0001-dependency-layer-bridge-first.md)). Standalone mode
(`ingot build`, ING-16) has no host tool, so something must resolve those coordinates. POM
semantics (parents, imported BOMs, dependency management, exclusions, scopes, optional
dependencies, ranges, relocations, profiles) are too large to reimplement, and a subtly different
reimplementation would give class paths that differ from what every Java developer expects.

ADR-0009 rule 3 says a separate module resolves them, never the core; ADR-0013 says a module with
third-party dependencies is never required by the core. Three semantics meet in a mixed graph:
minimal version selection for git packages ([ADR-0003](./0003-minimal-version-selection.md)),
Maven's nearest-wins mediation inside the Maven graph, and `provides`, which replaces an artifact
by a git package ([ADR-0006](./0006-ingot-model-integration-contract.md)). The lock is an
integrity record ([ADR-0004](./0004-lockfile-as-integrity-record.md)); Maven repositories offer
SHA-1 checksums served next to the file, which protect a transfer, not a release that is
replaced.

## Decision

1. **Module.** `ingot-maven-resolver` resolves `maven:` coordinates with Maven Resolver 2.0.26 and
   its Maven 3 model builder (`maven-resolver-supplier-mvn3`, Maven 3.10.1 model), created by
   `RepositorySystemSupplier` without Sisu or Guice, with the JDK HTTP transport instead of Apache
   HttpClient. It depends on `ingot-core`; the core does not depend on it, and the CLI does not
   bundle it until ING-16 needs it, so the native image (ING-17) is unchanged. Its input is the
   core's `Resolution`; it never resolves git packages.
2. **Requests.** Each `maven:` dependency of the root manifest and of every selected package is a
   request. Requests of one coordinate are reconciled before Maven sees the graph: the highest
   version in Maven's version order wins, whoever asked (the root can raise a version, never
   lower one, as with MVS), and a request through any kind of edge takes part
   ([ADR-0017](./0017-dependency-kinds.md) rule 5). The scope is the widest use (ADR-0017
   rule 12): `compile` when some request compiles with the artifact and some runs with it,
   `provided` when requests only compile with it (`compile-only`, or `optional` in a package),
   `runtime` when they only run with it (`runtime-only`), `test` when only the root's
   `[dev-dependencies]` ask. So `compile-only` artifacts are on the compile and test class paths
   only, and `runtime-only` ones on the runtime and test class paths only. A version in a manifest must be exact:
   ranges and snapshots are refused in standalone mode, because they cannot be compared across
   packages or pinned. Bridges keep passing manifest versions to the host tool as written.
3. **Mediation.** Every reconciled request is a direct dependency of one Maven graph, so Maven's
   nearest-wins mediation lets a version declared in any `ingot.toml` win over transitive versions
   of the same artifact, and mediates the rest of the graph exactly as Maven 3 does. Transitive
   ranges are resolved by Maven from repository metadata and pinned by the lock.
4. **`provides`.** A coordinate a selected package provides is removed from the requests and
   excluded (`group:artifact:*:*`) from every request; an exclusion on a direct dependency
   applies to its whole subtree, so the artifact and the dependencies it alone brings are absent
   from every class path. The package brings its own dependencies through its manifest.
5. **Lock.** `ingot.lock` gains an additive section, with no `lock-version` bump: a
   `maven-inputs` digest of the repositories (with their pinned groups), the reconciled requests,
   the provided coordinates and the rendered `[[maven]]` entries themselves, and one `[[maven]]`
   entry per artifact with its version, effective scope, the id of the repository that served
   it, the SHA-256 of its file and its dependencies in class path order. Because the entries are
   in the digest, a hand edit of the section (an added, downgraded or dropped artifact) never
   takes the fast path: the graph is resolved again, and `locked` fails on the difference. The section is part of neither
   the git `inputs` digest nor the package digest of bundles; the core keeps it unchanged when it
   rewrites the git entries. Older Ingot versions ignore it.
6. **Verification.** A locked artifact is used only when its file has the locked SHA-256,
   whatever the repository's SHA-1 says. A locked version whose bytes differ is always an error,
   never an update, as a moved tag is; the file is deleted. Accepting a replaced release means
   deleting its entry by hand.
7. **Local repository.** Downloads go to `$INGOT_HOME/maven/repository`, Maven Resolver's local
   repository in the `maven2` layout, never to `~/.m2` (nothing there is read either). Class path
   entries are those files. A file is hashed once and recorded under `$INGOT_HOME/maven/verified/`
   with its size, modification time and identity, as source trees are (ING-30); `verify` hashes
   again. Files are not copied into the content store: a jar is already one file per
   `(group, artifact, version)`, the store's tree-level dedup does not apply, and javac warns on
   class path archives without a `.jar` name. Everything under `maven/` is a cache that the lock
   rebuilds; `ingot store prune` does not touch it yet, and a prune by lock reference can follow
   because each locked entry names exactly one path.
8. **Fast path.** When `maven-inputs` matches and every locked file passes its check, the lock
   answers alone: Maven Resolver is not even instantiated and no repository is contacted. A
   missing or failed file is downloaded alone, by its locked coordinates, and checked. Offline,
   a missing file is an error. Anything else resolves the graph and compares it with the lock;
   `locked` fails on any difference.
9. **Repositories and credentials.** Maven Central by default; `[maven-repositories]` in the root
   manifest adds repositories in order, and an entry named `central` replaces Central's URL (a
   mirror or proxy). Repositories of dependency manifests and `<repositories>` in POMs are ignored.
   Only `https` is accepted unless a repository sets `allow-http = true`, and credentials are sent
   over `http` only to a loopback address. URLs in the manifest never carry credentials, a query
   or a fragment. Credentials come from `INGOT_MAVEN_<ID>_USERNAME` and `_PASSWORD`, or from
   `$INGOT_HOME/maven/credentials.toml`, which must not be readable by other users; never from the
   manifest, the lock or a process argument; the file must be a regular file owned by the user.
   Checksum policy is `fail`; snapshots are disabled; POM repository declarations are ignored; a
   POM that is missing or cannot be read fails the resolution (strict descriptor policy) instead
   of silently dropping dependencies; POMs see an allowlist of JDK and OS system properties, not
   every `-D` of the host JVM. A repository can pin groups (`groups = ["com.acme"]`): artifacts
   of those groups, and of groups below them, are requested from that repository only, never from
   Central or another one.
10. **API for ING-16.** `MavenResolver.lock(dir, resolution, options)` after the core's lock, then
    `MavenResolution.classpath(COMPILE | RUNTIME | TEST)`, with options `locked`, `offline`,
    `refresh` and `verify`.

Amended 2026-11-30 (ING-16): the CLI loads the module through `ingot-build`, on the JVM
distribution's class path only; the native image does not contain it and runs the standalone
commands on a JVM. A workspace's members request their `maven:` dependencies through the
resolution root, so a workspace has one Maven graph and one `[[maven]]` section, resolved with
the root's `[maven-repositories]`.

## Consequences

### Positive

- Standalone class paths match Maven's for the same direct dependencies, without reimplementing
  POM semantics.
- A rebuilt graph is verified like git packages: same versions, same bytes, or a loud failure.
- Locked builds are fast and offline-capable, and do not load Maven Resolver.
- The core and the bridges are unchanged apart from reading and keeping the new lock section and
  the new manifest table.

### Negative

- About 3.5 MB of third-party jars (Maven Resolver, the Maven 3 model builder, plexus-utils,
  gson, methanol) in the module, kept out of the core and the CLI for now.
- A root cannot downgrade an artifact that a package requires at a higher version, unlike Maven
  where the nearest declaration wins; it must change the package. This is the MVS trade-off.
- No BOM import in `ingot.toml` yet: a project that relies on importing a BOM in its POM must
  declare the managed versions it needs.

### Risks

- A dependency confusion between repositories (the same coordinate published on Central and in a
  private repository). The locked SHA-256 protects only after the first lock: the first
  resolution, and every new artifact or version bump after it, trust the repository order, and
  Central is first. Mitigation: pin private groups to their repository with `groups`, so they are
  never requested from Central; the lock records the serving repository of every artifact, so a
  change of source shows in review; repositories are chosen only by the root manifest.
- A cold resolution trusts the repository, as the first `ingot lock` trusts a git host.
  Mitigation: the lock makes later changes loud; release signatures are planned for v1.0.0.
- Maven Resolver upgrades change mediation details. Mitigation: the lock pins the result; a
  semantic change bumps the domain of `maven-inputs` so the graph is resolved and compared again.

## Alternatives Considered

- Reimplementing POM resolution in the core: large, against ADR-0005, and a source of class
  paths that differ from Maven's.
- Calling a Maven or Gradle process: brings back the host tool standalone mode exists to avoid.
- Maven 4's resolver supplier: Maven 4 is still a release candidate.
- Storing jars in the content store: see rule 7.
- Trusting the repository's SHA-1 in the lock: weaker digest, and it changes with the repository.
- Bumping `lock-version`: an additive section keeps older locks and older Ingot versions working.
- Taking the version of the root (nearest wins across git packages): breaks MVS's guarantee that a
  package gets at least the version it asked for.

## References

- Tracking: [ING-34](https://github.com/romulofebasi/ingot/issues/36), [ING-16](https://github.com/romulofebasi/ingot/issues/16), [ING-17](https://github.com/romulofebasi/ingot/issues/17)
- [ADR-0017](./0017-dependency-kinds.md), [ADR-0009](./0009-usage-modes.md), [ADR-0013](./0013-module-boundaries.md), [ADR-0004](./0004-lockfile-as-integrity-record.md), [ADR-0012](./0012-global-content-addressed-store.md)
- [Maven artifacts in standalone mode](../maven-artifacts.md)
