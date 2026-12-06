# Architecture

This document describes how Ingot is built and why. Decisions are recorded in
[ADRs](adr/index.md); this page explains how they fit together.

## Goals and non-goals

Goals:

- A git repository and a semver tag are enough to publish a JVM library.
- Private repositories work with the developer's own git credentials.
- Resolution is deterministic and verifiable: same manifest and lock, same versions, same
  source bytes ([conditions](guarantees.md#4-reproducibility-of-resolution)).
- Existing Gradle and Maven projects adopt Ingot without changing build tools.
- Every IDE works, first through the build tools it already understands.

Non-goals:

- Replacing Maven Central. Published artifacts stay where they are and are passed through.
- A plugin system or build scripts. Ingot compiles declared sources; it does not run
  arbitrary build logic from dependencies ([ADR-0001](adr/0001-dependency-layer-bridge-first.md)).
- A hosted registry. The repository path is the identity ([ADR-0002](adr/0002-package-identity-and-versions.md)).

## System context

```mermaid
flowchart TB
    dev([Developer])
    ci([CI job])
    ide([IDE])

    subgraph ingot [Ingot]
        cli[ingot CLI]
        core[ingot-core]
        gp[Gradle settings plugin]
        mx[Maven core extension]
        lsp[ingot lsp]
    end

    git[(Git hosts<br/>GitHub, GitLab, Gitea,<br/>file:// for tests)]
    central[(Maven Central and<br/>company repositories)]

    dev --> cli
    dev --> ide
    ci --> cli
    ci --> gp
    ide --> gp
    ide --> mx
    ide --> lsp
    cli --> core
    gp --> core
    mx --> core
    lsp --> core
    core -->|system git| git
    gp -.->|maven: coordinates passed through| central
    mx -.-> central
```

Ingot resolves git packages. Maven coordinates declared in a manifest are handed to the
host build tool unchanged, so Gradle and Maven keep resolving them with their own
repositories, mirrors and proxies. In standalone mode, which has no host tool, the separate
`ingot-maven-resolver` module resolves them with Maven Resolver and pins each artifact by SHA-256
in `ingot.lock` ([maven-artifacts.md](maven-artifacts.md),
[ADR-0018](adr/0018-maven-artifacts-in-standalone-mode.md)); the core never does
([ADR-0009](adr/0009-usage-modes.md) rule 3).

## Modules

```mermaid
flowchart LR
    subgraph core [ingot-core: JDK only]
        manifest[manifest<br/>TOML subset parser]
        version[version<br/>SemVer, requirements]
        resolve[resolve<br/>MVS]
        source[source<br/>PackageSource SPI]
        gitsrc[source.git<br/>system git, mirrors]
        lock[lock<br/>ingot.lock]
        hash[hash<br/>content hash]
        model[model<br/>ingot.model/1]
        bundle[bundle<br/>vendored trees, provenance]
        store[store<br/>content-addressed files]
        build[build<br/>compile recipe, output cache]
    end
    cli[ingot-cli] --> core
    gradle[ingot-gradle-plugin] --> core
    maven[ingot-maven-extension] --> core
    lspmod[ingot-lsp<br/>v0.4.0] --> core
    mvnres[ingot-maven-resolver<br/>Maven Resolver] --> core
    buildmod[ingot-build<br/>standalone build] --> mvnres
    cli -.->|JVM distribution only| buildmod

    manifest --> version
    resolve --> source
    resolve --> manifest
    gitsrc -.implements.-> source
    lock --> hash
    model --> resolve
    bundle -.implements.-> source
    bundle --> hash
    gitsrc --> store
    build --> resolve
```

| Module | Responsibility | Depends on |
| :-- | :-- | :-- |
| `ingot-core` | Manifest, versions, resolution, git source, lockfile, content hash, model, store, compiled outputs | The JDK only; compiled for Java 17 so the bridges can load it ([ADR-0031](adr/0031-bridge-runtime-baseline.md)) |
| `ingot-cli` | Command-line entry point and output formatting; the JVM distribution also carries `ingot-build`, which the native image hands to a JVM | `ingot-core` (and `ingot-build` on the JVM) |
| `ingot-gradle-plugin` | Settings plugin that consumes packages as compiled jars (binary mode) or source projects | `ingot-core`, Gradle API |
| `ingot-maven-extension` | Core extension that adds packages as reactor modules, with a workspace reader | `ingot-core` (bundled in its jar), Maven API (provided) |
| `ingot-lsp` | Language server for `ingot.toml` (`ingot lsp`), with JSON-RPC on the JDK | `ingot-core` |
| `ingot-maven-resolver` | Resolves `maven:` coordinates for standalone mode, pins them by SHA-256 in `ingot.lock` ([maven-artifacts.md](maven-artifacts.md)) | `ingot-core`, Maven Resolver 2.0 with the Maven 3 model builder |
| `ingot-build` | Standalone build: `ingot build`, `test`, `run`, `package` with `javax.tools` in process, the JUnit Platform console launcher in a forked JVM, reproducible jars ([standalone.md](standalone.md)); the API model and diff of `ingot release` and `ingot api-diff` ([release.md](release.md#the-api-model)) | `ingot-core`, `ingot-maven-resolver` |
| `ingot-bench` | JMH microbenchmarks and git graph scenarios ([benchmarks.md](benchmarks.md)) | `ingot-core`, JMH |

`ingot-core` has **no third-party dependencies** ([ADR-0005](adr/0005-jdk-only-core-and-system-git.md)).
The content-addressed store (`br.com.febasi.ingot.store`, [store.md](store.md)) is part of it:
it needs only `java.nio.file`, and ADR-0013 (amended) keeps it in the core until a consumer
outside the core needs it on its own.
So is the compile recipe and output cache of binary mode (`br.com.febasi.ingot.output`,
[gradle-plugin.md](gradle-plugin.md#binary-mode)): it compiles with `javax.tools`, part of the
JDK, and `ingot store prune` in the core must know its entries (ADR-0013, amended by ING-32).
It is loaded inside Gradle and Maven class loaders, where a second copy of a TOML or
JSON library would conflict with the host's.

## Resolution

Resolution turns a root manifest into a **build list**: exactly one version per
package. It uses minimal version selection ([ADR-0003](adr/0003-minimal-version-selection.md)).

```mermaid
sequenceDiagram
    autonumber
    participant U as ingot lock
    participant R as Resolver (MVS)
    participant S as GitSource
    participant G as git
    participant L as Lockfile

    U->>R: resolve(root manifest)
    loop each (package, minimum) not yet visited
        R->>S: versions(package)
        S->>G: git ls-remote --tags url (or, without a mirror, the fetch that creates it)
        G-->>S: refs/tags/v1.4.0 a91f3c0 ...
        R->>S: manifest(package, 1.4.0)
        S->>G: git fetch --depth=1 a91f3c0 (only if missing) + git cat-file a91f3c0:ingot.toml
        G-->>S: manifest text
        S-->>R: dependencies of package@1.4.0
    end
    R-->>U: build list = max minimum per package
    U->>S: contentHash(package, commit)
    S->>G: git ls-tree -r + cat-file --batch
    U->>L: write sorted entries (version, tag, commit, hash)
```

The algorithm, in one paragraph: start from the root requirements; for every
(package, version) pair reached, read that version's manifest and add its requirements;
the build list holds, for each package, the highest version that any reached manifest
required. Major versions are different identities on the class path, so a graph that
requires `1.x` and `2.x` of the same package is an error that shows both requirement
paths.

A repository may hold several packages, each in a subdirectory with its own `ingot.toml` and
its own tags (`lib/v1.2.0`), and a [workspace](manifest.md#workspace) resolves the root and its
member subdirectories together ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)).
For resolution a package in a subdirectory is an ordinary package: its identity is the
repository path plus the subdirectory, its versions are the tags with its prefix, and its tree
is the subdirectory. Packages of one repository share the mirror and the tag listing of its
URL; the `PackageRef` the resolver passes to the source carries the subdirectory. Workspace
members are added to the root requirements and never resolved from git.

MVS never picks "the latest tag". It picks the highest version **someone asked for**.
Upgrading is an explicit act ([`ingot update`](freshness.md)) that edits a manifest, so a
new upstream release can never change a build by itself.

### Parallel resolution

The traversal is breadth first and reads one level of the requirement graph at a time. For
each level, the manifests of the newly reached versions are read in parallel, then the tags
of every package those manifests require are listed in parallel (one `ls-remote`, or one
fetch for a repository without a mirror, per URL), and the next level follows. After
resolution, trees are materialized and hashed in parallel, and `fetch`, the lock fast path
and `--verify` do the same per locked package. A cold resolution costs one git connection
per repository ([minimal fetch](#minimal-fetch)).

Without a lock (a cold cache, or `--refresh`) and with more than one job, the reads are
pipelined (ING-56): the tags of a package are listed as soon as some manifest requires it,
and the manifest of a required version is read as soon as its tags are listed, without
waiting for the rest of its level. A fetch that finishes early therefore lets the next
level's fetches start while slower fetches of its own level are still running, instead of
leaving jobs idle at the end of every level. The traversal itself is unchanged: it still
takes each result level by level, in sequential order, and only waits less, because the
result is usually ready (`Prefetch` in the core). The reads started ahead follow the same
requirements the traversal follows, except those it never reads (a package pinned by a root
`rev`, a workspace member, a `rev` outside the root, a package already seen from another
source); a read the traversal never reaches, because it stopped at an error first, is
cancelled when resolution ends. With a lock, which repositories are read from their hosts
depends on what earlier levels read ([settled packages](lockfile.md#settled-packages)), so
that resolution is not pipelined; it is mostly local work.

Given an existing lock, a repository whose package the lock still settles is listed from
its mirror instead of its host, and its manifests and tree are read from the mirror
([settled packages](lockfile.md#settled-packages), ING-40). The decision is made per
repository and level before the level's work starts, from the lock, the mirror and what
earlier levels read, so it never depends on timing. After a manifest change only the
packages the change touches cost round trips. `--refresh` passes no lock and reads every
package from its host.

Parallel work goes through `Parallel` in the core: one thread per repository URL,
and a semaphore per host that admits at most `INGOT_JOBS` items at once (default 8). Each
running item holds one git process and, over SSH or HTTPS, one connection to its host, so
the bound protects the host rather than the local CPU. 8 stays below the 10 unauthenticated
connections at which a default OpenSSH server (`MaxStartups 10:30:100`) starts dropping new
ones, and below the 32 connections `git daemon` allows by default; the measurements behind
keeping it are in [benchmarks.md](benchmarks.md#per-host-jobs). Reads started ahead of their
level take the same permits. The [reader](#reading-mirrors) of each mirror stays open
between reads and only works for an item that holds a permit. `INGOT_JOBS=1` runs
everything sequentially, without pipelining.

Every thread the core starts, for parallel items and for the pipes of git processes, comes
from one factory, `parallel.Threads` ([ADR-0031](adr/0031-bridge-runtime-baseline.md)):
virtual threads on Java 24 and newer, daemon platform threads below, never a fixed pool (an
item can start reads ahead and wait for them). The core runs inside Gradle's and Maven's JVM,
and before Java 24 a virtual thread that blocks under a monitor pins its carrier, so the core
starts no virtual thread there. `-Dingot.threads=virtual` or `platform` overrides the choice;
the pinning check uses it to run the virtual path on Java 21.

Nothing observable depends on the scheduling:

- Work for one URL runs in order on one thread, so a `PackageSource` never sees two calls
  for the same repository at once, and the first caller of a URL lists its tags and does
  any fetch. Reads started ahead keep the first part: works of one URL never overlap.
- Results are consumed in the order a sequential traversal produces them. The build list,
  the requirement paths in a conflict, `ingot.lock` and `ingot.model/1` are the same at any
  `INGOT_JOBS`.
- Warnings raised inside a parallel item are held and printed when the traversal reaches
  that item, so they appear in sequential order. A read started ahead holds its warnings
  until the traversal takes its result; the listing a repository's packages share reports
  its warnings with whichever of them the traversal takes first.
- The error reported is the one a sequential run meets first, even when a later item
  failed earlier in time. Once it is known, the items still running are interrupted (their
  git processes and helpers are killed) and the command waits for them to end before it
  fails.

## Integrity

| Threat | Defense |
| :-- | :-- |
| A tag is moved to another commit | The lock stores the commit; verification fails and names both commits when the host is read (the fast path does not read it) |
| History is rewritten under the same commit id | The lock stores a SHA-256 content hash computed from file contents, not from git object ids |
| A mirror or cache is tampered with | The hash is recomputed when sources are materialized; a tree already verified is trusted from its record until `--verify` ([guarantees](guarantees.md#9-integrity-of-the-local-store-and-cache)) |
| A Maven repository replaces a released artifact (standalone mode) | The lock stores the SHA-256 of every artifact; a different file fails and is deleted ([maven-artifacts.md](maven-artifacts.md#the-lock)) |
| A dependency runs code at build time | Ingot packages have no build scripts; annotation processors run only when the root manifest allows each one per package, with jars pinned in the lock ([ADR-0020](adr/0020-annotation-processors.md)) |

The content hash is computed over the tree at the commit:
`sha256( for each file sorted by path: path + "\0" + hex(sha256(content)) + "\n" )`.
It does not depend on git's object format, so a SHA-256 git repository, a vendored
copy and an exported bundle produce the same value. See [lockfile.md](lockfile.md).

## Caches

```
$INGOT_HOME (default ~/.ingot)
├── git/
│   ├── <sha256(url)[0:16]>.git      bare, shallow mirror, one per repository URL, shared by its packages

│   ├── <sha256(url)[0:16]>.git.lock lock file of that mirror (never deleted)
│   ├── template/                    the empty repository new mirrors are copied from (ING-56)
│   └── template.lock                its lock file
├── store/
│   ├── sha256/<2>/<62>              every file once, named by the SHA-256 of its content
│   └── tmp/                         entries being written
├── src/
│   └── <path>@<version>-<commit[0:12]>/   read-only source tree, each file a clone, hard link or copy;
│                                    for a package in a subdirectory, that subdirectory only
├── verified/
│   └── <key>                        verification record of one tree (path, commit, hash)
├── projects/
│   └── <key>                        a project that uses this home, for `ingot store prune`
├── freshness/
│   ├── <sha256(url)[0:16]>          the tags a host had at its last read, and when (docs/freshness.md)
│   └── hinted/<key>                 when the update hint was last shown for a project
├── build/
│   ├── <sha256 of the compile inputs>/   one compiled package: jar, sources jar, POM, module metadata
│   └── tmp/                         outputs being written
└── maven/                           standalone mode only (ingot-maven-resolver, docs/maven-artifacts.md)
    ├── repository/                  Maven Resolver's local repository, maven2 layout; never ~/.m2
    ├── verified/<key>               verification record of one jar against its locked SHA-256
    └── credentials.toml             optional repository credentials, private to the user
```

Trees are extracted from the mirror into the content-addressed store
([ADR-0012](adr/0012-global-content-addressed-store.md), [store.md](store.md)): each file is
written once under its SHA-256, the digest the content hash is built from, and the tree file
is a copy-on-write clone of that entry on APFS and a hard link to it on Linux file systems.
Elsewhere the tree holds a plain copy and no entry is kept, unless `INGOT_STORE_LINK` asks for
clones or hard links. The store saves disk
across versions of a package (most files do not change between releases) and across
packages; it does not make extraction faster. `ingot store prune` removes the trees and
entries no lock on the machine references; the projects that use a home register themselves
in `projects/` when they lock or fetch.
Compiled outputs of binary mode (ING-32) live in `build/`, one directory per compile key:
the JDK, the options and the commits and content hashes of the package and everything it
compiles against ([store.md](store.md#compiled-outputs)). They are written once per machine,
renamed into place like store entries, and pruned with the trees they were compiled from.

A [cache directory](cache.md) (ING-33) carries trees and compiled outputs to a clean machine:
`ingot store import` checks every source file against `ingot.lock`, writes the trees into `src/`
through the store with a verification record marked as imported, which is trusted without a
mirror, and imports compiled outputs only on request.

Mirrors make repeated resolution offline-capable: with a mirror in place, `ls-remote` is
attempted first and a network failure falls back to the mirror's tags with a warning. Every
repository a command reads online is asked for its tags once, also for a `rev` requirement
and `ingot fetch --refresh`, and that is where moved tags are noticed. Its mirror is then
fetched only when it lacks a commit those tags name: a commit names its content for good, so
a cached one needs no second round trip. The mirror's own tags, used for the offline
fallback and for [settled packages](lockfile.md#settled-packages), are as fresh as the
fetches that wrote them. When `ingot.lock` matches
the manifest and the mirrors hold every locked commit, commands skip the network
entirely ([lock fast path](lockfile.md#the-fast-path)); when the manifest changed, only the
packages the change touches are read from their hosts
([settled packages](lockfile.md#settled-packages)). A tree is hashed once when it is
written or checked and the result is recorded under `verified/`; later commands trust the
record and read no file of the tree until `--verify` asks
([verify once](lockfile.md#verify-once)). Source trees are never modified in place. Bridges write their build outputs outside `src/`.

Several processes may share one `$INGOT_HOME` at once: two `ingot` commands, a Gradle build
and the language server, or parallel CI jobs on one machine. The cache stays consistent
because nothing is ever written in place:

- Creating a mirror or fetching into it holds an exclusive operating system lock on its
  `.lock` file, taken by polling `tryLock` (blocking POSIX locks can report a false deadlock
  between multithreaded processes). Threads of one JVM take an in-process lock first,
  because the JVM holds file locks per process. The kernel releases the lock when a process
  dies, so there is no stale lock to clean up, and the file is never deleted, so two
  processes can never lock different files.
- A new mirror is built in a temporary directory next to it and renamed into place, so a
  mirror that exists is complete. A temporary directory left by a process that died is
  removed by the next process that creates that mirror, under its lock.
- Reading a mirror takes no lock: git writes objects before the refs that name them and
  replaces refs by rename, so readers see the old or the new state, never a partial one.
- Source trees and verification records are written to temporary names and renamed. When
  two processes write the same tree, the second rename fails, the first tree stays, and
  its content is verified on next use.
- Store entries are written to a temporary name in `store/tmp/` and renamed into place
  without a lock. Writers of one entry write the same bytes; a reused entry is compared with
  the bytes from git before it is cloned or linked, and deleting an entry never changes a tree
  ([store.md](store.md#concurrency)).

### Minimal fetch

A mirror holds the snapshots Ingot reads, not the history between them (ING-29). Network
cost is counted in round trips per repository, since resolution waits on them level by
level, and in objects transferred:

| Situation | git commands that reach the host | What is transferred |
| :-- | :-- | :-- |
| No mirror yet | One `git fetch --depth=1 --porcelain url +refs/tags/*:refs/tags/*` into a new mirror; the tags are read from what it reports, with no `ls-remote` | Every tag and the commit and tree it names, no history and no branches |
| Mirror holds every commit the tags name | One `git ls-remote --tags` | The tag list |
| A tagged commit is missing (a new release) | `ls-remote`, then `git fetch --depth=1 url +<commit>:refs/tags/<tag>` | That commit and its tree only, with objects the mirror already has left out |
| A `rev` commit | `ls-remote`, then, unless a branch or tag in the mirror already reaches it, every branch and tag with full history (`--unshallow`), as Ingot 0.2 fetched | The history of the repository's branches and tags |

- Fetching by commit id skips the request that lists refs, so it costs one round trip less
  than fetching by name. Protocol v2, the default since git 2.26, serves any commit the host
  has; protocol v0 (`protocol.version=0` in the user's configuration, or an old server)
  serves a commit a tag advertises. Only a commit that a tag of the same repository names,
  as `ls-remote` just reported it, is fetched by id.
- A `rev` commit is never fetched by id. Hosts that share object storage between forks
  (GitHub) serve any fork's commit by id through the parent repository, so a commit that
  only an attacker's fork holds would resolve under the parent's URL, which is what the
  manifest, the lock and a reviewer see. A `rev` must be reachable from a branch or tag the
  host advertises for that repository, as in Ingot 0.2: the mirror's branches and tags are
  checked with `git for-each-ref --contains`, and when none reaches the commit (a shallow
  mirror, or a commit cached without its branch) every branch and tag is fetched with full
  history and checked again. A commit still unreachable is refused, whether the host served
  it or it was already in the mirror. Refs Ingot writes for itself never count.
- A repository without tags (pinned by `rev` only) gets an empty mirror: the shallow fetch of
  no tags fails without a message, so Ingot lists the tags to tell it from an unreachable
  host, at the cost of one extra request on that path only.
- A commit fetched alone is kept under its tag names, so it stays reachable and is never
  removed by `git gc`.
- A new mirror is a copy of `git/template`, an empty bare repository that `git init --bare
  --template=` writes once per home, with the configuration git chooses for that file
  system and no sample hooks. The fetch that fills it reports the tags it wrote
  (`--porcelain`, git 2.41); annotated tags are peeled through the mirror's
  [reader](#reading-mirrors), as `ls-remote` peels them. With an older git, which refuses
  `--porcelain`, the fetch runs again without it and the tags are listed with
  `git for-each-ref`, once per command that meets the old git. The creating fetch skips git's
  automatic maintenance (`--no-auto-maintenance`): a new mirror holds one pack and nothing
  to maintain, and the check would start one more process. Later fetches keep it, so a
  mirror that collects packs over many releases is still repacked.
- Creating a mirror therefore starts one git process, the fetch, where it started three
  (`init`, `fetch`, `for-each-ref`) before ING-56.
- `--depth=1` leaves the tree of each fetched commit complete, so the content hash
  ([ADR-0004](adr/0004-lockfile-as-integrity-record.md)) is computed exactly as before, and the
  same commit hashes the same through a shallow mirror, a complete one or a vendored copy.
- Partial clone (`--filter=blob:none`) is not used. Every package in a build list is
  materialized and hashed, so its blobs are needed anyway, and fetching them lazily would add
  one connection per manifest and per tree. A promisor mirror would also contact the host
  from commands that must stay offline (the lock fast path, `--verify`).
- Manifests are read from the fetched snapshot. `git archive --remote` is refused by the
  largest hosts and a single-file fetch needs partial clone, so neither saves a round trip.
- Ingot does not set `protocol.version`; it honors the user's git configuration like
  everything else ([credentials](#credentials)). Protocol v0 lists tags one round trip
  faster, but it advertises every ref of the repository (on some hosts, every pull request),
  which v2 restricts to `refs/tags/`.
- A mirror written by Ingot 0.2 (complete, with branches) keeps working unchanged: it is
  listed with `ls-remote`, and a tagged commit it lacks is fetched alone into it. Nothing is
  migrated.

### Reading mirrors

Everything a command reads from a mirror, commit checks, manifests, trees and files, goes
through one `git cat-file --batch` process per mirror (ING-56), opened on the first read and
kept for the whole command: the command opens a session of its source (`PackageSource.session()`)
around resolution and materialization, and closing the last session closes every reader.
Before ING-56 each read started its own process: a cold resolution started about 9 git
processes per repository (`init`, `fetch`, `for-each-ref`, `ls-tree` and about five
`cat-file`), and now 2 (`fetch` and the reader), with one `git init` per home. A tree is read
directory by directory from the raw tree objects, one request per directory with
subdirectories, then every file in one request; files, modes and the order are those
`git ls-tree -r` lists, so the content hash does not change.

- A reader answers one request at a time; callers of one mirror take turns. Requests are
  written while answers are read, so a large request cannot fill both pipes and stall.
- git looks for an object it does not find once more after scanning the mirror's packs
  again, so a reader sees objects fetched after it started. After a fetch into a mirror its
  reader is closed anyway, and the next read starts a new one.
- A reader is closed on every path: by the session, by the next read after it broke, or when
  the call that started it returns, for a read outside any session. Closing ends git's
  input, so git exits, and kills it if it has not exited shortly after.
- A read interrupted by a cancelled batch kills its reader at once (a pipe read cannot be
  interrupted any other way), and the next read of that mirror starts a new one.
- Object names are written to git's input, never to its arguments, and must not contain a
  line break.

## Vendored trees and bundles

A **bundle** is a directory of locked package trees with an `ingot.provenance` record
([bundle.md](bundle.md)). `ingot vendor` writes one into `vendor/ingot/` of the project
([vendor.md](vendor.md)); `ingot fetch --export` writes one for a job without the libraries' git credentials, which
checks it and copies it into `.ingot/import/` with `ingot fetch --import`
([trusted-export.md](trusted-export.md)). When a bundle matches `ingot.lock`, the `Workspace` puts a
`BundleSource` in front of the git source: locked commits are served from the bundle, after
every file was checked against the record and the record against the lock, and nothing
else is. Tags still come from the hosts, so resolution is unchanged; only the place the
locked bytes are read from moves. The bridges get this without code of their own, because
they run the same `Workspace`.

The bundle code lives in the core (`br.com.febasi.ingot.bundle`): it needs only the JDK
and the content hash, and no git. ADR-0013 planned to split the git source into
`ingot-git` when a second source arrived; that move is left to its own change, so it is
not mixed with new behavior.

## Usage modes

[ADR-0009](adr/0009-usage-modes.md) defines how far a project hands its build to Ingot:

| Mode | Who compiles | Default for |
| :-- | :-- | :-- |
| Bridge | Gradle or Maven, git packages as source projects | Existing projects |
| Hybrid | Gradle or Maven, consuming jars Ingot compiled once per machine | Speed without migrating |
| Standalone (opt-in) | `ingot build`, `test`, `run`, `package` | Projects without custom build logic |

The Maven extension uses bridge mode; the Gradle plugin defaults to hybrid (binary mode) and
builds a package from source with `ingot { source("<path>") }` or all of them with
`ingot { mode = "source" }` ([Gradle plugin](gradle-plugin.md)).

## Performance

Speed is measured, not asserted. [ADR-0011](adr/0011-performance-budgets-and-benchmarking.md)
sets the budgets and the continuous benchmarks; the work that meets them is architectural
first (lock fast path, parallel resolution, minimal fetch, verify once, the store), and the
implementation language is reviewed against the same numbers
([ADR-0010](adr/0010-implementation-language.md)). The harness, the method and the v0.2.0
baseline are in [benchmarks.md](benchmarks.md).

## Credentials

Ingot runs the system `git` with `GIT_TERMINAL_PROMPT=0`. Everything a developer has
configured keeps working: SSH agents, credential helpers (`gh auth setup-git`, the macOS
keychain, Git Credential Manager), `url.<base>.insteadOf` rewrites and proxies.
Ingot never reads, stores or logs a git credential (Maven repository credentials of
standalone mode are the exception, [security.md](security.md#maven-artifacts-in-standalone-mode)). When git reports an authentication
failure, Ingot explains how to configure one. In CI, vendoring and the trusted export flow
([ADR-0008](adr/0008-private-libraries-vendor-and-export.md)) keep credentials out of
pull-request jobs.

Maven repositories in standalone mode are the one place Ingot itself handles a credential: it
reads `INGOT_MAVEN_<ID>_USERNAME` and `_PASSWORD`, or a private
`$INGOT_HOME/maven/credentials.toml`, and hands them to Maven Resolver in process, never in a
URL, an argument, the manifest or the lock ([maven-artifacts.md](maven-artifacts.md#credentials)).

## The integration contract

Every consumer of resolution reads one document, `ingot.model/1`
([ADR-0006](adr/0006-ingot-model-integration-contract.md), [model.md](model.md)):

```mermaid
flowchart LR
    core[ingot-core] -->|ingot model --json| model{{ingot.model/1}}
    model --> gp[Gradle plugin:<br/>synthesized java-library projects]
    model --> mx[Maven extension:<br/>synthesized reactor modules,<br/>workspace reader]
    model --> sync[ingot ide sync:<br/>.classpath, .iml]
    model --> lsp[ingot lsp:<br/>hover, diagnostics]
    model --> tools[Third-party tools,<br/>SBOM, dashboards]
```

The bridges run the core in process and use the same Java types; external tools run
`ingot model` and parse JSON. The schema is published in `schemas/` and grows
additively within `/1`.

## How a bridge builds a git dependency

The Gradle plugin is the first and most important integration ([gradle-plugin.md](gradle-plugin.md)):

```mermaid
flowchart TB
    s[settings.gradle.kts<br/>plugins id br.com.febasi.ingot] --> r[resolve ingot.toml with ingot-core]
    r --> f[materialize sources in ~/.ingot/src]
    f --> p["include(':ingot:money-java')<br/>projectDir = cached source<br/>buildDir = build/ingot/..."]
    p --> j[apply java-library,<br/>release from manifest,<br/>dependencies from the resolution graph]
    j --> sub[substitute the package coordinate<br/>and the Maven coordinates it provides]
    sub --> ide[IDE import: modules with sources,<br/>breakpoints, navigation]
```

Because each dependency is a real Gradle project, IntelliJ, Eclipse Buildship and the
VS Code Gradle extension show it as a module: go to definition lands in real source,
breakpoints work, and Gradle compiles it incrementally.

The Maven core extension does the same with Maven's means ([maven-extension.md](maven-extension.md)):

```mermaid
flowchart TB
    x[.mvn/extensions.xml<br/>ingot-maven-extension] --> r[afterSessionStart: resolve ingot.toml<br/>with ingot-core, before any POM is read]
    r --> w[write .ingot/maven/name/pom.xml<br/>sourceDirectory = cached source]
    w --> a[afterProjectsRead: add the modules<br/>in front of the reactor]
    a --> d[point dependencies on package and<br/>provided coordinates at the selected module]
    d --> wr[workspace reader: module outputs,<br/>relocation POMs for other versions]
```

Maven compiles each package with its own compiler plugin, in the same reactor as the
project, and never reads a POM the package ships.

## Source layout

```
ingot/
├── ingot-core/      resolution engine (JDK only)
├── ingot-cli/       the ingot command
├── ingot-gradle-plugin/  the Gradle settings plugin (bridge mode)
├── ingot-maven-extension/  the Maven core extension (bridge mode)
├── ingot-maven-resolver/   Maven artifacts for standalone mode (Maven Resolver)
├── ingot-build/     the standalone build: compile, test, run, package (docs/standalone.md)
├── ingot-bench/     benchmarks (scripts/bench.sh)
├── schemas/         JSON Schemas: ingot.toml, ingot.model/1
├── docs/            this documentation and the ADRs
└── scripts/         release, benchmarks, toolchain check, standards scripts
```
