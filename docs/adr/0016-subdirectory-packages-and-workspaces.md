# ADR 0016: Packages in repository subdirectories and workspaces

## Status

Accepted

## Date

2026-11-30

## Context

ADR-0002 identifies a package by its repository path and versions it by `vMAJOR.MINOR.PATCH`
tags, one package per repository. Monorepos publish several packages from one repository,
each released on its own schedule, and ADR-0002 rule 5 planned prefixed tags (`lib/v1.2.0`)
for them. Go modules solved the same problem: a module path includes the subdirectory, its
tags carry the subdirectory as a prefix, and `go.work` builds several modules of a checkout
together. Cargo workspaces resolve all members into one lock.

The pieces this touches: the content hash covers exactly what is built (ADR-0004), the lock
format is versioned and read by older Ingot releases, `ingot.model/1` only grows (ADR-0006),
the bridges map a package path to a module coordinate, the mirror, the tag listing and the
freshness record are kept per repository URL (ING-29, ING-41), and settled packages are
decided per package (ING-40).

## Decision

### Identity

1. A package in a subdirectory is identified by its repository path followed by the
   subdirectory, as in Go: `github.com/acme/mono/lib` is the package in `lib` of
   `github.com/acme/mono`. The manifest names the subdirectory explicitly:

   ```toml
   "github.com/acme/mono/lib" = { version = "1.2.0", path = "lib" }
   ```

   The key must end with `/<path>`; what precedes it is the repository path, whose default URL
   is `https://github.com/acme/mono.git`. Without `path`, the whole key is the repository, as
   before. Ingot never probes a host to find where the repository ends: a path such as
   `gitlab.com/group/sub/lib` is a valid repository on hosts with nested groups, and probing
   would add a network call to every resolution and make identity depend on a host's answer.
2. One package path has one source: the same URL and the same subdirectory wherever it is
   required. A manifest that reads the path from another subdirectory, or from the root, is
   an error that names both.
3. A `path` is relative and made of segments of letters, digits, `.`, `_` and `-`, never `.`
   or `..`. It is checked in manifests, in `[workspace]` and in `ingot.lock`, so no path can
   name a directory outside the repository.

### Versions

4. The versions of the package in `lib` are the tags `lib/vMAJOR.MINOR.PATCH`; the root
   package keeps `vMAJOR.MINOR.PATCH`. Each package sees only the tags with its own prefix: the
   root never sees `lib/v2.0.0`, and `lib` never sees `v2.0.0`. A `tag` requirement is written
   with the prefix (`{ tag = "lib/v1.2.0", path = "lib" }`).
5. Go's major-version subdirectories (`/v2`) are not supported. Ingot keeps one major per
   identity on the class path (ADR-0002 rule 3, ADR-0003), and a `/v2` identity would put two
   majors of one library on it under different names. A directory named `v2` is an ordinary
   subdirectory with tags `v2/vMAJOR.MINOR.PATCH`.
6. Packages of one repository share one mirror and one tag listing per command: the listing
   (`git ls-remote`, or the fetch that creates the mirror) is kept per URL, and each package
   keeps the tags with its prefix. Three packages of one repository cost one host read, as one
   package does.

### Content hash

