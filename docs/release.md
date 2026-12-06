# Releases and API diffs

Minimal version selection ([ADR-0003](adr/0003-minimal-version-selection.md)) upgrades a
consumer to any newer minor or patch release on its own, so it rests on one promise: a release
that is not a new major does not break the code that uses it. `ingot release` checks that promise
before a tag exists, and `ingot api-diff` shows the same comparison for any two versions
([ADR-0021](adr/0021-verified-semantic-versioning.md), ING-51).

```console
$ ingot release
api-diff v1.4.2 (a91f3c0) -> HEAD (5be27d4): major required (1 major, 1 minor)
  major  method-removed              com.acme.money.Money#scale(int): returned com.acme.money.Money
  minor  method-added                com.acme.money.Money#rounded(java.math.RoundingMode): returns com.acme.money.Money
next version: v2.0.0 (major)
dry run: no tag created; run `ingot release --yes` to create v2.0.0

$ ingot release minor
...
error: refused: a minor release of money after v1.4.2, but the API diff requires major
(com.acme.money.Money#scale(int)). Release major, or pass --override "<reason>" to record why
this minor release is right

$ ingot release --yes
...
created annotated tag v2.0.0 at 5be27d4
push it with: git push origin v2.0.0

$ ingot api-diff v1.4.0 v1.4.2 --json     # ingot.api-diff/1
```

Build progress goes to standard error, so standard output is only the diff (or JSON).

## `ingot release [major|minor|patch]`

1. Refuses a working tree with uncommitted or untracked changes: the release tags `HEAD`, and
   `HEAD` is what gets compared.
2. Finds the last release: the highest `vX.Y.Z` tag reachable from `HEAD`, pre-releases
   ignored. A package in a subdirectory or a workspace member uses its own prefix
   (`lib/vX.Y.Z`, [ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)) and never sees
   the tags of the others.
