# Maven artifacts in standalone mode

In bridge and hybrid mode, a `maven:` dependency of `ingot.toml` is handed to Gradle or Maven,
which resolve it with their own repositories ([manifest](manifest.md#maven-coordinates)). In
standalone mode there is no host tool, so `ingot-maven-resolver` resolves those coordinates
itself, with Apache Maven Resolver, and pins every artifact in `ingot.lock`
([ADR-0018](adr/0018-maven-artifacts-in-standalone-mode.md)). The standalone build (`ingot build`,
`test`, `run`, `package`, [standalone.md](standalone.md)) uses it; nothing in bridge mode changes.

The module is separate from the core: `ingot-core` stays JDK-only and never depends on it
([ADR-0009](adr/0009-usage-modes.md) rule 3, [ADR-0013](adr/0013-module-boundaries.md)). The core
only reads and keeps the data: `[maven-repositories]` in the manifest and the `[[maven]]` section
of the lock.

## How resolution works

1. The core resolves the git packages and returns the build list (MVS,
   [ADR-0003](adr/0003-minimal-version-selection.md)).
2. The module collects the `maven:` dependencies of the root manifest (main and dev) and of every
   selected package, and reconciles them into one request per coordinate ([mediation](#mediation)).
   In a workspace ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)) the root manifest
   is the resolution root, which holds every member's dependencies, so members' `maven:`
   dependencies are requests of the root: one graph and one lock for the whole workspace, with
   the root's `[maven-repositories]`.
3. Coordinates that a selected package `provides` are dropped and excluded everywhere
   ([`provides`](#provides)).
4. Maven Resolver resolves one graph whose direct dependencies are those requests, with Maven 3's
   semantics: parents, imported BOMs, dependency management, exclusions, scopes, optional
   dependencies, version ranges, relocations and JDK profile activation.
5. Every artifact's file is hashed with SHA-256 and the graph is written to `ingot.lock`
   ([the lock](#the-lock)).
6. Class paths are built per scope, in Maven's order: a preorder walk of the resolved graph.

When the lock already answers (step 5 was done for the same requests), steps 2 to 5 are skipped:
see [locked and offline builds](#locked-and-offline-builds).

## Mediation

Three rules meet in a mixed graph:

| Where | Rule |
| :-- | :-- |
| Git packages | Minimal version selection: the highest version anyone requires |
| The same `maven:` coordinate in several manifests (the root and any selected package) | The highest version in Maven's version order (`1.10` is above `1.2`), whoever asked. The root can raise a version, never lower one a package requires, as with MVS |
| Inside the Maven graph | Maven's nearest-wins mediation. Every reconciled request is a direct dependency, so a version declared in any `ingot.toml` wins over transitive versions of that artifact |

Example: `money-java` requires `maven:org.slf4j:slf4j-api = "2.0.9"`, `billing` requires
`2.0.16`, and `logback-classic` (requested by the root) depends on `slf4j-api` 2.0.15. The
request becomes `slf4j-api` 2.0.16 and, being direct, it wins over logback's 2.0.15.

Every request takes part in version selection, whatever its
[kind](manifest.md#dependency-kinds): a `compile-only` or `optional` edge can raise a version
([ADR-0017](adr/0017-dependency-kinds.md) rule 5). The scope of a request is the widest use of
all requests of the coordinate (ADR-0017 rule 12):

| Uses | Maven scope | Class paths |
| :-- | :-- | :-- |
| Some request compiles with it and some runs with it | `compile` | compile, runtime, test |
| Requests only compile with it: `compile-only` anywhere, or `optional = true` in a package (consumers do not inherit it) | `provided` | compile, test |
| Requests only run with it: `runtime-only` | `runtime` | runtime, test |
| Only the root's `[dev-dependencies]` | `test` | test |

`compile` and `optional = true` in the root count as both uses. Maven then derives the scopes
of each request's own dependencies as it always does (a `provided` request brings its
dependencies as `provided`, a `runtime` one as `runtime`).

## Versions

A version in `ingot.toml` must be exact in standalone mode:

- A range (`[2.0,3.0)`) is refused, because requests from different packages must be compared
  and the result pinned. Bridges keep passing ranges to Gradle or Maven.
- A snapshot (`1.0-SNAPSHOT`), `LATEST` or `RELEASE` is refused: a snapshot changes under the
  same version, so the lock could not pin it. Snapshots are disabled on every repository.

Ranges inside POMs (transitive) are resolved as Maven does, from the repository's
`maven-metadata.xml`: the highest version in the range. The result is pinned in the lock, so a
newer release inside the range changes nothing until the graph is resolved again.

## `provides`

When a selected package lists a coordinate in `provides` ([manifest](manifest.md#forks-and-provides)),
the artifact is replaced everywhere:

- requests of that coordinate, from any manifest and at any version, are dropped;
- every request excludes `group:artifact` (any classifier and extension). An exclusion on a
  direct dependency applies to its whole subtree, so the artifact is absent wherever it would
  appear transitively;
- what only the replaced artifact brought is gone with it. The package declares its own
  dependencies in its `ingot.toml`.

The artifact is never downloaded, so the fork and the published artifact never share a class
path. The core guarantees at most one provider per coordinate.

## Scopes

Each artifact gets an effective Maven scope, derived as Maven derives it:

| Class path | Scopes |
| :-- | :-- |
| `COMPILE` | `compile`, `provided` |
| `RUNTIME` | `compile`, `runtime` |
| `TEST` | `compile`, `provided`, `runtime`, `test` |

Transitive `test` and `provided` dependencies are not part of the graph, and transitive
optional dependencies are left out, as in Maven. A dependency of type `pom` is not a class path
entry; its own dependencies are. A `system` scope dependency (a file outside any repository)
cannot be pinned and fails the resolution: exclude it.

## Repositories

Maven Central (`https://repo.maven.apache.org/maven2/`) is always first. The root manifest adds
repositories, in order:

```toml
[maven-repositories]
central = "https://nexus.example.com/repository/maven-central/"   # replaces Central: a mirror or proxy
corp = { url = "https://maven.example.com/releases", groups = ["com.acme"] }
local-dev = { url = "http://127.0.0.1:8081/releases", allow-http = true }
```

- Only the root manifest's repositories are used. Repositories of dependency manifests and
  `<repositories>` in POMs are ignored, so a dependency cannot redirect where your artifacts come
  from.
- `groups` pins group ids to a repository: an artifact of `com.acme`, or of a group below it
  such as `com.acme.billing`, is requested from `corp` only, never from Central or another
  repository. Pin every private group: otherwise the first resolution and every version bump
  take a coordinate from the first repository that has it, and Central is first (dependency
  confusion; the locked SHA-256 protects only what is already locked). A group can be pinned to
  one repository only.
- Only `https`, unless the repository sets `allow-http = true`.
- A URL never carries credentials, a query or a fragment; the manifest parser refuses them.
- Checksums are verified and a mismatch or a missing checksum fails the resolution.
- `~/.m2/settings.xml`, its mirrors and its proxies are not read. HTTP proxies are not supported
  yet.

## Credentials

Credentials never go in `ingot.toml`, `ingot.lock` or a process argument. For a repository with
id `corp`, Ingot reads, first match wins:

1. The environment variables `INGOT_MAVEN_CORP_USERNAME` and `INGOT_MAVEN_CORP_PASSWORD`. The id
   is upper-cased and every character other than a letter or a digit becomes `_`
   (`my-repo` gives `INGOT_MAVEN_MY_REPO_USERNAME`). Set both or neither.
2. `$INGOT_HOME/maven/credentials.toml`, which must be readable by its owner only
   (`chmod 600`); otherwise the resolution fails before any request:

   ```toml
   [corp]
   username = "ci"
   password = "..."
   ```

Credentials are sent after the repository asks for them (HTTP Basic), and over `http` only to a
loopback address: a repository with `allow-http = true` on another host and credentials fails
before any request. A `401` or `403` answer names the variables to set. For token-based
registries such as GitHub Packages, use the token as the password.

## The lock

The Maven section of `ingot.lock` is additive ([lockfile.md](lockfile.md#maven-artifacts)):

```toml
lock-version = 1
inputs = "sha256:0d4e...7a91"
maven-inputs = "sha256:9f2c...41be"

[[package]]
# git packages, unchanged

[[maven]]
artifact = "com.fasterxml.jackson.core:jackson-databind"
version = "2.18.2"
scope = "compile"
repository = "central"
hash = "sha256:6e3a...c01d"
dependencies = ["com.fasterxml.jackson.core:jackson-annotations", "com.fasterxml.jackson.core:jackson-core"]
```

- `maven-inputs` digests the repositories (id, URL, pinned groups), the reconciled requests
  (coordinate, version, scope, in order), the provided coordinates and the `[[maven]]` entries
  themselves. A hand edit of an entry (an artifact added, downgraded or dropped) therefore never
  takes the fast path: the graph is resolved again, and `locked` fails on the difference.
- `repository` is the id of the repository that served the file, so a change of source shows
  in the diff.
- `hash` is the SHA-256 of the artifact's file, computed by Ingot, not the repository's SHA-1.
- A locked version whose file has another hash is always an error, whether the file came from
  the repository or from the local cache. The file is deleted. If the repository serves those
  bytes again, the released artifact was replaced: investigate, and accept it only by deleting
  the `[[maven]]` entry from the lock, so the change shows in review.
- With `locked`, any difference between the resolved graph and the lock fails, as
  `ingot lock --locked` does for git packages.

## Locked and offline builds

When `maven-inputs` matches the current requests and the locked entries, and the lock holds every request and every
dependency it names, the lock answers alone: Maven Resolver is not instantiated and no repository
is contacted. Each locked file is checked:

| File in `$INGOT_HOME/maven/repository` | Online | Offline |
| :-- | :-- | :-- |
| Present, verified before and unchanged | Used, no hashing | Used |
| Present, changed since it was verified (size, time or identity), or `verify` | Hashed; on a mismatch deleted and downloaded again | Hashed; a mismatch fails |
| Missing | That artifact alone is downloaded and checked | Fails |

Anything else resolves the graph again: a changed manifest, a repository change, a deleted lock
entry, or `refresh`. Repository metadata is read at most daily by Maven Resolver's update policy.

## The local repository

`$INGOT_HOME/maven/` holds:

```
$INGOT_HOME/maven/
├── repository/        Maven Resolver's local repository (maven2 layout): POMs, metadata, jars
├── verified/<key>     verification record of one jar: its hash, size, time and identity
└── credentials.toml   optional, private (see Credentials)
```

- `~/.m2/repository` is never used. Each Ingot home has its own repository, shared by every
  project and process on the machine that uses it (Maven Resolver's file locks coordinate them).
- Class path entries are the jars in `repository/`. Ingot makes them read-only once verified.
- `ingot store prune` does not touch `maven/` yet. Everything there is rebuilt from the lock and
  the repositories, so it can be deleted while no build runs.

## Using it from code

The standalone build (ING-16) calls the module after the core's lock:

```java
Workspace.LockResult git = workspace.lock(locked, true);
MavenResolution maven = new MavenResolver(ingotHome).lock(projectDir, git.resolution(),
        new MavenResolver.Options(locked, offline, refresh, verify));
List<Path> compile = maven.classpath(MavenScope.COMPILE);
List<Path> runtime = maven.classpath(MavenScope.RUNTIME);
List<Path> test = maven.classpath(MavenScope.TEST);
```

`resolve(resolution, lockfile, options)` does the same without writing `ingot.lock`. `ingot-build`
does exactly this, and the JVM distribution of the CLI carries both modules. The native image does not:
it hands the standalone commands to a JVM ([native image](native-image.md#what-runs-native-what-runs-on-a-jvm)).

## Annotation processors

In standalone mode the same module resolves the processor path of each package that declares
annotation processors ([ADR-0020](adr/0020-annotation-processors.md) rule 10): the declared
processors as the direct dependencies of their own graph, runtime scope, from the repositories
above, never mediated with the requests of this page (`MavenResolver.processorPath`). The jars are pinned in the
`[[processor]]` section of the lock ([lockfile.md](lockfile.md#annotation-processors)), not in
`[[maven]]`.

## Limits

- No BOM import in `ingot.toml`: a BOM that a POM imports applies, but the root cannot import one
  for its own requests. Declare the versions you need.
- No classifier or type in `maven:` requests; transitive classified artifacts work.
- No HTTP proxy, no `settings.xml` mirrors, no snapshot repositories.
- No size limit on a download ([security](security.md#maven-artifacts-in-standalone-mode)).
- A POM that is missing or cannot be read fails the resolution, where Maven only warns.
- A root cannot lower a version a package requires (MVS); update the package instead.