7. The tree of a package in a subdirectory is that subdirectory only, with paths relative to
   it: `lib/ingot.toml` is the package's `ingot.toml`. The content hash (ADR-0004) covers that
   tree, so it covers exactly what is built. A file outside the subdirectory is never fetched
   into the tree, and a symbolic link in the subdirectory that points outside it (an absolute
   target, or one whose `..` segments leave it) fails the command: the build could otherwise
   read a file the hash does not cover. Links that stay inside are kept.

   Amended 2026-11-30 (ING-45): the refusal applies to every package, at the root of its
   repository too, and a target that climbs with `..` after a name is refused even when it
   looks inside ([Amendment (ING-45)](#amendment-ing-45), item 4).

### Lock and model

8. A lock entry of a package in a subdirectory gains `subdir = "lib"`, after `source`. Every
   other entry is written byte for byte as before, the inputs digest of a manifest without
   `path` is unchanged, and `lock-version` stays `1`: a project without subdirectory packages
   keeps its lock and its fast path across the upgrade. Ingot 0.6 and earlier refuse a lock that has a
   `subdir` field (unknown keys are errors), which is the right outcome: it cannot build such
   a package, and refusing is better than hashing the wrong tree.
9. `ingot.model/1` gains, additively, `packages[].subdir` (absent for a root package) and a
   top-level `members` list (absent without `[workspace]`).
10. The module coordinate stays derived from the package path, which now includes the
    subdirectory: `github.com/acme/mono/lib` is `github.com.acme.mono:lib`, distinct from the
    root package `github.com.acme:mono`. Source trees (`INGOT_HOME/src`), bundle directories
    (`<package path>@<version>`), verification records and compiled output keys (ING-32) are
    all keyed by the package path, so they stay unique and need no new field.

### Workspaces

11. A root manifest may declare a workspace:

    ```toml
    [workspace]
    repository = "github.com/acme/mono"
    members = ["lib", "app"]
    ```

    `repository` is the repository path the members are published from: the member in `lib`
    is the package `github.com/acme/mono/lib`. It is explicit for the same reason as rule 1.
    The root keeps its `[package]` table. Members are distinct, safe, and never nested in one
    another. A member's manifest may not have `[workspace]`: nested workspaces are out of scope.
12. The members are resolved together: resolution starts from the root manifest's
    requirements plus every member's dependencies and dev-dependencies, and one `ingot.lock` at
    the root records the build list. Members are not in the lock; they are built from the
    workspace, like the root project.
13. Members depend on each other the way a consumer of the published packages does, by
    version and `path`. Inside the workspace such a requirement is satisfied by the member
    itself, whatever the version, as `go.work` does; nothing is fetched. Versionless
    requirements were rejected: a member's manifest is what consumers read at its tag, and a
    requirement without a version would be unresolvable for them.
14. A package resolved from git that requires a member is an error. The build would hold two
    copies of the member, one local and one from git, and the published one could not see local
    changes. The root requiring its own member is the same error.
15. The Gradle plugin makes each member a project of the build: the project the settings
    script already includes for the member's directory, or a new one named after the
    subdirectory (`:lib`, `:tools:cli`). `ingot("github.com/acme/mono/lib")` is that project,
    and the member's coordinate is substituted by it. The Maven extension points a dependency on
    a member's coordinate, with any version, at the module of the build whose directory is the
    member's, and fails with the fix when the build has no such module. Members keep their own
    build files: they are the repository's code, not dependencies (ADR-0014 applies to packages).
16. A workspace is consumed from another repository member by member: each member is a
    subdirectory package with its own prefixed tags. Publishing a member is tagging it:
    `git tag lib/v1.2.0 && git push origin lib/v1.2.0`.

### Interactions

17. Settled packages (ING-40) and the fast path (ING-27) apply per package: the lock entry must
    have the same URL and the same subdirectory, and the mirror's tags are filtered by prefix.
    `ingot outdated`, `ingot update` and the update hints read the prefixed tags of each package
    (ING-41); a freshness record keeps every version tag of a repository, with its prefix, so one
    host read serves all its packages. `ingot update` in a workspace rewrites the requirement in
    every manifest of the workspace that has it.
18. The language server completes versions and tags from the tags with the dependency's prefix
    and checks a workspace root's lock against the root and its members.
    Amended 2026-11-30 (ING-45): a member's manifest is checked against its workspace root's
    lock, and the lock action locks the root (amendment, item 2).

## Amendment (ING-45)

2026-11-30. Follow-ups of ING-21 and ING-42, settled before the contracts are declared stable
(issue #79). Each item is implemented or declined here.

### 1. `ingot ide sync` wires members and kinds (implemented)

Every member is an IntelliJ module (`.idea/ingot/members/<name>.iml`, its content root the
member's directory) and an Eclipse project (`.project`, `.classpath` and `.settings/` in the
member's directory). A dependency on a member is a module or project dependency, never a git
package. Kinds become scopes: IntelliJ `COMPILE` for `compile` and `optional`, `PROVIDED` for
`compile-only`, `RUNTIME` for `runtime-only`, `TEST` for dev-dependencies; an edge of a package or
a member is exported when its consumers see it (`compile`, `runtime-only`). JDT has no such
scopes and compiles the sources it links, so an Eclipse project links what its own compile needs
and leaves runtime-only dependencies out; the remaining gaps are documented
([ide-integration.md](../ide-integration.md#tier-2-projects-without-gradle-or-maven)). The sync
still renders `ingot.model/1` only (ADR-0006); the model is unchanged.

### 2. Commands in a member directory find the workspace (implemented)

A command run in a directory whose `ingot.toml` is listed as a member by the nearest ancestor
`ingot.toml` with `[workspace]` runs at that root, on its lock, and prints a note naming both.
`--no-workspace` keeps the member a project of its own: a member is also a package consumers
build alone, and its maintainer must be able to see that view. `ingot run` and `ingot package`
pick the member they were run in. `ingot init` and `ingot lsp` are not redirected; the language
server checks a member's buffer against the root's lock and locks the root. The search reads
manifests only, stops at the nearest workspace, and starts only from a directory with an
`ingot.toml`, so a project that is not a member behaves as before. Discovering the project from a
subdirectory without a manifest (Cargo's search) is a separate change for every project, not
only members, and is left out.

### 3. A git package that requires a member stays an error (declined)

Replacing the published member by the local one, as `go.work` does, was declined:

- Every package of the build list is compiled in the consuming build against its own build list
  (ADR-0017); compiled against a local member, a package's output no longer follows from content
  hashes, so the output cache (ING-32), the bridges' binary mode and cache directories (ING-33)
  would each need a second, uncacheable path.
- The lock would record a package whose dependency is not in the lock, and its build would
  depend on files of the checkout that no hash covers. The lock stays reproducible only for the
  workspace, while a consumer outside resolves the member from its tag: two builds of one lock
  entry would differ.
- MVS would stop seeing the package's requirement on the member, so the version the package was
  released against is no longer checked anywhere.
- The usual cause is a cycle between repositories, which the error exposes. The error now says
  how to break it: make the package a member too, or move what it uses into a package of its
  own. It can be revisited without a format change, as the risk below says.

### 4. Symbolic links in every package (implemented)

A git symbolic link is a blob with mode `120000` whose content is the target; the content hash
covers the target string, never the file it leads to. Rule 7 refused escaping links only in
subdirectory packages, so a root package could carry `res/key -> /home/you/.ssh/id_ed25519` and
a build would read a file of the consumer's machine that no hash covers.

1. No package may carry a link whose target is empty, absolute (a leading `/`, a drive `:` or a
   backslash), climbs above the package root, or climbs with `..` after a name (`a/../..`).
   The last is refused even when it looks inside: where `a/..` leads depends on whether `a` is
   itself a link, and following links to decide is the kind of check that goes wrong
   ([bundle.md](../bundle.md#symbolic-links)). A target that climbs only at its start and then
   descends (`../../shared/data.txt`) stays inside wherever the tree is written, by induction
   over the links it descends through, which obey the same rule.
2. The rule is checked on the git tree before anything is written, so a package is refused on
   every machine alike, and once more on the written tree before it is used: on a
   case-insensitive volume two paths of the tree (`A` and `a`) can fold into one, so a link can
   sit shallower than its path says; its real directory must be at least as deep as its target
   climbs.
3. Links that stay inside are kept and materialized as links. Refusing every link, as bundles
   do, was rejected for git trees: a survey of 30 large Java repositories (about 500,000 files)
   found 31 links in 7 of them, all inside their repository (documentation includes, test
   resources, `CLAUDE.md -> AGENTS.md`), and none would be refused by this rule as root
   packages. Bundles, vendored trees and cache directories keep refusing every link.
4. A lock that pins a package now refused fails with the package, commit, link and target, and
   no option accepts it: the remedy is a release without the link. Verification records written
   before this rule are not trusted (`ingot.verified/3` replaces `/1`), so every cached tree is
   checked once more on its first use after the upgrade. This is a behavior change for root
   packages, stated in the release notes ([security.md](../security.md#symbolic-links)).

5. Security review of this amendment (2026-11-30). Trees were written in git order with
   directories created through links, a pattern that predates it (0.5.0, 0.6.0). On a file
   system that folds case or Unicode normalization, a package carrying `A -> .` and a directory
   `a/` could fold that directory onto the link and write files outside `INGOT_HOME/src` before
   any check ran. Trees are now written with no name followed: two paths that fold into one are
   refused on every machine before anything is written, every directory on the way is created
   one name at a time and must be a real directory, regular files come first and links last,
   and the check of rule 2 still runs on the written tree. Trees imported from a cache directory
   are written the same way; a cache entry never stands for a tree on disk that holds a link,
   and an imported record is not trusted for such a tree. This is a security fix, stated as such
   in the release notes.
6. Workspace discovery (item 2) stops at the member's git repository root and finds nothing
   outside a repository, and ignores a root owned by another user or writable by everyone, so a
   planted manifest above a checkout cannot claim it. Members that are links are refused, and
   `ingot ide sync` never writes, lists or deletes through a link.

### 5. No virtual workspace root (declined)

A root without `[package]` would make `root` in `ingot.model/1` optional, which every
integration reads (name, Java release, directory), and change the manifest schema's required
table: a contract change for every consumer, for little gain. A root with no code of its own is
already expressible: a `[package]` without `src/` builds nothing itself and its members build
(standalone mode, the bridges). Revisit with data if that shape proves awkward.

## Consequences

### Positive

- Monorepos publish several packages, each at its own version, with no registry and no
  publishing step beyond a tag.
- Two packages of one repository cost one host read and one mirror.
- The content hash still covers exactly what is built, so vendoring, export and the store work
  unchanged.
- Existing locks, models and manifests are unchanged byte for byte.

### Negative

- The manifest repeats the subdirectory: once in the key, once in `path`.
- Tags of a monorepo multiply (`lib/v1.2.0`, `app/v0.3.0`), and every package's listing reads
  all of them.
- A subdirectory package cannot use files outside its subdirectory, such as a shared license or
  a `buildSrc`; it must carry what it builds.
- A lock with a subdirectory package cannot be read by Ingot 0.6 or earlier.

### Risks

- A monorepo renames a subdirectory: the identity changes, as for a repository rename
  (ADR-0002). Mitigation: the same future `[replace]` table.
- A package from git depends on a member of the workspace that consumes it (a cycle between
  repositories). Mitigation: a clear error naming the package and the member and how to break
  the cycle; supporting it would need the local member to replace the published one in the
  whole graph, which can be added later without changing the format (declined for now in
  item 3 of the amendment).
- Commands run inside a member directory treat it as a standalone project with its own lock.
  Resolved by item 2 of the amendment: they find the workspace root, and `--no-workspace` keeps
  the old behavior.

## Alternatives Considered

- `"github.com/acme/mono" = { path = "lib" }`: the key would no longer be the identity, and
  two packages of one repository could not both be keys of one table.
- Probing the host (Go's `?go-get=1`) to find the repository: a network call per resolution and
  an identity that depends on the host's answer.
- A `[workspace]` without `repository`, inferring identities from the git remote: the remote is
  per clone and may be a fork or an SSH alias.
- Members depending on each other by `path` alone, without a version: unresolvable for
  consumers of the published member.
- Hashing the whole commit for a subdirectory package: two packages of one commit would share a
  hash, the hash would cover files that are not built, and every unrelated change in the
  monorepo would change every package's hash.

## References

- Tracking: [ING-21](https://github.com/romulofebasi/ingot/issues/21)
- [ADR-0002](./0002-package-identity-and-versions.md) (rule 5),
  [ADR-0004](./0004-lockfile-as-integrity-record.md),
  [ADR-0006](./0006-ingot-model-integration-contract.md),
  [ADR-0014](./0014-toml-manifests.md),
  [ADR-0015](./0015-freshness-without-phoning-home.md)
- [Manifest](../manifest.md#packages-in-subdirectories), [Lockfile](../lockfile.md), [Model](../model.md)