3. Builds the last release and `HEAD` ([below](#how-a-version-is-built)) and compares their API.
4. Picks the version: without a level, the one the diff requires; with a level, that level when
   it is at least the required one. A lower level is refused, naming the entries that require
   more, unless `--override "<reason>"` is given.
5. Prints the diff and the next tag. With `--yes` (or `--tag`) it creates an annotated tag on
   `HEAD` whose message holds the diff and, for an override, the reason. It never pushes; it
   prints the `git push` command.

| Option | Meaning |
| :-- | :-- |
| `major`, `minor`, `patch` | The level to release. Higher than required is fine; lower is refused |
| `--override "<reason>"` | Release a lower level than required anyway; the reason, one line of text without control characters, is recorded in the tag message. Needs an explicit level, and is refused when the level is already enough |
| `--yes`, `--tag` | Create the tag. Without it, the command is a dry run |
| `--sign` | Create the tag with `git tag -s`, signed with the key your git configuration names (OpenPGP, SSH or gitsign). Consumers verify it with a [trust policy](trust.md) ([ADR-0022](adr/0022-signed-tags-and-trust-policy.md)). When the package path is known, the message ends with the line `ingot-package: <path>`, which [bound rules](trust.md#binding-a-signature-to-the-package) require |
| `--package <path>` | With `--sign`: the package path the signed message names, for a package that is not in a workspace (a workspace names its packages through `[workspace] repository`, and `--package` must then agree). A package in a subdirectory has a path that ends with that subdirectory |
| `--prebuilt <dir>` | Also compile the package's jar and sources jar into `<dir>` and state their SHA-256 in the tag message, so consumers that trust your key can download them instead of compiling ([prebuilt binaries](prebuilt.md#publishing-a-prebuilt-jar)). Needs `--sign` to create the tag, and the package path from `--package` or `[workspace] repository`: it is never inferred from the remote. When `origin` is a GitHub repository, its path must be the same, case included. The tag also names the path with `ingot-package:`. A dry run with `--prebuilt` prints the path and builds nothing |
| `--member <name>` | The workspace member to release; run in a member's directory, the member is chosen for you. Required at a workspace root without sources of its own |
| `--offline` | Never contact a Maven repository while building |

The first release of a package, with no earlier tag, compares nothing: it is `v0.1.0`, or the
level given counted from `0.0.0`.

Versions below 1.0.0 get no exemption. Semantic versioning allows anything in `0.x`, but MVS
treats `0.x` as one major and moves consumers from `0.3.0` to `0.4.0` on its own, so a breaking
change in `0.x` needs `1.0.0`, or an override that says why.

A tag message, for an override:

```text
money 1.5.0

API diff against v1.4.2 (a91f3c0): major required (1 major, 1 minor)
  major  method-removed              com.acme.money.Money#scale(int): returned com.acme.money.Money
  minor  method-added                com.acme.money.Money#rounded(java.math.RoundingMode): returns com.acme.money.Money

Override: released as minor although the API diff requires major.
Reason: scale(int) was deprecated in 1.2 and has no users in the index
```

Consumers read it with `git tag -l --format='%(contents)' v1.5.0`; it lists at most 100 entries.

## Publishing a library

`ingot init --library` sets up what a library needs to ship through git, on top of the usual
`ingot init` diff ([ADR-0033](adr/0033-localised-guided-cli.md), ING-92). Like `init`, it is a
dry run that prints a unified diff and a summary; `--yes` applies it, a second run reports
nothing to change, and a file that exists is kept. It never pushes, creates a tag, publishes or
changes a repository setting, and it never reads a private key.

```console
$ ingot init --library
...
library: github.com/acme/money (the git remote origin), tags vX.Y.Z
note: [package] license is not declared; add its SPDX id, for example license = "Apache-2.0", so consumers' `ingot licenses` and SBOMs name it
tags:
    release tags: v0.1.0
    ignored by ingot release: release-2 (not vX.Y.Z)
last release: v0.1.0. Next: `ingot release` (a dry run) builds v0.1.0 and HEAD, compares their API and shows the level it requires; then ingot release <level> --yes --sign --package github.com/acme/money and `git push origin <the tag it prints>`
signing key: SHA256:M5HF0m2wPiQ/NqaMKwvNkqS7fzbDLLe14UA5ArGdU/A (user.signingkey, /home/alice/.ssh/money-release.pub)

.github/workflows/ingot-release.yml  new: the API diff gate on pull requests, a signed release on demand
.github/workflows/ingot-ci.yml       new: ingot lock --locked and ingot test --locked
TRUST.md                             new: the trust policy consumers copy, bind = "message"
README.md                            the ingot: package badge
dry run: 4 files would change; run `ingot init --library --yes` with the same options to apply
```

| Piece | What it is |
| :-- | :-- |
| Package path | From `--package <path>`, else the `origin` remote, plus the subdirectory for a package below the repository root ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)). Without either it exits with 2 and asks for `--package`, because every other piece names the path |
| Manifest checks | A warning when `[package] java` is not declared (the default changes with ADR-0031); notes for a missing `module` or `license` |
| Tags | The tags `ingot release` reads (`vX.Y.Z`, or `<subdir>/vX.Y.Z`), its pre-releases, the tags it ignores and releases not reachable from `HEAD`; then the next command, `ingot release --yes --sign --package <path>` for a first release (`v0.1.0`) |
| `.github/workflows/ingot-release.yml` | On pull requests, `ingot release minor` as a dry run: the API diff gate. A change that needs a major release fails it until the pull request has the label `ingot:major`. On a manual run with a level, from the default branch: a `build` job runs `ingot release <level> --yes` without any key, and a separate `sign` job, in the environment `ingot-release` and without a build, signs that tag with the dedicated SSH key in the environment secret `INGOT_RELEASE_KEY`, checks the signature against `TRUST.md` and pushes that one tag ([two jobs, and why](#publishing-a-library)). Without the secret, the run prints the commands to sign and push on your machine, which stays the recommended path |
| `.github/workflows/ingot-ci.yml` | `ingot lock --locked`, then the build with the lock: `ingot test --locked` (`ingot build --locked` without tests), `./gradlew check -Pingot.locked=true` or `mvn -B verify -Dingot.locked=true` ([CI](ci.md)) |
| `TRUST.md` | The trust policy consumers paste into their root `ingot.toml`: `[trust-signers]` with your public key and a `[trust-packages]` rule for the package path with `bind = "message"` ([trust](trust.md#binding-a-signature-to-the-package)). Never written into your own `[trust]` |
| Badge | The [`ingot: package`](brand.md#badges) line, added under the first `# ` heading of `README.md` (at the end of a badge row there), else printed |

- **Which key.** `--release-key <file>.pub` names the public half of a dedicated release key.
  Otherwise the key comes from git: with `gpg.format = ssh`, `user.signingkey` as a key line or
  a key file, of which only the `.pub` next to it is read; with OpenPGP, `user.signingkey` must
  be the full fingerprint, and the command to export the public key is printed. An x509 format
  (gitsign) is refused: Ingot reports gitsign tags as `UNSUPPORTED`, which `require` mode refuses
  ([Sigstore and gitsign](trust.md#sigstore-and-gitsign)). Without a key, no `TRUST.md` is
  proposed and the commands to create one are printed.
- **Workflows only for GitHub.** They are written when `origin` is on `github.com` or the
  repository has a `.github` directory, at the repository root for a package in a subdirectory
  (`ingot-release-<subdir>.yml`, run in that directory). For another host the steps are printed.
  They pin their actions by commit SHA.
- **The Ingot they install** is pinned by version and by the SHA-256 of its Linux archive
  (`INGOT_VERSION`, `INGOT_SHA256`), so the hash is in the pull request that adds the workflow
  and a changed archive fails the install. The hashes are compiled into Ingot, not fetched, so
  `init` stays offline. An archive cannot hold its own hash, so a release knows the hashes of
  the releases before it: the workflows pin the running version when it is known, else the
  newest known release before it, and say so. To upgrade, change both values together, from the
  release's `SHA256SUMS`. When the pinned release carries a build provenance attestation
  (releases after v0.12.0, [build provenance](install.md#build-provenance)), the next step runs
  `gh attestation verify` on the archive with `--repo romulofebasi/ingot`, `--signer-workflow
  romulofebasi/ingot/.github/workflows/release.yml` and the release's tag as `--source-ref`, so
  the job stops unless Ingot's release workflow built that archive from that tag. Only that
  step gets `GH_TOKEN` (the job's read-only token). A workflow that pins v0.12.0 or earlier has
  no such step. `init` keeps a workflow that exists, so to get the step, delete the two
  workflows and run `ingot init --library` again with a newer Ingot.
- **Protect the release key.** Anyone who can start the workflow can use the key, so store
  `INGOT_RELEASE_KEY` as a secret of the `ingot-release` environment (Settings, Environments),
  not as a repository secret. Give the environment required reviewers, and limit its deployment
  branches to the default branch. Add a tag ruleset for `v*` (and `<subdir>/v*`) that restricts
  who can create, update and delete tags, so only the release job and the maintainers make
  them. GitHub creates the environment without protection on the first run if it does not
  exist, so set it up first.
- **Two jobs, and why.** `ingot release` builds both sides of the API diff, and a build runs
  code that is not yours: annotation processors, and the package's dependencies at build time.
  Code that runs in a job can reach the later steps of the same job, through `$GITHUB_ENV`
  (`BASH_ENV`, `LD_PRELOAD`), `$GITHUB_PATH` (a fake `git` or `ssh-keygen`) or `.git/config`
  (`gpg.ssh.program`, a hook), and from there the key or a write token. So the release runs in
  two jobs, each on its own runner:
  - **build** has no environment, no secret and a read-only token. It runs
    `ingot release <level> --yes`, checks that exactly one new tag exists, with the package's
    prefix and safe characters, on the commit the run was started on, and hands the tag name
    and its message (base64, as data) to the next job.
  - **sign** runs in the `ingot-release` environment on a fresh checkout, with no JDK, no Ingot
    and no build. It checks the tag name again and that the checkout is the run's commit, refuses
    a message that already names a package or holds a signature block, adds the
    `ingot-package:` line that `--sign --package` writes, and creates and signs the tag with
    plain git. Every git call that signs, verifies or pushes pins `core.hooksPath=/dev/null`,
    `gpg.format=ssh` and `gpg.ssh.program=/usr/bin/ssh-keygen`, under a fixed
    `PATH=/usr/bin:/bin`. The signature is verified with `git verify-tag` against an allowed
    signers file built from the SSH key in `TRUST.md`, by its exit status and ssh-keygen's own
    line, never the tag message; any other key deletes the tag and fails. Only then is that one
    tag pushed. The checkout keeps no credential; the token reaches git for the push alone,
    through the environment.
- **The release key** is a dedicated SSH key without a passphrase (the job cannot type one),
  used only by the sign job and only for this package. Put its public half in `TRUST.md`
  (`--release-key`) and keep your own key off CI. The key file is written with mode 0600, the
  secret is unset right after, and the file is removed when the step ends. Signing with your own
  key on your machine and pushing the tag needs no secret at all.
- **The gate builds both sides** in standalone mode ([below](#how-a-version-is-built)), so a
  package that builds only with Gradle or Maven compares jars instead, and the gate step is
  the place to change for it.

## `ingot api-diff <from> <to>`

Each side is one of:

- a git ref: a tag (`v1.4.2`, `lib/v1.4.2`), a branch, a commit, `HEAD`;
- a version of the package: `1.4.2` (or `v1.4.2`) is the tag `v1.4.2`, or `lib/v1.4.2` for the package in `lib`. For a package in a subdirectory a version is only ever its own tag: when `lib/v1.4.2` does not exist the command fails rather than compare the root's `v1.4.2`; name another package's tag as a ref (`refs/tags/v1.4.2`) to compare that commit;
- a jar or a directory of classes built elsewhere, for example by Gradle or Maven. Outside a git
  repository both sides must be classes.

The diff is printed by type, with the type's own entries first, then by member, the highest
level first. `--json` prints `ingot.api-diff/1`
([schema](../schemas/ingot.api-diff-1.schema.json)): both sides with their refs, commits and
counts of API types, the required level, counts per level, and every entry with its level, rule,
what it breaks, type, member and detail. `--member` and `--offline` mean what they mean for
`release`. The exit code is 0 whatever the diff holds; read `required`.

## How a version is built

A diff never reads a `build/` directory that may be stale or built with other flags. For each
commit, the files of the package's directory (or of its workspace) are written into a temporary
directory exactly as the commit holds them: listed with `git ls-tree` and streamed from one
`git cat-file --batch`, below the directory and never through a link (as `ingot fetch` writes
trees, and never a `.git` directory; the directory is taken as a name, never as a pathspec).
Unlike `git archive`, none of the commit's `.gitattributes` apply, so `export-ignore`
cannot drop a source or the lock and `export-subst` cannot change a constant between two commits.
The copy is then built by the [standalone build](standalone.md) with its one recipe
(`--release <java> -g -encoding UTF-8 -proc:none`): git packages come from the output cache,
Maven artifacts from `ingot-maven-resolver`. The package's jar is read and the directory is
deleted; a failure to delete is a warning, never the outcome. Both sides are built the same way
on the same JDK, so a difference in the classes is a difference in the sources. A commit is built
once per command.

Another commit is input, not your code, so its build is held to the working tree:

- **The lock it holds, never resolved again.** The commit must have an `ingot.lock` that answers
  for its manifest, as `--locked` requires; a missing or stale lock fails with the reason
  instead of a resolution that could pick other versions.
- **Annotation processors the working tree accepts.** Processors run code at build time
  ([ADR-0020](adr/0020-annotation-processors.md)). The git packages of the commit run only the
  processors the working tree's root manifest allows in `[allow-processors]`, never what the
  commit's manifest allows, and the commit's own packages only the processors the same packages
  of the working tree declare. A branch cannot make `api-diff` run code by allowing or declaring
  a processor.
- **Processor jars the working tree locks.** Every `[[processor]]` entry (artifact, version and
  SHA-256) and every `[[processor-path]]` record of the commit's lock must also be in the working
  tree's lock, so a commit cannot pin a jar of its own, even for a processor the working tree
  allows.
- **The working tree's repositories.** The commit's `[maven-repositories]` must be exactly the
  working tree's. A commit can neither add a repository to fetch from nor point the id of a
  private repository at another URL, which would send your credentials for that id there.

Each refusal names what differs. To compare a commit that changes any of these, update the
working tree first, or compare jars built elsewhere.

So `release` and `api-diff` on refs need a package that builds in standalone mode. A package that
builds only with Gradle or Maven (generated sources, other compiler flags, other languages)
compares jars it built itself: `ingot api-diff build/old.jar build/libs/new.jar`, then
`git tag`. Workspace members are built with the whole workspace, as `ingot build` builds them.

On an Apple M3 Pro, comparing two commits of a package of 84 source files and 17,000 lines
(`ingot-core` itself, built as a standalone package) takes 2.0 s with the JVM launcher: 1.2 s
and 0.6 s to compile the two sides (the first compile warms the JIT), and about 0.2 s to export,
read and compare 146 API types.

## The API model

Read from class files with the JDK's class-file API (`java.lang.classfile`), so it depends on
the JDK only ([ADR-0005](adr/0005-jdk-only-core-and-system-git.md)). The model and the diff live in
`ingot-build`, which runs on JDK 25, and not in `ingot-core`: the class-file API needs Java 24,
and the core is loaded by the Gradle plugin and the Maven extension in the build's own JVM
([ADR-0031](adr/0031-bridge-runtime-baseline.md)).

- **Types.** Classes, interfaces, enums, records and annotation interfaces that code outside
  their package can name: public top-level types, and public or protected member types of such
  types (protected only when the enclosing type can be extended). Local and anonymous classes
  are not API. With a `module-info.class`, only the packages exported without a `to` clause are.
- **What a type records.** Its kind; its access; `final`, `abstract` and `sealed`; its supertypes,
  transitively (API types and types from other jars; `Object` and package-private types of the
  package are left out); its generic signature; the components of a record.
- **Members.** Public fields, methods and constructors, and protected ones when the type can be
  extended (not final, not an enum or a record). Members inherited from supertypes in the same
  jar count, package-private ones included, so moving a method up to a package-private base class
  changes nothing. Fields carry their type, generic type, `static`, `final` and constant value;
  methods their descriptor (name, parameter and return types), generic signature, `static`,
  `final`, `abstract` and varargs; enum constants are recorded as such. An element of an
  annotation interface counts as abstract when it has no default.
- **Exceptions.** The `throws` clause of each method and constructor. Whether an exception is
  checked is decided through its superclasses, in the jar and then in the JDK that runs Ingot; an
  exception of another jar whose ancestry is unknown counts as checked.
- **Left out.** Synthetic and bridge members, method bodies, annotations (they are metadata, not
  linkage), `transient`, `synchronized`, `native` and `strictfp`.

A member change is reported on the type that declares the member, and on a subtype only when it
inherits the member from a supertype that is not API, so one change is one entry. New abstract
methods are the exception: a type that callers may implement or extend reports every abstract
method it gains, whoever declares it, because a supertype added to it brings its methods to every
implementation. A supertype from another jar added to such a type is inspected through the JDK
that runs Ingot (`Comparable` brings `compareTo`, `Serializable` nothing); one that the JDK does
not have is one `abstract-method-added` entry for the whole supertype, since its methods are
unknown.

## Rules

Each entry is classified by one rule. The level of a diff is the highest level among its entries,
and patch when there is none. "Breaks" says what a major change breaks: `binary`, programs
compiled against the old version fail to link or behave differently; `source`, they still link
but no longer compile. Both are major: consumers recompile. The sections are those of the Java
Language Specification, chapter 13 (Binary Compatibility), and 8.4.1 for varargs.

| Rule | Level | Breaks | JLS | Change |
| :-- | :-- | :-- | :-- | :-- |
| `type-removed` | major | binary | 13.3, 13.4.3 | An API type is removed, or is no longer accessible (less visible, its package no longer exported) |
| `type-visibility-narrowed` | major | binary | 13.4.3 | A public nested type becomes protected |
| `type-kind-changed` | major | binary | 13.4.1, 13.5.1 | A type changes between class, interface, enum, record and annotation interface |
| `type-made-final` | major | binary | 13.4.2 | A class that could be extended becomes final |
| `type-made-abstract` | major | binary | 13.4.1 | A concrete class becomes abstract |
| `type-made-sealed` | major | binary | 13.4.2, 13.5.2 | A class or interface that anyone could extend becomes sealed |
| `supertype-removed` | major | binary | 13.4.4 | An API or external type leaves the supertypes of a type |
| `type-generics-changed` | major | source | 13.4.5 | The type parameters or the generic supertypes of a type change |
| `field-removed` | major | binary | 13.4.8 | An accessible field is removed, and no supertype declares it |
| `field-type-changed` | major | binary | 13.4.8 | The type of a field changes (its generic type only: a source break) |
| `constant-value-changed` | major | binary | 13.4.9 | A constant variable changes its value or stops being a constant; callers compiled earlier keep the old value |
| `method-removed` | major | binary | 13.4.12, 13.4.14, 13.4.15 | An accessible method or constructor is removed, or its parameter or return types change, and no supertype declares it |
| `method-made-abstract` | major | binary | 13.4.16, 13.5.6 | A concrete or default method becomes abstract |
| `method-generics-changed` | major | source | 13.4.13 | The type parameters or the generic parameter, return or exception types of a method change |
| `varargs-removed` | major | source | 8.4.1 | A variable arity method becomes fixed arity; calls with several arguments no longer compile |
| `member-visibility-narrowed` | major | binary | 13.4.7 | A field, method or constructor becomes less accessible |
| `member-made-final` | major | binary | 13.4.9, 13.4.17 | A field becomes final, or a method that could be overridden becomes final |
| `member-static-changed` | major | binary | 13.4.10, 13.4.19 | A field or method changes between static and instance |
| `abstract-method-added` | major | source | 13.4.16, 13.5.3 | A type that callers may implement or extend gains an abstract method (an annotation interface: an element without a default); implementations no longer compile, and fail with AbstractMethodError when it is called |
| `enum-constant-removed` | major | binary | 13.4.26 | An enum constant is removed |
| `throws-changed` | major | source | 11.2, 13.4.21 | A method or constructor declares a checked exception callers must now handle, or drops one a caller's catch may name; it still links, but callers no longer compile |
| `record-components-changed` | major | source | 13.4.27 | The components of a record change; record patterns that deconstruct it no longer compile |
| `type-added` | minor | none | 13.3, 13.4.3 | An API type is added, or becomes accessible |
| `type-visibility-widened` | minor | none | 13.4.3 | A protected nested type becomes public |
| `type-modifier-relaxed` | minor | none | 13.4.1, 13.4.2 | A type stops being final, abstract or sealed |
| `supertype-added` | minor | none | 13.4.4 | A type gains an API or external supertype |
| `field-added` | minor | none | 13.4.8 | An accessible field is added |
| `method-added` | minor | none | 13.4.12 | An accessible concrete or static method or a constructor is added |
| `default-method-added` | minor | none | 13.5.6 | An interface gains a default method, or an annotation interface an element with a default |
| `enum-constant-added` | minor | none | 13.4.26 | An enum constant is added |
| `permitted-subclass-added` | minor | none | 13.4.2, 13.5.2 | A sealed type permits another subtype; a switch over it without a default is no longer exhaustive (docs/release.md#limits) |
| `varargs-added` | minor | none | 8.4.1 | A fixed arity method becomes variable arity |
| `member-visibility-widened` | minor | none | 13.4.7 | A field, method or constructor becomes more accessible |
| `member-modifier-relaxed` | minor | none | 13.4.9, 13.4.16, 13.4.17 | A field or method stops being final, or a method stops being abstract |

A change of a method's parameter or return types is a `method-removed` and a `method-added`:
at link time it is another method. Adding generics where there were none (a raw `List` becoming
`List<String>`) is not reported: erasure keeps old callers compiling, with warnings.

## Limits

What the comparison cannot see, so a clean diff is not a guarantee:

- **Behavior.** A method that keeps its signature but throws unchecked exceptions, returns or
  mutates differently.
- **Reflection, serialization, resources.** Names looked up by string, `serialVersionUID` and
  serialized forms, service files and other resources.
- **Exceptions of other jars.** An exception from a dependency whose superclasses are not in the
  jar or the JDK counts as checked, so a `throws` change involving it may be reported when a
  caller would not notice.
- **Exhaustiveness.** A new enum constant (`enum-constant-added`) or a new permitted subtype
  (`permitted-subclass-added`) is minor, as JLS 13.4.26 says for enums, but a `switch` without a
  `default` over it fails at run time with a `MatchException` or
  `IncompatibleClassChangeError`, and no longer compiles. Both are separate entries so a reviewer
  sees them; classifying them major would make every new case of a sealed hierarchy a new major.
- **Annotations.** Adding or removing `@Deprecated` or any other annotation is not reported.
- **Inheritance beyond the jar.** Members inherited from other jars (the JDK, dependencies) are
  not compared; a supertype from another jar is compared by name, and only the public abstract
  methods of a JDK supertype added to an implementable type are looked at, minus those
  `java.lang.Object` already has (an interface may redeclare `equals`). JDK supertypes and the
  superclasses of JDK exceptions are read from the JDK that runs Ingot, which may differ from the
  package's `java` release.
- **Constructors and protected members.** A class whose constructors are all private still
  exposes its protected members to the model.
- **Packaging.** Multi-release jar variants (`META-INF/versions`) are not read. A symbolic link in
  the commit is written as a file holding its target, and a submodule is skipped.

For a false positive, or a break that is deliberate, the override records why the version is
right anyway.

## Native image

Both commands compile, so the native binary hands them to a JVM with the jars next to it, like
`ingot build` ([native image](native-image.md#what-runs-native-what-runs-on-a-jvm)).

## Update pull requests

`ingot api-diff` is the comparison an update pull request (ING-41,
[CI recipes](ci.md)) can show: in a checkout of the dependency, `ingot api-diff <locked> <new>
--json` lists what changed between the locked version and the proposed one. Attaching it to the
update workflow is future work.
