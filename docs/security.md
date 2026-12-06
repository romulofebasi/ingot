# Security model

Ingot downloads source code written by other people and makes it part of your build.
This page states what Ingot protects, what it does not, and where the trust boundaries
are. [Guarantees](guarantees.md) lists every guarantee with its exact condition, in one table
per property.

## Trust boundaries

```mermaid
flowchart LR
    subgraph trusted [You trust]
        m[your ingot.toml]
        l[your ingot.lock,<br/>reviewed in pull requests]
        g[your git and its credentials]
    end
    subgraph verified [Ingot verifies]
        t[tags to commits]
        c[content hash of every tree]
    end
    subgraph untrusted [Untrusted until verified]
        h[(git hosts)]
        cache[(~/.ingot caches)]
    end
    h --> t --> c
    cache --> c
    c --> l
```

## What Ingot guarantees

- **Pinned content.** After `ingot lock`, every build with `--locked` (or with the manifest
  unchanged) uses exactly the commits and file contents recorded in `ingot.lock`, or fails;
  without `--locked`, a changed manifest updates the lock. The local cache is checked when it
  is written and on `--verify`; see below for what happens between the two.
- **Moved tags are loud.** A tag that points at a different commit than the lock says is
  an error, never an update. It is found when Ingot reads the tag's host; the fast path does
  not, so run `ingot lock --locked --refresh` on a schedule ([fast path](lockfile.md#what-it-checks-and-what-it-does-not)).
- **No git credential handling.** Ingot runs the system `git` with prompts disabled. It does
  not read, store, forward or print git credentials, and it never puts tokens in URLs. Maven
  repositories in standalone mode are the exception: Ingot reads their credentials from the
  environment or a protected file ([below](#maven-artifacts-in-standalone-mode)).
- **No build-time code from dependencies without consent.** An Ingot package has no build
  script. A package may declare annotation processors, which run only when the consumer's root
  manifest allows each one for that package, and only with the jars pinned in `ingot.lock`
  ([annotation processors](#annotation-processors)).

## What Ingot does not guarantee

- **That the code is safe.** A locked commit can still contain malicious code. Review
  what you depend on, as with any package manager.
- **That a repository stays available.** A deleted repository cannot be fetched. Use
  [`ingot vendor`](vendor.md) or keep mirrors for anything critical.
- **That the cache was not edited after it was verified.** Each tree in `~/.ingot` is
  hashed once and recorded; later commands trust the record and notice a deleted or
  replaced tree, but not a file edited in place. Anyone who can write to `~/.ingot` can
  change what you build until `ingot fetch --verify` hashes every tree again. CI that
  restores the cache should run it ([verify once](lockfile.md#verify-once)).
- **Authenticity of the first resolution, without a trust policy.** The first `ingot lock`
  trusts whatever the host serves. With a [trust policy](trust.md), each locked tag must be
  signed by a key the root manifest trusts (SSH or OpenPGP, verified with `git verify-tag` in an
  isolated directory), the signer is recorded in `ingot.lock`, and a change of signer needs
  `--refresh` and an explicit acknowledgment ([ADR-0022](adr/0022-signed-tags-and-trust-policy.md)).
  Sigstore (gitsign) signatures are not verified yet.

## The git binary

Ingot runs the `git` your `PATH` finds ([ADR-0005](adr/0005-jdk-only-core-and-system-git.md)),
with one exception for speed, and never a binary you did not choose (ING-57).

On macOS, `/usr/bin/git` is a shim that runs `xcrun` on every call to find the developer tools'
git, which costs about 10 ms per process; Ingot starts hundreds. So when the first `git` on
`PATH` resolves to `/usr/bin/git`, Ingot asks once per process for the git the shim would run,
and runs that file directly if every check passes:

1. `/usr/bin/xcrun --find git` (the lookup the shim itself makes, honoring `DEVELOPER_DIR`) prints
   an absolute path, within 5 seconds and with exit code 0.
2. Its real path, links resolved, is a regular executable file inside the active developer
   directory (`/usr/bin/xcode-select -p`) or `/Library/Developer/CommandLineTools`.
3. The developer directory belongs to root or to you (an Xcode copied by hand belongs to the
   user who copied it). An Xcode of another user is refused: `/Applications` is writable by every
   admin, so on a machine with several admins one could install an Xcode of their own.
4. The file and every directory from it up to the developer directory belong to root or to the
   owner of the developer directory, and none is writable by group or others.

Any other answer keeps `git` from `PATH`, with a debug line (`System.Logger`
`br.com.febasi.ingot.source.git.GitExecutable`) that names the reason. A git from Homebrew, MacPorts
or anywhere else first on `PATH` is never replaced, and Linux and Windows always use `PATH`.
`xcrun` and `xcode-select` are run by absolute path with fixed arguments; a `PATH` entry that is
relative (or empty) before the first `git` keeps `PATH` too. The choice is made again when
`INGOT_GIT`, `PATH`, `DEVELOPER_DIR` or the developer directory `xcode-select --switch` records
change, as in a long-lived Gradle daemon. If the chosen git cannot be started (an Xcode update
removed it), Ingot chooses once more; if that gives the same file, or nothing, it uses `PATH`.

Run directly, Apple's git finds its helpers, templates and the system configuration that sets
`credential.helper=osxkeychain` from its own location, so credentials, `https` remotes and
`git init` work as through the shim. The shim also sets `SDKROOT`, `CPATH`, `LIBRARY_PATH` and
`MANPATH` for the compilers; git does not read them.

`INGOT_GIT` overrides the choice on every operating system:

| Value | Effect |
| :-- | :-- |
| Unset or empty | The rule above |
| `path` | Always `git` from `PATH`, the behavior before 0.8.0 |
| An absolute path | That git. Its real path must be a regular executable file, and it and its directory must belong to root or to you and not be writable by group or others (on POSIX systems). On Windows it must be a `.exe`: git's arguments carry URLs from manifests, and a `.cmd` or `.bat` would pass them through `cmd.exe`. Its owner and ACL are checked instead of modes ([Windows](#windows)) |

Anything else, a relative path included, fails the command with a message instead of falling
back, since you asked for a specific git. Only the file and its own directory are checked, not
the directories above them: `INGOT_GIT` is your explicit configuration, as the directories of
your `PATH` are, which Ingot does not check either.

## Git URLs

A git URL reaches Ingot from a manifest (yours or a dependency's), from `ingot.lock`, or as the
default `https://<repository>.git`. Ingot passes it to `git ls-remote` and `git fetch`, so a value
git could read as an option, or a transport that runs a program, would let anyone who controls a
manifest in your graph run commands during `ingot lock` and during Gradle and Maven builds
(ING-71). Three independent layers keep that from happening:

1. **Only known forms are accepted.** A `git` value in `ingot.toml` and a `source` in
   `ingot.lock` must be one of:

   | Form | Example |
   | :-- | :-- |
   | `https://` | `https://github.com/acme/money-java.git` |
   | `ssh://` | `ssh://git@git.example.com:2222/acme/lib.git` |
   | scp-like `[user@]host:path` | `git@github.com:acme/money-java.git` |
   | `git://` | `git://git.example.com/acme/lib.git` |
   | `file://` with an absolute path | `file:///srv/git/lib.git` |
   | An absolute local path | `/srv/git/lib.git` |

   Anything else is an error with the file and position: a value that begins with a dash, a host,
   user or path that begins with a dash, an `ssh://` user or host that is percent-encoded (`%`)
   or bracketed (`[`, `]`), since git decodes those before ssh reads them, a remote helper
   (`ext::...`, `fd::...`, any `<transport>::...`), another scheme (`http://` included),
   whitespace or a control character. The git source applies the same check before every git
   call, whoever built the reference.
2. **Option parsing ends before every URL and ref.** Ingot puts `--end-of-options` before each
   URL, commit or tag name it passes to git, so git reads them as arguments even if one got past
   the first layer.
3. **git refuses other transports.** Every git Ingot starts runs with
   `GIT_ALLOW_PROTOCOL=https:http:ssh:git:file`, so git itself refuses `ext`, `fd` and every other
   remote helper, at the top level, in submodules and after a redirect. `http` is allowed only
   because your own git configuration may rewrite a URL to it (`url.insteadOf`); a manifest
   cannot name it. If you set `GIT_ALLOW_PROTOCOL` yourself, Ingot keeps only the transports in
   both lists.

Plain `http` is refused in manifests because nothing protects the fetched code in transit; use
`https`, or rewrite the URL in your git configuration if a host only serves `http`.

**Credentials never go in a git URL** (ING-73). A git URL is copied into `ingot.lock`, the
`ingot.model/1` output and error messages, so a token in `https://user:token@host/repo` would
spread to committed files and logs. An `https://`, `git://` or `http://` URL with any user
information (a user name, `user:password` or a token) is refused in a manifest, in
`ingot.lock` and by the git source, and the error never repeats the value. An SSH user name
stays valid (`ssh://git@host/repo`, `git@host:repo`); an SSH URL with a password is refused too.
Authenticate with a [credential helper or SSH](#ci-and-private-repositories) instead. As a
second line, every diagnostic that can contain a URL, git's own error output included, shows
user information as `<redacted>`, so a credential that your git configuration adds by
rewriting a URL is not printed either.

## Maven artifacts in standalone mode

In standalone mode `ingot-maven-resolver` downloads `maven:` artifacts itself
([maven-artifacts.md](maven-artifacts.md)). Bridges leave this to Gradle or Maven.

- **Pinned bytes.** `ingot.lock` records the SHA-256 of every artifact, computed by Ingot. A
  locked version whose file differs, from the repository or from the local cache, fails the
  build and the file is deleted; the repository's SHA-1 only protects the transfer.
- **The lock is not trusted when edited.** `maven-inputs` covers the `[[maven]]` entries
  themselves, so an artifact added, downgraded or dropped by hand in `ingot.lock` (for example in
  a pull request that changes only the lock) never takes the fast path: the graph is resolved
  again and `--locked` fails on the difference.
- **Checksums fail closed.** A checksum mismatch or a missing checksum fails the download.
- **The root chooses repositories.** Only `[maven-repositories]` of the root manifest and Maven
  Central are used. Repositories of dependency manifests and `<repositories>` in POMs are
  ignored, so a dependency cannot redirect resolution. Every `[[maven]]` entry records the
  repository that served it, so a change of source shows in the lock diff.
- **Dependency confusion.** The locked SHA-256 protects an artifact only after it is locked. The
  first resolution, and every new artifact or version bump after it, trust the repository order,
  and Maven Central is first: a private coordinate published on Central by someone else would be
  taken from Central. Pin private groups to their repository,
  `corp = { url = "https://maven.example.com/releases", groups = ["com.acme"] }`, and artifacts
  of `com.acme` and the groups below it are requested from `corp` only, never from Central.
- **POMs fail closed and see little.** A POM that is missing or cannot be read (an invalid
  coordinate, an undefined entity) fails the resolution instead of dropping its dependencies.
  POMs see only `java.version`, `java.specification.version`, `java.vendor`, `os.name`,
  `os.arch`, `os.version` and the separators, so a secret `-D` of the JVM that runs Ingot (a
  Gradle daemon) cannot steer a profile.
- **HTTPS.** Plain `http` needs `allow-http = true` per repository, and credentials go over
  `http` only to a loopback address.
- **Credentials.** Read from `INGOT_MAVEN_<ID>_USERNAME` and `_PASSWORD` or from
  `$INGOT_HOME/maven/credentials.toml`. On POSIX systems the file must be a regular file (not a
  link) owned by the current user and readable by nobody else, and it is checked again after it
  is read, so a file swapped in between is refused. Never from or into the manifest, the lock, a
  URL, a process argument or a message. `~/.m2/settings.xml` is not read.
- **No snapshots, no system scope.** Neither can be pinned, so both are refused.
- **Not covered.** The first resolution trusts the repository, as the first `ingot lock` trusts
  a git host. Anyone who can write `$INGOT_HOME/maven` can change a jar and its verification
  record together until `verify` hashes every file again; CI that restores the home from a cache
  should resolve with `verify`.
- **Windows.** File identity is not available, so a verification record relies on the jar's
  size and modification time only; an edit that keeps both is caught only by `verify`. The
  permissions and owner of `credentials.toml` are not checked: protect it with the profile's ACLs,
  or use the environment variables.
- **No download size limit.** Maven Resolver offers no cheap cap on the size of a downloaded file,
  so a hostile repository can fill the disk of `$INGOT_HOME`. Downloads happen only on a cold
  resolution or a missing file, from repositories the root manifest names.

## Annotation processors

An annotation processor is code that `javac` runs while it compiles: unsandboxed, with your
permissions, in the Gradle daemon, the Maven JVM or `ingot`. It can read and write files and use
the network. Ingot treats it as build-time code from a dependency
([ADR-0020](adr/0020-annotation-processors.md)):

- **Consent.** A package declares its processors; they run only when the root manifest's
  `[allow-processors]` names that package and that processor. There is no wildcard, a
  dependency cannot consent for you, and a new processor in an update needs a new edit of your
  manifest. Without consent the build fails before anything is downloaded or compiled; the
  error shows each processor's version and the package's processor options.
- **Consent covers the whole processor path.** Allowing a processor allows every jar of its
  processor path, its own dependencies included, and `javac` runs every processor that any of
  those jars declares in `META-INF/services`. Review the `[[processor]]` entries a new processor
  brings, not only its name.
- **Pinned bytes.** Every jar of a processor path is pinned by SHA-256 in `ingot.lock`. A jar
  with other bytes is refused, never run and never accepted automatically; a new version or a
  new transitive jar is a change of the lock that review sees and a locked build refuses.
- **A lock edit adds nothing.** Each package's `[[processor-path]]` record names the processors
  its path was resolved for and a digest of its entries. A lock that does not match it (an entry
  added, swapped or removed by hand, for a package or for the root) never answers: the path is
  resolved again from the declared processors, and a locked build fails. The digest is not a
  signature; an editor who recomputes it is caught by review of the lock diff, or by a CI run
  that resolves again from the manifests ([CI recipes](ci.md#re-resolving-from-the-manifests)).
- **Outputs name their processor bytes.** The key of a compiled package names the SHA-256 of
  every pinned processor jar, so projects that share `INGOT_HOME` with other processor bytes
  never share an output, and nothing is stored before the path is pinned.
- **Resolution runs nothing.** Locking, fetching, the model and the language server never
  download or run a processor.
- **Explicit processor path.** A package with processors is compiled with exactly its declared
  processor path, so a processor that happens to be on its class path never runs; a package
  without processors runs none: binary mode compiles it with `-proc:none`, Gradle gives its
  project an empty processor path, and the Maven extension sets `<proc>none</proc>` on its
  module.

What it does not guarantee:

- **That a processor is safe.** Consent is trust, as for any build plugin. Read what a processor
  does before you allow it. Java has no sandbox for it.
- **The first download.** As for Maven artifacts, the first build that resolves a processor
  trusts the repository that serves it; the lock protects every build after it. In bridge mode
  your Gradle or Maven repositories serve it; in standalone mode pin private groups to their
  repository.
- **Unlocked bridge builds.** A Gradle or Maven build without `ingot.locked` records the
  `[[processor]]` entries of a path it resolves for the first time. Build with
  `-Pingot.locked=true` or `-Dingot.locked=true` in CI, so CI runs only processor bytes that a
  reviewed lock pins.
- **The IDE's own compiler.** IntelliJ IDEA can compile Gradle projects itself, and then runs a
  package project's `annotationProcessor` path without `ingotProcessors` checking it. Set Build
  and run using Gradle (the default for Gradle projects).
- **Host caches between check and load.** The bridges check jars in the host tool's caches
  (`~/.gradle`, `~/.m2`) and the compiler loads them afterwards. A process running as you that
  rewrites those caches in between can swap a jar; Ingot does not defend against code that
  already runs as you.

## CI and private repositories

A credential in a workflow that a pull request can modify can be read by that pull
request. For private dependencies in CI, follow
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md): vendor the sources, or let a
protected worker export a verified bundle to a job without the libraries' git credentials
([pull request builds](pr-builds.md)).

With the trusted export, the pull-request job holds no library credential, only the platform's
scoped token (it can still read the imported sources, so it is not for public repositories or
fork pull requests unless the libraries may be disclosed), and
`ingot fetch --import` checks the bundle against the checkout's `ingot.lock` before anything
builds from it ([trusted-export.md](trusted-export.md#threat-model)).

On self-hosted runners that run both pull-request and protected-branch jobs, pull-request
code can write `~/.ingot` (verification records, import records, mirrors) and poison later
jobs: give each kind of job its own `INGOT_HOME`, or use ephemeral runners.

A [cache directory](cache.md) restored from a CI cache is untrusted for sources: `ingot store
import` checks every file against `ingot.lock`. Compiled jars cannot be checked against the lock,
so they are imported only with `--trust-outputs`, and only from a cache that trusted jobs alone
write; see [the threat model below](#cache-directories).

A vendored tree is in the repository, so a pull request can change it. It is verified
against `ingot.lock` file by file on every build, and a changed, added or missing file, a
symbolic link or a record for another lock fails the build
([bundle threat model](bundle.md#threat-model)).

On macOS, Ingot refuses FAT and exFAT volumes for `INGOT_HOME` and for bundles: the OS writes
an AppleDouble file `._<name>` beside every file there, and verification never skips a file it
does not expect ([store.md](store.md#volumes-without-extended-attributes)).

## Cache directories

`ingot store export` and `ingot store import` carry source trees and compiled jars between
machines ([cache.md](cache.md)). The cache directory is untrusted input; the importing checkout's
`ingot.lock` is the anchor for sources, and the writer is the anchor for jars.

| Threat | Defense |
| :-- | :-- |
| A cache file of a source tree is changed | Bundle verification names the file; nothing of that package is written |
| A source file and its digest in the record are changed together | The digests no longer add up to the locked content hash |
| A source entry of another package or version is stored under this one's name | The record must copy this checkout's lock entry, and its `lock` must be the digest of that entry alone |
| A path that escapes the tree (`../`, absolute, backslash) | Refused when the record is parsed, and again when the file is written |
| A symbolic link: the cache directory, an entry, a file, a jar | Refused before anything is read through it |
| An unknown file or directory in the cache, or an entry not named by a hex SHA-256 | Refused |
| A jar changed in transit | Its SHA-256 differs from the record; no output is imported |
| An output stored under another key | The record must name its directory's key |
| An output of another package, version, dependency set or recipe | Its key, computed again here from the lock and the verified sources, is not its name: ignored |
| A malformed entry of another lock in a shared cache, to stop every import | Skipped with a warning; only entries this lock uses fail the import |
| A writer leaves a dependency's output out, so the poisoned dependent cannot be checked | An output is imported only with its whole closure imported or already compiled here; otherwise it is compiled here |
| A poisoned dependency that makes its dependent recompile to the cached bytes | The check compiles every imported package of a sample's closure here and compares it; it never compiles against a jar from the cache |
| An imported poisoned output passed on to another cache by `store export` | Imported outputs are marked and left out of exports unless `--include-imported` |
| A forged POM or module metadata | Never copied: written from the locally computed output |
| A jar compiled by an attacker, with a matching record, in a cache an untrusted job wrote | Outputs are read only with `--trust-outputs`; `--check-outputs` (default 1) compiles a random sample again and refuses every output on a difference; the CI example lets only pushes to `main` save, and GitHub never restores a pull request's cache in a run on `main` ([scopes](cache.md#github-actions-cache-scopes)) |
| The same, sampled out by the check | Not defended: a writer who poisons one of `N` checkable outputs escapes a check of `n` with probability up to `(N - n) / N`, and outputs this JDK cannot compile are never checked. The trust in compiled outputs is the trust in the cache's writer. Raise `--check-outputs` or leave out `--trust-outputs` where the writer is not trusted |
| A tree imported for a lock with a forged hash, on a home that projects share | Denial of service only: the tree is written under the directory of its commit, so a later project whose lock has the true hash finds a tree that does not match and fails, naming the directory, until it is deleted. It never builds the wrong content. Give untrusted jobs their own `INGOT_HOME`, as for the other caches above |
| A pull request reads private sources or jars from `main`'s cache | Not defended: pull requests, including those from forks, can restore the base branch's cache. Do not cache private dependencies in public repositories |
| A cache switches a project to another transport | It cannot: it writes only `$INGOT_HOME`, and projects with `transport = "vendor"` or `"import"` take no sources from it |

## Symbolic links

Git stores a symbolic link as a blob with mode `120000` whose content is the target path. The
content hash covers that target string, not the file it leads to. A package that carries
`src/main/resources/key -> /home/you/.ssh/id_ed25519` hashes the same on every machine, but a
build that copies resources or compiles sources reads whatever the target is on the
consumer's machine. So no package may carry a link that can resolve outside its own tree
(ING-45, [ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md#amendment-ing-45)
rule 7), whether it is at the root of its repository or in a subdirectory:

| A link target that | Example | Outcome |
| :-- | :-- | :-- |
| Stays inside, climbing only at the start | `../../../shared/data.txt` from `src/main/resources/data.txt` | Kept, materialized as a link |
| Is absolute, or has a drive or a backslash | `/etc/passwd`, `C:\x`, `..\x` | Refused |
| Climbs above the package root | `../../secret.txt` from `src/escape` | Refused |
| Climbs after a name | `here/here/../..` | Refused, even when it looks inside: where `a/..` leads depends on whether `a` is itself a link |
| Is empty | | Refused |

The rule is checked on the git tree before anything is written, so a refused package fails on
every machine alike. Writing a tree follows three more rules:

- **Names that fold into one are refused.** On macOS and Windows, `A` and `a`, or `é` composed
  and decomposed, name the same file. A tree with two such paths (a link `A -> .` and a
  directory `a/`) is refused on every machine before anything is written, case-sensitive ones
  included.
- **Nothing is written through a link.** Every directory on the way to a file is created one
  name at a time, and a name that already exists must be a real directory, never a link.
  Regular files are written first and links last.
- **Links are checked where they landed.** Before the tree is used, each link's real directory
  must be at least as deep as its target climbs.
- **Names Windows cannot hold are refused.** See [below](#names-windows-cannot-hold).

The command fails and names the package, the commit, the link and its target:

```text
error: github.com/acme/lib at commit 4be1c3a0f2d9 contains the symbolic link src/escape -> ../../secret.txt, which points outside the package. A package may only link to files inside its own tree, which its content hash covers (docs/security.md#symbolic-links).
```

Bundles, vendored trees and [cache directories](#cache-directories) carry regular files only
and refuse every link ([bundle.md](bundle.md#symbolic-links)).

**How common links are.** A survey of 30 large Java repositories (Guava, Spring Framework and
Boot, Netty, Kafka, Elasticsearch, Hadoop, Quarkus, Keycloak, Kotlin, Gradle, Spark and others;
about 500,000 files at their default branch, read from git trees without a checkout) found 31
links in 7 repositories, none absolute and none leaving its repository: documentation includes,
test resources and agent configuration files (`CLAUDE.md -> AGENTS.md`). As root packages, none
of them would be refused. As subdirectory packages, links between modules (Keycloak's
`testsuite/model/src/test/resources/kerberos -> ../../../../integration-arquillian/...`) leave
the subdirectory, as they already did under ADR-0016.

**Security fix in 0.7.0.** Ingot 0.5.0 and 0.6.0 wrote a tree's entries in git order and
followed links while writing. On a case-insensitive or normalizing file system (macOS APFS,
Windows) a package could fold a directory of its tree onto a link it carried and make
`ingot lock`, `ingot fetch`, `ingot ide sync` or a Gradle or Maven sync write files anywhere the
user can write, before any build ran. Since 0.7.0 trees are written as described above, and
trees imported from a [cache directory](cache.md) are written the same way. Update, and delete
`~/.ingot/src` if an untrusted package was ever resolved on macOS or Windows.

**Behavior change in 0.7.0.** Earlier releases refused escaping links only in subdirectory
packages. A root package whose tree holds an escaping link now fails `ingot lock`, `fetch`,
`model` and the bridges, also when `ingot.lock` already pins it; there is no override. Ask the
package's maintainer to replace the link with a copy of the file, or pin an earlier commit
without it. Verification records written by earlier releases are not trusted: each cached tree
is hashed and checked once more on its first use, then recorded again
([verify once](lockfile.md#verify-once)).

### Names Windows cannot hold

Windows cannot create some names, and silently changes others: `CON`, `PRN`, `AUX`, `NUL`,
`CONIN$`, `CONOUT$`, `COM0` to `COM9` and `LPT0` to `LPT9` (also `COM¹`, `COM²`, `COM³` and
the same for `LPT`) name devices in every directory, with any extension and in any case
(`aux.properties`, `Nul.txt`); a trailing dot or space is dropped (`notes.` is `notes`); `:`
names an alternate data stream; NTFS refuses `<`, `>`, `"`, `|`, `?`, `*` and the control
characters; and a name in the form of an 8.3 short name (`GIT~1`, `LONGDI~1.TXT`) may be resolved
by Windows to another file of the same directory. Since ING-65 ([ADR-0028](adr/0028-windows-support.md)) a tree with such a name is
refused on every system, before anything is written, with the same message, so a package never
resolves on Linux or macOS and fails on Windows, and a lock means the same thing everywhere:

```text
error: example.com/acme/lib at commit 1a2b3c4d5e6f has the path src/main/resources/aux.properties, whose name aux.properties is the reserved device name aux, which Windows cannot hold; a tree with it is refused on every system (ADR-0028, docs/security.md#names-windows-cannot-hold)
```

This is an intended breaking change before 1.0: a package that resolved before and carries such a
name (`aux.c`, `con.go`, `:` in a file name) fails after the upgrade, also when `ingot.lock`
already pins it. There is no override; ask the maintainer to rename the file, or pin a commit
without it. Names that only resemble a device name (`console`, `aux-docs`, `COM10`) or a short
name (`backup~`, `a~b`) are kept.

## Windows

The core runs on Windows inside the Gradle plugin and the Maven extension
([ADR-0028](adr/0028-windows-support.md)). Where Windows has no POSIX modes, Ingot uses its ACLs:

- **Private directories.** The directory `git verify-tag` runs in ([trust policy](trust.md)) is
  created in `INGOT_HOME/tmp` with a random name, never in a shared temporary directory, with an
  ACL that has a single entry, the current user with full control, inherited by what is created
  inside; the entries Windows would inherit from the parent are dropped. The ACL is read back, and
  the check fails if it holds anything else, or if the directory is not empty once it is private.
  Every file and directory inside is created new, so an entry another process planted there (a
  keyring, an allowed signers file, a repository configuration) fails the check instead of being
  used. On POSIX systems the directory is mode `0700`, with the same rules. `INGOT_HOME/tmp` itself
  must pass the owner check below (on POSIX systems: belong to you and not be writable by group or
  others), or no tag is verified.
- **Owner checks.** Where POSIX systems check that a file belongs to you and is not writable by
  group or others (`INGOT_GIT`, the [workspace root](#workspace-discovery)), Windows checks that it
  belongs to you, to Administrators or to LocalSystem (or, for `INGOT_GIT`, to TrustedInstaller),
  and that no entry of its ACL lets anyone else write it, delete it or change its ACL or owner;
  an entry whose rights the JDK cannot name (`GENERIC_ALL`, `GENERIC_WRITE`) counts as a write.
  Principals compare by SID, but the JDK finds a principal only by its name, and names change with
  the language of Windows (`Administradores`, `Administratoren`). So the first owner check of a
  process runs `%SystemRoot%\System32\whoami.exe /groups` once, by that absolute path and never
  from `PATH`, and reads the names of your groups by SID. LocalSystem and TrustedInstaller have
  names that do not change with the language. You are found as `USERDOMAIN\user`.
  **Remaining cost:** `whoami` lists Administrators only when you are a member. If it is not, if
  `whoami` is unavailable, or if it fails or takes more than 5 seconds, Ingot tries the English name
  `BUILTIN\Administrators`. On a Windows in another language, a file that Administrators owns is
  then refused rather than trusted, unless LocalSystem or TrustedInstaller owns it.
  These checks apply to `INGOT_GIT`, to the workspace root and to `INGOT_HOME/tmp`. The git that
  `PATH` finds is not checked, on any system: like the rest of `PATH`, it is your configuration
  ([the git binary](#the-git-binary)).
  A workspace root in `C:\`, where every authenticated user may create files, is therefore not
  used.
- **Long paths.** Git runs with `core.longpaths=true`, passed by Ingot on the command line, so
  trees under `%USERPROFILE%\.ingot` deeper than 260 characters can be fetched. Java needs no
  setting for long paths; other tools that read those trees may need `LongPathsEnabled` set in
  `HKLM\SYSTEM\CurrentControlSet\Control\FileSystem`.
- **Files in use.** An antivirus scanner or an open jar can make a delete or a rename under
  `INGOT_HOME` fail for a moment. Ingot retries for about 1.5 seconds and then fails with a message
  that names the file and the likely holder; it never leaves a partly written entry under its final
  name ([store.md](store.md#windows)).
- **Read-only files.** Store entries, tree files and compiled outputs carry the DOS read-only
  attribute where POSIX systems use mode `0444` (ING-88). It stops accidental writes, not a user,
  a process or an administrator that clears it on purpose. Ingot clears it only on a file it is
  removing, only inside `INGOT_HOME` or a project directory it writes, never through a link or a
  junction, and then marks the store entry that may share the file's record again
  ([store.md](store.md#the-read-only-mark-on-windows)).
- **Line endings.** Trees are read from git objects, never from a checkout, so `core.autocrlf`,
  `core.eol` and `.gitattributes` never change what is hashed or written; a test locks a package
  with all three asking for CRLF and gets the committed bytes.

## Workspace discovery

A command run in a workspace member's directory uses the workspace root above it
([manifest.md](manifest.md#commands-in-a-member-directory)). The root decides what the member
builds with: its dependencies, its Maven repositories and its lock. So the search only accepts a
root that the member's own repository holds and that the user controls:

- It stops at the nearest directory with a `.git` entry, the member's repository root, and finds
  nothing outside any repository. A `/tmp/ingot.toml` or a manifest in a shared home that lists
  `members = ["myproj"]` never claims a checkout below it.
- A root directory or `ingot.toml` owned by another user, or writable by everyone, is not used.
- Members are directories of the checkout: a member that is a symbolic link is refused, and
  `ingot ide sync` never writes, lists or deletes through a link, so a repository that commits
  `.project`, `.classpath` or `.idea` as links cannot make it write outside the checkout.

## Reporting a vulnerability

While the repository is private, report issues directly to the maintainer. A public
security policy ships with the public release (ING-18).
