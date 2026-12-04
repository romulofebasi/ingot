# Manifest reference: `ingot.toml`

Every Ingot package has an `ingot.toml` at its repository root, or at the root of its
subdirectory when one repository holds several packages
([packages in subdirectories](#packages-in-subdirectories)). The same file describes an
application that only consumes packages.

```toml
#:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json

[package]
name        = "money-java"
module      = "com.acme.money"
java        = "25"
description = "Money and currency arithmetic."
license     = "Apache-2.0"
provides    = ["maven:com.acme:money"]

[dependencies]
"github.com/acme/decimal-java" = "0.9.0"
"maven:org.slf4j:slf4j-api"    = "2.0.16"

[dev-dependencies]
"maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
```

A package has **no version field**. Its versions are its git tags.

The first line points schema-aware editors at
[`schemas/ingot.toml.schema.json`](../schemas/ingot.toml.schema.json), which gives
completion, hover documentation and validation for every key below. `ingot init`
writes it. See [IDE integration](ide-integration.md#tier-1-editing-ingottoml) for editor
setup.

## `[package]`

| Key | Required | Meaning |
| :-- | :-- | :-- |
| `name` | yes | Short name: lowercase letters, digits and `-`, starting with a letter. Used for display and generated project names. |
| `module` | no | JPMS module name, for example `com.acme.money`; each segment a Java identifier that is not a reserved word (`class`, `_`). When the package has no `module-info.java`, every jar Ingot compiles from it (binary mode, `ingot build`, prebuilt jars) names it as `Automatic-Module-Name`, so a modular consumer can `requires com.acme.money;`. With a `module-info.java` the module names itself and the manifest is unchanged. |
| `java` | no | Java release the package targets, as `javac --release`. Default `25`. |
| `description` | no | One sentence. |
| `license` | no | SPDX expression. |
| `transport` | no | Where this project may read its locked sources from besides git: `git` (default), `vendor` ([vendoring](vendor.md)) or `import` ([trusted export](trusted-export.md)). An explicit opt-in, so switching a project to vendored sources is a visible manifest change. Read from the root manifest only. |
| `main` | no | Fully qualified main class, for example `com.acme.Main`. `ingot run` starts it and `ingot build` writes it as `Main-Class` in the jar ([standalone mode](standalone.md)). Bridges ignore it. |
| `provides` | no | Maven coordinates (`maven:group:artifact`) this package replaces in a consumer's graph. Use it for a fork or for the source of a published artifact. See [Forks and `provides`](#forks-and-provides). |

Unknown keys are errors, so a typo never becomes a silently ignored setting.

## `[dependencies]` and `[dev-dependencies]`

`[dev-dependencies]` are used to compile and run the package's own tests. They are not
inherited by consumers.

A key is either a **package path** or a **Maven coordinate**.

### Package paths

A path is a host followed by at least two segments: `github.com/acme/money-java`,
`gitlab.com/group/sub/lib`, `git.example.com/team/lib`. The default git URL is
`https://<path>.git`.

| Value | Meaning |
| :-- | :-- |
| `"1.4.0"` | Minimum version 1.4.0 within major 1. The build uses the highest minimum anyone in the graph requires. |
| `{ version = "1.4.0" }` | Same as above. |
| `{ tag = "v1.4.0" }` | Same requirement, spelled as the tag. The tag must be a semver tag. |
| `{ rev = "a91f3c0e..." }` | A full 40 or 64 character commit, reachable from a branch or tag of that repository; a commit that only a fork holds is refused, even when the host serves it through this URL. Only allowed in the root manifest, for validating an unreleased change; replace it with a version before release. |
| `{ version = "1.4.0", git = "git@github.com:acme/money-java.git" }` | Override the URL. Any key also accepts `git`. The value must be an `https://`, `ssh://`, `git://` or `file://` URL, the scp-like `user@host:path`, or an absolute path; anything git could read as an option or a remote helper is refused, and so is a user, password or token in any URL but `ssh://` and `user@host:path` ([git URLs](security.md#git-urls)). |
| `{ version = "1.2.0", path = "lib" }` | The package in the subdirectory `lib` of the repository. The key ends with `/lib`. Any form also accepts `path`. See [packages in subdirectories](#packages-in-subdirectories). |
| `{ version = "4.0.0", kind = "compile-only" }`, `{ version = "2.0.0", optional = true }` | How the dependency reaches class paths and consumers. Any form also accepts `kind` and `optional`. See [dependency kinds](#dependency-kinds). |

Versions are written without the `v`; tags are `vMAJOR.MINOR.PATCH` with an optional
pre-release (`v1.5.0-rc.1`). A pre-release is only selected when a manifest asks for it
explicitly.

To use SSH for every GitHub repository instead of HTTPS, configure git once; Ingot uses
your git configuration unchanged:

```console
$ git config --global url."git@github.com:".insteadOf "https://github.com/"
```

### Packages in subdirectories

One repository can publish several packages, each in its own subdirectory with its own
`ingot.toml` ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)). The package path
is the repository path followed by the subdirectory, and `path` names the subdirectory:

```toml
[package]
name = "billing"

[dependencies]
"github.com/acme/mono/lib"   = { version = "1.2.0", path = "lib" }
"github.com/acme/mono/tools" = { tag = "tools/v0.3.0", path = "tools" }
"github.com/acme/mono"       = "2.0.0"
```

- The key must end with `/<path>`; what precedes it is the repository, fetched from
  `https://github.com/acme/mono.git` unless `git` says otherwise. Ingot never asks a host
  where a repository ends.
- The versions of the package in `lib` are the tags `lib/vMAJOR.MINOR.PATCH`. The package at
  the repository root keeps `vMAJOR.MINOR.PATCH`. Each package sees only its own tags, so the
  three packages above resolve at independent versions. A `tag` requirement includes the
  prefix.
- Only the subdirectory is fetched into the package's tree, hashed and built. A file outside
  it is not part of the package, and a symbolic link that points outside it fails the command,
  as it does in any package ([symbolic links](security.md#symbolic-links)).
- `path` is relative: segments of letters, digits, `.`, `_` and `-`, never `.` or `..`.
- Packages of one repository share one mirror and one host read per command.
- Go's major-version subdirectories (`/v2`) have no special meaning: a new major is a new tag
  of the same package (ADR-0016).

To release the package in `lib`, tag the commit with the prefix and push the tag:

```console
$ git tag lib/v1.2.0
$ git push origin lib/v1.2.0
```

### Maven coordinates

`"maven:group:artifact" = "version"` declares a published artifact. Ingot records it in
the model and hands it to Gradle or Maven, which resolve it with their usual
repositories. The version is passed as written, so a range or a BOM-managed version
follows the host tool's rules. `{ version = "...", kind = "...", optional = ... }` is the same
with a [kind](#dependency-kinds).

### Dependency kinds

By default a dependency is compiled against, run with, and inherited by consumers for both.
`kind` and `optional` say otherwise, for package paths and Maven coordinates alike
([ADR-0017](adr/0017-dependency-kinds.md)):

```toml
[package]
name = "web-lib"

[dependencies]
"github.com/acme/money-java"                = "1.4.0"
"github.com/acme/servlet-api"               = { version = "4.0.0", kind = "compile-only" }
"github.com/acme/log-binding"               = { version = "1.0.0", kind = "runtime-only" }
"github.com/acme/metrics-adapter"           = { version = "2.0.0", optional = true }
"maven:jakarta.servlet:jakarta.servlet-api" = { version = "6.1.0", kind = "compile-only" }
"maven:org.slf4j:slf4j-simple"              = { version = "2.0.16", kind = "runtime-only" }
```

| Spelling | The package compiles against it | The package runs with it | Consumers compile against it | Consumers run with it | Use it for |
| :-- | :-- | :-- | :-- | :-- | :-- |
| `kind = "compile"` (the default) | yes | yes | yes | yes | Everything else |
| `kind = "compile-only"` | yes | no; its tests do | no | no | An API the runtime provides: a servlet container, an application server |
| `kind = "runtime-only"` | no | yes | no | yes | A logging binding, a JDBC driver |
| `optional = true` | yes | yes | no | no | An integration consumers enable by declaring the same dependency themselves |

- `optional = true` applies to `compile` dependencies only. A compile-only dependency is never
  inherited already, and an optional runtime-only one would reach no class path of a
  consumer.
- `[dev-dependencies]` accept neither key: they are never inherited, and they are on the test
  compile and test runtime class paths.
- **Every kind is resolved and locked.** The kind decides which class paths a package is on,
  never which version is selected: a package is compiled in the build that consumes it, so
  what it compiles against is part of that build. A compile-only requirement on
  `servlet-api 4.1.0` raises a consumer's own `4.0.0` requirement to `4.1.0`, the version the
  package was compiled against. `ingot.lock` records no kind, and changing a kind does not
  make the lock out of date.
- **A class path is a union.** A package reached through any edge that qualifies is on it: a
  consumer whose dependency needs a package at run time runs with it, whatever kind the
  consumer gave it.
- In the Gradle and Maven bridges, the root manifest's kinds do not change your own build:
  declare its dependencies in `build.gradle.kts` or `pom.xml` with the configurations or
  scopes you want. They apply when the root is consumed as a package. The kinds of packages
  become Gradle configurations and variants ([Gradle plugin](gradle-plugin.md#dependency-kinds))
  and Maven scopes ([Maven extension](maven-extension.md#dependency-kinds)).
- Ingot 0.6 and earlier reject `kind` and `optional`; a package that uses them needs consumers
  on Ingot 0.7 or newer.

In standalone mode there is no host tool: `ingot-maven-resolver` resolves the coordinates with
Maven's semantics from the repositories of [`[maven-repositories]`](#maven-repositories) and pins
each artifact in `ingot.lock`. There the version must be exact (no range, no snapshot), and the
highest version any manifest of the build list requests wins
([Maven artifacts in standalone mode](maven-artifacts.md)).

### Forks and `provides`

When a package selected in the build list lists a coordinate in `provides`, every
`maven:` dependency on that coordinate in the graph, from the root or from any package and
with any version, is satisfied by the package instead. The coordinate is no longer handed
to the host build tool, so the fork and the published artifact never share a class path.
Bridges substitute the coordinate by the package's source project.

Resolution fails with an error that names the packages involved when two packages of the
build list provide the same coordinate, or when a package provides a coordinate that its
own `[dependencies]` also require. `provides` of the root manifest has no effect on the
root's own build; it applies when the package is consumed by another project.

A `maven:` dependency on a provided coordinate keeps its [kind](#dependency-kinds): it is an
edge to the providing package with that kind. When the same manifest also requires that
package by its path, the two kinds must be equal, or one must be `compile`, which wins;
otherwise resolution fails and names both.

In standalone mode the provided artifact is also excluded from every transitive Maven dependency,
so it is never downloaded ([Maven artifacts](maven-artifacts.md#provides)).

## `[maven-repositories]`

Maven repositories for the [standalone resolution](maven-artifacts.md) of `maven:` dependencies.
Bridges ignore them: Gradle and Maven use their own repositories.

```toml
[package]
name = "billing"

[dependencies]
"maven:com.acme:ledger" = "3.1.0"

[maven-repositories]
central = "https://nexus.example.com/repository/maven-central/"
corp = { url = "https://maven.example.com/releases", groups = ["com.acme"] }
local-dev = { url = "http://127.0.0.1:8081/releases", allow-http = true }
```

| Form | Meaning |
| :-- | :-- |
| `id = "https://..."` | A repository in the `maven2` layout, tried after Maven Central in declaration order. |
| `id = { url = "http://...", allow-http = true }` | Accepts plain `http` for this repository. Credentials still go over `http` only to a loopback address. |
| `central = "..."` | Replaces Maven Central's URL, for a mirror or a proxy. |
| `id = { url = "https://...", groups = ["com.acme"] }` | Pins group ids to this repository: artifacts of `com.acme` and the groups below it are requested from it only, never from Central. Pin every private group ([dependency confusion](security.md#maven-artifacts-in-standalone-mode)). |

The id is letters, digits, `.`, `_` and `-`; it names the repository's
[credentials](maven-artifacts.md#credentials), which never go in the manifest. A URL with
credentials, a query or a fragment, or a scheme other than `https` (or `http` with
`allow-http`), is an error. Only the root manifest's table is used: a dependency cannot add a
repository to your build.

## Annotation processors

A package whose sources need annotation processors (Lombok, MapStruct, AutoValue, Immutables,
Dagger) declares them under `[build]`. A processor runs code at build time, so it runs only when
the consumer's root manifest allows it under `[allow-processors]`
([ADR-0020](adr/0020-annotation-processors.md)).

```toml
[package]
name = "money-java"

[dependencies]
"maven:org.projectlombok:lombok" = { version = "1.18.36", kind = "compile-only" }

[build]
annotation-processors = ["maven:org.projectlombok:lombok:1.18.36"]
processor-options = { "lombok.addLombokGeneratedAnnotation" = "true" }
```

| Key of `[build]` | Meaning |
| :-- | :-- |
| `annotation-processors` | The processors, as `maven:group:artifact:version` with an exact version (no range, snapshot, `LATEST` or `RELEASE`), each `group:artifact` once, in processor path order. Their own dependencies are resolved with them, as a separate graph that never mixes with your class paths. Git packages are not accepted as processors. |
| `processor-options` | Options passed to the processors as `-Akey=value`, one argument each. A key is Java identifiers separated by dots; a value is a string without line breaks. Nothing else reaches `javac`. |

- The processor path is only for `javac`. The annotations your sources use are an ordinary
  dependency, usually `compile-only` (Lombok's jar is both; AutoValue's annotations are
  `auto-value-annotations`).
- With processors, the package is compiled with `-proc:full` and exactly that processor path, so
  a processor that happens to be on the class path never runs. Without them nothing changes.
- Generated sources are part of the package: consumers can call the generated types, and in
  binary mode they are in the sources jar.
- `[build]` of the root manifest applies when the root is consumed as a package and in standalone
  mode. In the Gradle and Maven bridges your own projects are configured in your build files, as
  for their dependencies.
- Ingot 0.6 and earlier reject `[build]`: a package that declares processors needs consumers on
  Ingot 0.7 or newer.

The consumer allows them, per package and per processor, without a version:

```toml
[package]
name = "billing"

[dependencies]
"github.com/acme/money-java" = "1.4.0"

[allow-processors]
"github.com/acme/money-java" = ["maven:org.projectlombok:lombok"]
```

- Only the root manifest's `[allow-processors]` counts, for every package of the build list,
  transitive ones included. A dependency cannot allow processors for you. The root and the
  members of a workspace need no consent: they are your code.
- There is no wildcard. A package that declares a processor you did not allow fails the build
  before anything is compiled, with an error that names the package, its version and its
  processors and prints the lines to add. Review what a processor does before you allow it: it
  runs with your permissions in the Gradle daemon, the Maven JVM or `ingot`.
- A new processor in an update of an allowed package needs a new edit of this table. A new version
  of an allowed processor, or a new jar on its path, changes the `[[processor]]` entries of
  `ingot.lock` ([lockfile](lockfile.md#annotation-processors)), so it shows in review, and a
  locked build fails until the lock is committed.
- Resolution never runs a processor: `ingot lock`, `fetch` and `model` do not download or check
  them. The language server reports a package you have not allowed and completes the
  `[allow-processors]` line for it.

## Signed tags: `[trust]`

The root manifest can require that every locked tag is signed by a key it trusts. The signer
is recorded in `ingot.lock`, and a change of signer is never accepted silently
([signed tags and the trust policy](trust.md), [ADR-0022](adr/0022-signed-tags-and-trust-policy.md)):

```toml
[package]
name = "billing"

[dependencies]
"github.com/acme/money-java" = "1.4.0"

[trust]
mode = "report"

[trust-signers]
alice = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@acme.com" }

[trust-packages]
"github.com/acme" = ["alice"]
```

`[trust]` takes `mode` (`off`, `report` or `require`, default `require`) and `policy`, an
organization policy file pinned by hash. `[trust-signers]` names SSH and OpenPGP keys;
`[trust-packages]` maps a package path, a path prefix or `*` to the signers that may sign it,
or to `"unsigned"`; the table form `{ signers = [...], bind = "message" }` also requires the signed
tag message to name the package. Only the root manifest's tables count. [trust.md](trust.md) has every rule.

## Prebuilt binaries: `[prebuilt]`

The root manifest can let binary mode download the jars packages publish with their signed
release tags instead of compiling them. A jar is used only when a tag signed by a key the trust
policy accepts for that package states its SHA-256; anything else is compiled from source
([prebuilt binaries](prebuilt.md), [ADR-0027](adr/0027-prebuilt-binaries-bound-to-signed-tags.md)):

```toml
[package]
name = "billing"

[dependencies]
"github.com/acme/money-java" = "1.4.0"

[trust-signers]
alice = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@acme.com" }

[trust-packages]
"github.com/acme" = ["alice"]

[prebuilt]
use = "signed"
```

`use` is `off` (the default) or `signed`. Only the root manifest's table counts.

## `[workspace]`

A repository that holds several packages can build them together. Its root manifest lists
the member subdirectories:

```toml
[package]
name = "mono"

[workspace]
repository = "github.com/acme/mono"
members = ["lib", "app"]
```

| Key | Required | Meaning |
| :-- | :-- | :-- |
| `repository` | yes | The repository path the members are published from. The member in `lib` is the package `github.com/acme/mono/lib`. |
| `members` | yes | The member subdirectories, each with its own `ingot.toml`. Distinct, and none inside another. |

- The members are resolved together: one `ingot.lock` at the root holds every package the
  root and the members require from git. Members are not in the lock; like the root, they
  are built from the checkout. A command run in a member's directory works on the workspace
  root ([below](#commands-in-a-member-directory)).
- Members depend on each other as consumers of the published packages do, by version and
  `path`:

  ```toml
  # app/ingot.toml
  [package]
  name = "app"

  [dependencies]
  "github.com/acme/mono/lib" = { version = "1.2.0", path = "lib" }
  ```

  Inside the workspace this requirement is satisfied by the member `lib` itself, whatever the
  version; nothing is fetched. A consumer in another repository that requires
  `github.com/acme/mono/app` reads the same manifest at the tag `app/vX.Y.Z` and resolves
  `lib` from its tag `lib/v1.2.0`.
- A package resolved from git may not require a member of the workspace, and the root may not
  require its own member: the build would hold two copies of it. Replacing the published member
  by the local one, as `go.work` does, was declined
  ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md#amendment-ing-45), item 3): make
  that package a member too, or move what it uses into a package of its own.
- The root keeps its `[package]` table. A root with no code of its own is a package without
  `src/`: it builds nothing itself, and its members do ([standalone mode](standalone.md)).
- A member's manifest may not have `[workspace]`: nested workspaces are not supported.
- `ingot update <path>` raises the requirement in every manifest of the workspace that has it.

The [Gradle plugin](gradle-plugin.md#workspaces) and the
[Maven extension](maven-extension.md#workspaces) build members as projects of the build;
[standalone mode](standalone.md) builds each member into its own `build/`, in parallel;
[`ingot ide sync`](ide-integration.md#tier-2-projects-without-gradle-or-maven) makes each member
an IDE module.

### Commands in a member directory

A command run in a directory whose `ingot.toml` is a member finds the workspace: the nearest
ancestor directory whose `ingot.toml` has `[workspace]`, when its `members` list that directory.
The command then runs at the workspace root, on the root's `ingot.lock`, and says so:

```console
$ cd libs/lib
$ ingot lock
note: /work/mono/libs/lib is the member libs/lib of the workspace in /work/mono; using its ingot.lock (--no-workspace treats libs/lib as a project of its own)
```

- `--no-workspace` (anywhere before `--`) treats the member as a project of its own, with its own
  `ingot.lock`, as a consumer of the published package would see it.
- `ingot run` and `ingot package` pick the member they were run in, unless `--member` says
  otherwise. `ingot build` and `ingot test` build the whole workspace.
- `ingot init` and `ingot lsp` are never redirected. The language server checks a member's
  `ingot.toml` against the workspace root's lock, and its "Run ingot lock" action locks the root.
- A directory the nearest workspace does not list, or a directory without `ingot.toml`, is not
  redirected.
- The search stays in the member's git repository: it stops at the nearest directory with a
  `.git` entry and finds nothing outside a repository. A root owned by another user or writable
  by everyone is not used, and a member directory that is a symbolic link is refused
  ([security](security.md#workspace-discovery)).

## The TOML subset


The parser implements the part of TOML that manifests need and rejects everything
else with a clear error: tables, arrays of tables, basic and literal strings, integers,
booleans, arrays, inline tables and comments. Dates, floats, multi-line strings and
dotted keys are not accepted. The `#:schema` line is an ordinary comment.

Errors point at the exact place:

```text
ingot.toml:7:31: expected a string, an inline table or a version, found an array
```
