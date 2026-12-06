# Guarantees and non-guarantees

This page states, property by property, what Ingot guarantees, under which exact condition,
what it does not guarantee, and where in the code the check lives. Every row links to the
guide that explains it in depth. Where this page and a guide disagree, the guide and the code
are right and this page is a bug: please report it.

It describes the current `main` branch (the 0.11 line). A guarantee that depends on a flag or a
setting says so; a row without a condition holds in every mode (CLI, Gradle plugin, Maven
extension) and on every operating system.

## Terms used below

| Term | Meaning |
| :-- | :-- |
| Reading the host | A command lists tags or fetches from a package's git host: `--refresh` (`-Pingot.refresh=true`, `-Dingot.refresh=true`), `ingot resolve`, `ingot outdated`, a manifest change that touches the package, a commit missing from the cache, an empty `$INGOT_HOME` |
| Fast path, settled packages | The lock and the local cache answer without reading the host ([fast path](lockfile.md#the-fast-path), [settled packages](lockfile.md#settled-packages)). Most commands take one of them |
| `--locked` | The command fails on any difference between resolution and `ingot.lock` and never writes it. Gradle `-Pingot.locked=true`, Maven `-Dingot.locked=true` |
| `--verify` | Trust no verification record: hash every cached tree again from the mirror and from disk. Gradle `-Pingot.verify=true`, Maven `-Dingot.verify=true` |
| Trust mode | `[trust] mode` of the root manifest: `off` (the default without trust tables), `report` (warn) or `require` (fail) ([trust policy](trust.md)) |
| `$INGOT_HOME` | The machine cache (`~/.ingot`): mirrors, store, trees, records, compiled outputs |

## Threat model at a glance

| Who | What they can do | What Ingot does about it |
| :-- | :-- | :-- |
| A git host or account, before the first lock | Serve any commit under any tag | Nothing without a trust policy: the first `ingot lock` records what the host serves. With `mode = "require"`, only a tag signed by a key you listed is accepted, and with `bind = "message"` only one that names the package |
| A git host or account, after the lock | Move or delete a tag, rewrite history | The locked commit and content hash keep being built; the move fails the next command that reads the host ([property 2](#2-authenticity-of-tags)) |
| A pull request author | Edit `ingot.toml`, `ingot.lock`, a vendored tree, the workflow | Offline checks catch any file that disagrees with the lock. A lock forged consistently with its tree passes offline checks and is caught by review of the lock diff or by a run that reads the hosts. A pre-merge export of its lock reads only repositories the export policy allows ([property 8](#8-credential-isolation-in-ci)) |
| Anyone who can write `$INGOT_HOME` | Edit trees, records, mirror objects, compiled jars | Inside the trust boundary. Caught only by `--verify` (sources) and `-Pingot.verify=true` (output jars), and only while the mirror objects are intact |
| The writer of a CI cache directory | Supply sources and compiled jars | Sources are checked file by file against the lock. Jars are trusted only with `--trust-outputs`, as far as you trust the writer |
| A package maintainer | Ship malicious code, an annotation processor, a prebuilt jar | Ingot runs no package build script. Processors run only with your consent. Prebuilt jars are used only on your opt-in and the word of a signer you trust. The code itself is not checked |
| Code already running as you | Anything you can do | Out of scope |

## 1. Integrity of inputs

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| Every git package tree a build uses has the content hash `ingot.lock` records for its commit (SHA-256 over every file's path and SHA-256), or the command fails | A lock exists. The tree is hashed when it is written into `$INGOT_HOME`, when it is first found there, and on `--verify`; later commands trust its verification record ([property 9](#9-integrity-of-the-local-store-and-cache)) | That a cached file was not edited in place after it was hashed (until `--verify`). Executable bits (not hashed). That the code is safe | `ingot-core`: `hash.ContentHash`, `source.git.GitSource`, `source.git.TreeRecords`, `Workspace` | [Content hash](lockfile.md#the-content-hash), [verify once](lockfile.md#verify-once) |
| The build list is exactly the one in `ingot.lock`: a new, removed or changed package fails the command and nothing is written | `--locked` | Without `--locked`, `ingot lock` and the bridges rewrite the lock when the manifest asks for something else. That the lock itself is genuine: its digests (`inputs`, `maven-inputs`, `[[processor-path]]`) are plain SHA-256, so a hand-edited lock with recomputed digests passes offline checks | `ingot-core`: `Workspace`, `lock.Lockfile` | [Verification rules](lockfile.md#verification-rules), [re-resolving](ci.md#re-resolving-from-the-manifests) |
| A vendored or imported bundle is checked file by file against `ingot.lock` each time a command starts: a changed, added or missing file, a link or a bundle for another lock fails | `transport = "vendor"` or `"import"` in the manifest; for an import, this machine's import record | Files swapped between the check and the compiler reading them. A pull request that changes `ingot.lock` and the bundle consistently: offline checks cannot tell, `--refresh` with credentials can | `ingot-core`: `bundle.Bundle`, `bundle.BundleSource`, `ImportRecords` | [Bundle verification](bundle.md#verification), [threat model](bundle.md#threat-model) |
| A locked Maven artifact whose file has another SHA-256 fails the build, and the file is deleted | Standalone mode (`ingot build`, `test`, `run`, `package`) | The first resolution and every new version trust the repository order, with Maven Central first, unless private groups are pinned to their repository. In bridge mode Maven artifacts are resolved and checked by Gradle or Maven, not pinned by Ingot | `ingot-maven-resolver`: `maven.MavenResolver`, `maven.ResolverSession`; `ingot-core`: `lock.MavenLock` | [Maven artifacts](security.md#maven-artifacts-in-standalone-mode) |
| An annotation processor runs only when the root manifest allows it for that package, and only with jars whose SHA-256 the lock pins | `[allow-processors]` in the root manifest. In bridge mode, `ingot.locked` makes a new jar fail instead of being recorded | That a processor is safe. The first download of a processor jar. IntelliJ compiling Gradle projects with its own compiler. A process running as you that swaps a jar in `~/.gradle` or `~/.m2` between check and load | `ingot-core`: `processor.Processors`, `lock.ProcessorPath`; `ingot-gradle-plugin`: `VerifyProcessors`; `ingot-maven-extension` | [Annotation processors](security.md#annotation-processors) |
| Resolution, locking, fetching, the model and the language server run no code from a dependency | Always | Code that your build, your tests or your application run later | `ingot-core` (packages have no build scripts) | [Security model](security.md#what-ingot-guarantees) |

## 2. Authenticity of tags

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| A tag that points at another commit than the lock records is an error, never an update | When Ingot reads the host. The fast path and settled packages do not read it: they keep building the locked commit and its verified content, and the move is reported by the next host read | Detection on every command. A moved tag goes unnoticed until something reads that host: run `ingot lock --locked --refresh` on a schedule, or `ingot outdated` | `ingot-core`: `Workspace`, `resolve.Resolver`, `source.git.GitSource` | [What the fast path checks](lockfile.md#what-it-checks-and-what-it-does-not), [drift watch](ci.md#drift-watch) |
| Each locked tag is signed by a key the root manifest trusts for that package (SSH or OpenPGP), checked with `git verify-tag` in a private directory that holds only that rule's keys; the signer is recorded in `ingot.lock` and enforced offline by every command that builds from the lock | `[trust] mode = "require"` with a rule for the package. `report` only warns. `off`, or no trust tables, checks nothing | Who published a tag, without a trust policy: the first `ingot lock` trusts the host. gitsign (X.509) signatures (unsupported, refused in `require`). A compromised trusted key. A tag signed anew at the same commit, until the host is read. Anyone who can write `$INGOT_HOME` (mirror objects, signature records) | `ingot-core`: `source.git.TagVerifier`, `source.git.SignatureRecords`, `TagTrust`, `trust.TrustPolicy` | [Trust policy](trust.md), [limits](trust.md#threat-model-and-limits) |
| A change of signer is never accepted silently: `ingot lock` fails and writes nothing; it takes `--refresh --accept-signer <path>=<signer>`; `--locked` and the bridges never accept it | `report` or `require` mode | A signer change through a deleted `[[package]]` entry or by switching the mode to `off`: both are accepted, and visible only in the diff | `ingot-core`: `TagTrust`, `Workspace` | [Signer changes](trust.md#signer-changes) |

## 3. Binding to a package

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| A tag counts only when its signed message holds `ingot-package: <package path>` for the locked path, so a sibling package's tag signed by the same key is refused | A table-form rule with `bind = "message"`, in `require` mode (`report` warns) | Binding without `bind`: a signature covers the commit, the tag name and the message, not the repository. Under a prefix rule, whoever controls one repository's host can serve a sibling's tag of the same name, signed by the same key. An organization cannot enforce `bind` through its policy file: a manifest rule with the same or a narrower key replaces it | `ingot-core`: `source.git.TagVerifier` (`TagVerifier.parse`), `TagTrust` | [Binding](trust.md#binding-a-signature-to-the-package) |
| A tag whose signature block could be read two ways (indented or CRLF armor lines, text after `-----END`, several blocks) is refused, so no text appended after a signature is read as signed | Any rule, bound or not | | `ingot-core`: `source.git.TagVerifier` | [Binding](trust.md#binding-a-signature-to-the-package) |
| A bundle without a git mirror (vendored or imported) keeps the lock's signer for a bound rule only if that entry was recorded with `binding = "message"` | A bound rule and `transport = "vendor"` or `"import"` | That the tag was checked again: there is no tag to read; `--refresh` reads git | `ingot-core`: `TagTrust` | [Recorded signer](trust.md#the-recorded-signer-is-enforced) |
| A prebuilt statement is recorded only when it names the locked package path and version | `[prebuilt] use = "signed"` | | `ingot-core`: `Prebuilts` | [When an asset is used](prebuilt.md#when-an-asset-is-used) |

## 4. Reproducibility of resolution

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| The same manifests and the same `ingot.lock` give the same build list, with no git network call | `inputs` matches the manifests and `$INGOT_HOME` holds every locked commit (the fast path); otherwise the lock still pins every commit and hash, and a difference fails under `--locked` | That a repository stays available: a deleted repository cannot be fetched on a machine without it in its cache (vendor what is critical) | `ingot-core`: `Workspace`, `lock.Lockfile` | [Fast path](lockfile.md#the-fast-path) |
| After a manifest edit, settled packages give the build list a full online resolution gives, at any `INGOT_JOBS` | No tag that resolution reads was moved or deleted on its host since the mirror was last written | The same versions across a moved or deleted tag: until a host read, the mirror's tags stand | `ingot-core`: `resolve.Resolver` | [Settled packages](lockfile.md#settled-packages) |
| Without a lock, minimal version selection selects the same versions from the same manifests: never the newest tag, only the highest version some manifest requires | No required tag was moved or deleted on its host | Same commits or content: that is what the lock adds. Resolving next year from manifests alone gives the same versions, not necessarily the same bytes | `ingot-core`: `resolve.Resolver` | [ADR-0003](adr/0003-minimal-version-selection.md) |
| A lock means the same on every operating system: tree names Windows cannot hold are refused everywhere, and line-ending settings never change what is hashed | Always | | `ingot-core`: `SafeTree`, `source.git.GitSource` | [Names Windows cannot hold](security.md#names-windows-cannot-hold), [line endings](security.md#windows) |
| Maven artifacts and processor paths resolve to the versions the lock pins | Standalone mode, with `--locked` | In bridge mode Gradle and Maven mediate with their own rules: a processor's dependencies can resolve to other versions in each, and the lock keeps the entries of the last build | `ingot-maven-resolver`; `ingot-core`: `lock.MavenLock`, `lock.ProcessorPath` | [Annotation processors in the lock](lockfile.md#annotation-processors) |

## 5. Reproducibility of builds and outputs

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| A package compiled by Ingot gives the same jar bytes for the same inputs: sorted entries, a fixed time, and a key over the recipe, the JDK vendor and version, the options, `--release`, the sources and the closure it compiles against | Binary mode of the Gradle plugin, and standalone mode. The same JDK build | The same bytes across JDKs: `javac` output is not guaranteed identical across JDK builds, so another JDK is another key. Bytes an annotation processor generates non-deterministically | `ingot-core`: `output.OutputCache`, `output.JavaCompilation`; `ingot-build`: `Jars`, `Javac` | [Binary mode](gradle-plugin.md#binary-mode), [standalone layout](standalone.md#layout) |
| Only the inputs: the locked sources reach your build tool as in the first row of [property 1](#1-integrity-of-inputs) | Gradle source mode and the Maven extension | Reproducible package jars: your Gradle or Maven configuration decides (`isPreserveFileTimestamps`, `project.build.outputTimestamp`). Your own project's jars, in every mode | Your build tool | [Build customization](build-customization.md) |
| `ingot sbom` writes the same bytes for the same lock, manifests, POMs, Ingot version and timestamp | `--timestamp` or `SOURCE_DATE_EPOCH` set | The same document without a fixed timestamp | `ingot-core`: `sbom.Sbom` | [Reproducible output](sbom.md#reproducible-output) |

"Same manifest, same build" therefore holds for the source inputs (with a lock) and for the
jars Ingot compiles (on the same JDK), not for everything a build produces.

## 6. Attestation of binaries

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| A compiled output in `$INGOT_HOME/build` was compiled on this machine, from verified sources, under a key that names everything it depends on; its record holds the SHA-256 of both jars | Outputs this home compiled itself | That it was not edited after it was written: the Gradle plugin trusts an output that exists, and checks its jars only with `-Pingot.verify=true` | `ingot-core`: `output.OutputCache`; `ingot-gradle-plugin`: `StoreOutput` | [Compiled outputs](store.md#compiled-outputs) |
| A jar from a cache directory is imported only when its key, computed again here from this lock and the verified sources, is its name, its closure is complete, and a random sample of `n` outputs (default 1) compiles again here to the same bytes | `ingot store import --trust-outputs` | Proof: a writer who poisons one of `N` checkable outputs escapes with probability up to `(N - n) / N`. Outputs that need Maven artifacts or another JDK are never checked. The trust in imported jars is the trust in the cache's writer | `ingot-core`: `output.OutputTransport`, `CacheTransport` | [Outputs trusted only from a trusted writer](cache.md#outputs-trusted-only-from-a-trusted-writer) |
| A prebuilt jar is used only when the lock records a signer and a statement read from the verified signed tag, the tag is verified again from the local mirror when the asset is downloaded (never from a record), and both assets have the stated SHA-256; otherwise the package is compiled from source | `[prebuilt] use = "signed"`, a trust mode other than `off`, a public GitHub repository, and an asset that qualifies (same recipe, release and closure, no Maven artifacts or processors) | That the jar was built from the locked source: no reproduced-build check yet ([ING-55](https://github.com/romulofebasi/ingot/issues/100)). A compromised signer. The same bytes your JDK would compile: the maintainer's JDK is not checked | `ingot-core`: `Prebuilts`, `output.Prebuilt`, `prebuilt.GitHubReleases`, `prebuilt.ReleaseAssets` | [Prebuilt binaries](prebuilt.md#what-it-protects-against-and-what-it-does-not) |
| Ingot's own release archives are listed in `SHA256SUMS`, and the Gradle plugin and Maven extension are signed with the Febasi Releases key. From the release after v0.12.0, the archives and `SHA256SUMS` carry a build provenance attestation signed by `release.yml` | The install scripts check the checksum; they verify the attestation only with `INGOT_VERIFY_ATTESTATION=1`; the `ingot init --library` workflows verify it when the release they pin has one; signatures are yours to check | That a checksum downloaded next to the archive proves more than the transfer. That the release workflow, or the code at the tag, was not itself compromised: the attestation says where and from what the archive was built, not that the build was benign. Accepted risks: the attestation identifies the release workflow (`release.yml`, its `attest` job), not the native build runners that produced the archives, which it trusts through the artifacts they hand over; and anyone who can push a `v*` tag can obtain a valid attestation for what that tag builds, so the tag protection rules on `v*` are the control | `scripts/install.sh`, `scripts/install.ps1`, the release workflow, `ingot-cli`: `adopt.Library`, `adopt.IngotArchives` | [Checking what you install](install.md#checking-what-you-install), [build provenance](install.md#build-provenance) |

## 7. Confidentiality of private sources

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| No Ingot service, no telemetry, no usage ping, no version check of Ingot itself. Network traffic goes only to the git hosts of your manifests and lock, the Maven repositories the root manifest names plus Maven Central (standalone mode), and GitHub release downloads | Prebuilt downloads only with `[prebuilt] use = "signed"`, and they are anonymous, so a private repository's package is compiled from source | Anything about what your git, your build tool or your own code sends | `ingot-core`; `ingot-maven-resolver` | [Privacy](freshness.md#privacy), [where assets come from](prebuilt.md#where-assets-come-from) |
| Nothing | Trusted export | Confidentiality from the pull request: the pull-request job runs its own code next to the imported sources and can read, print or upload them. In a public repository, or one that builds fork pull requests, do not export libraries that must stay confidential | | [What it protects, and what it does not](trusted-export.md#what-it-protects-and-what-it-does-not) |
| Nothing | CI caches | A pull request, from a fork too, can restore the base branch's cache, with the sources and jars of private dependencies. Do not cache them in public repositories | | [Cache scopes](cache.md#github-actions-cache-scopes) |
| Nothing | Vendoring | Vendored sources are committed, so they are as visible as the repository | | [Vendoring](vendor.md) |

## 8. Credential isolation in CI

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| Ingot never reads, stores, forwards or prints git credentials: it runs the system `git` with prompts disabled, and git authenticates with your SSH key or credential helper | Git sources, every mode | That your git configuration is safe. Maven repository credentials in standalone mode are the exception: Ingot reads them from `INGOT_MAVEN_<ID>_USERNAME` and `_PASSWORD` or from `$INGOT_HOME/maven/credentials.toml` | `ingot-core`: `source.git.GitRunner`; `ingot-maven-resolver`: `maven.Credentials` | [Security model](security.md#what-ingot-guarantees), [Maven credentials](security.md#maven-artifacts-in-standalone-mode) |
| A git URL with user information (a user name, a password or a token) in `https://`, `git://` or `http://` is refused in a manifest, in `ingot.lock` and by the git source, and diagnostics show user information as `<redacted>` | Always | | `ingot-core`: `source.GitUrl`, `source.git.GitRunner` | [Git URLs](security.md#git-urls) |
| `credentials.toml` is used only when it is a regular file owned by you and readable by nobody else, checked again after it is read | POSIX systems | Windows: its owner and permissions are not checked; protect it with the profile's ACLs or use the environment variables | `ingot-maven-resolver`: `maven.Credentials` | [Maven artifacts](security.md#maven-artifacts-in-standalone-mode) |
| The pull-request job holds no library git credential (it keeps the platform's scoped token): `ingot fetch --import` runs no git process, contacts no host, and checks the bundle against the checkout's `ingot.lock`; a committed `.ingot/import` without this machine's import record is refused | `transport = "import"`, and a workflow where only a protected-branch job holds the read-only credential (the example uses a GitHub environment restricted to `main`) | A workflow that gives the secret to a job that runs pull-request code. Confidentiality of the sources ([property 7](#7-confidentiality-of-private-sources)). A pull request that changes `ingot.lock` and supplies a matching bundle builds its own code | `ingot-core`: `ImportRecords`, `bundle.Bundle`; the workflow | [Trusted export threat model](trusted-export.md#threat-model) |
| A pre-merge export reads only repositories its export policy allows: every entry of the lock must have a canonical URL (no encoding, no `.` or `..` segment, no local path) under an allowed host, path prefix and scheme, before any git process starts; then each tag must name the locked commit and version on its host before any tree is fetched, and git follows no HTTP redirect, so a renamed repository needs its new URL in the lock. Tagged versions pass; a `rev` entry passes only unchanged from the base lock with `packages = "base"`, never with `packages = "any"`. With `packages = "base"`, every package must be in the base lock, unchanged or at a higher version, unless named with `--allow-new`. A refusal names the package and the rule. In every mode, reading a lock fails when a tagged entry's version is not its tag's | `ingot fetch --export --policy <file>`, with the policy file and `--base-lock` taken from the protected branch | That the workflow passes `--policy`, or reads the policy from the protected branch. That the approval meant anything: the maintainer gate is the workflow's (a GitHub environment with required reviewers), not Ingot's. Which tagged release of an allowed repository is wise. Host aliases and `url.insteadOf` rewrites in the worker's own git and ssh configuration. Confidentiality of the sources ([property 7](#7-confidentiality-of-private-sources)) | `ingot-core`: `bundle.ExportPolicy`, `Workspace`; the workflow | [Pre-merge export](trusted-export.md#pre-merge-export), [ADR-0034](adr/0034-pre-merge-export.md) |
| A vendored build needs no credential and runs no git process | `transport = "vendor"` and a lock with an `inputs` digest for the current manifest; otherwise resolution reads tags from the hosts first | That a forged lock with a matching tree is caught offline | `ingot-core`: `bundle.BundleSource`, `Workspace` | [How builds use it](vendor.md#how-builds-use-it) |
| Nothing | Self-hosted runners shared by pull-request and protected-branch jobs | Pull-request code can write `$INGOT_HOME` and poison later jobs. Give each kind of job its own `INGOT_HOME`, or use ephemeral runners | | [CI and private repositories](security.md#ci-and-private-repositories) |

## 9. Integrity of the local store and cache

| What Ingot guarantees | Condition | What it does NOT guarantee | Enforced in | Doc |
| :-- | :-- | :-- | :-- | :-- |
| A warm command uses a cached tree only through a verification record keyed by package, commit and locked hash, with a checksum; a deleted or replaced tree directory, or a file added or removed at its top level, makes the tree be hashed again | Warm commands (no `--verify`). On Windows the JDK reports no file key, so a replaced directory is caught through its modification time only | A file edited in place, a change in a subdirectory, a record and its tree rewritten together, mirror objects rewritten: all unnoticed until `--verify` | `ingot-core`: `source.git.TreeRecords` | [What the warm path catches](lockfile.md#what-the-warm-path-catches-and-what-needs---verify) |
| Every cached tree is hashed again from the mirror and from disk and compared with `ingot.lock`; signature records are ignored | `--verify` (`-Pingot.verify=true`, `-Dingot.verify=true`) | That the hosts agree: combine with `--refresh`. A tree imported from a cache directory has no mirror and is read from its host | `ingot-core`: `Workspace`, `source.git.GitSource`, `source.git.SignatureRecords` | [`--verify`](lockfile.md#--verify) |
| Store entries are read-only (`0444`) and so are tree files (`0444`, or `0555` for executables), entries are written atomically, and a reused entry is compared byte for byte with what git serves before it is linked into a new tree | POSIX systems | A tool that changes the mode first. With hard links (`auto` on Linux and NTFS), a write through one tree changes the entry and every tree linked to it, unnoticed by warm commands until `--verify` | `ingot-core`: `store.Store`, `HomeFiles` | [Hard links](store.md#hard-links), [concurrency](store.md#concurrency) |
| The same files carry the DOS read-only attribute, and Ingot clears it only on a file it is removing inside `INGOT_HOME` or a project directory it writes, never through a link or junction | Windows (ING-88) | A user, process or administrator that clears the attribute. Volumes that refuse it (some NAS, SMB or WebDAV drives): best effort, one warning. The other links of an entry stay writable for the duration of one delete | `ingot-core`: `HomeFiles`, `store.Store`, `StoreMaintenance` | [The read-only mark on Windows](store.md#the-read-only-mark-on-windows) |
| Sources imported from a cache directory are checked file by file against the checkout's `ingot.lock` before they are written; links, unknown files and paths that escape the tree are refused | `ingot store import` | After the import, the tree is a cached tree like any other (first row) | `ingot-core`: `CacheTransport`, `bundle.Bundle` | [Cache directories](security.md#cache-directories) |
| FAT and exFAT volumes are refused for `INGOT_HOME`, bundles and cache directories, so AppleDouble files are never skipped or built | macOS | Network file systems that keep `._` files: not refused by type; verification fails on the first such file | `ingot-core`: `Volumes` | [Volumes without extended attributes](store.md#volumes-without-extended-attributes) |
| Records of verified signatures and of Maven files protect against stale state | Always | Anyone who can write `$INGOT_HOME`. On Windows a Maven file's record relies on its size and modification time only | `ingot-core`: `source.git.SignatureRecords`; `ingot-maven-resolver` | [Verify once (tags)](trust.md#verify-once), [Maven artifacts](security.md#maven-artifacts-in-standalone-mode) |

## How to get the strongest guarantees

- [ ] **Require signed, bound tags.** `[trust] mode = "require"`, with `{ signers = [...], bind = "message" }`
  rules (or exact-path rules with one signer per package). Adopt with `report` first
  ([adopting it](trust.md#adopting-it)).
- [ ] **Build locked in CI.** `ingot lock --locked`, `-Pingot.locked=true`, `-Dingot.locked=true`,
  so no CI build changes the lock or records a new processor jar ([the gate](ci.md#the-gate)).
- [ ] **Read the hosts on a schedule.** The drift template runs `ingot lock --locked --refresh`
  daily ([drift watch](ci.md#drift-watch)); use `ingot build --locked --refresh` for standalone
  projects with `maven:` dependencies or processors, and `ingot outdated` by hand.
- [ ] **Verify restored caches.** Start release builds from an empty `$INGOT_HOME`; otherwise run
  `ingot fetch --verify` (or the bridges' `ingot.verify`) after restoring one. Cache a
  [cache directory](cache.md), not `$INGOT_HOME`, and import compiled outputs only from a cache
  that trusted jobs alone write.
- [ ] **Keep credentials out of pull-request jobs.** Vendor, or use the
  [trusted export](trusted-export.md) from a protected-branch worker; not in public repositories
  for libraries that must stay confidential. Export a pull request's lock only through the
  [pre-merge export](trusted-export.md#pre-merge-export): `--policy` with `packages = "base"`,
  behind an environment with required reviewers.
- [ ] **Use prebuilt jars only signed.** `[prebuilt] use = "signed"` is the only mode that
  downloads; leave it `off` where you need every jar compiled from the locked source.
- [ ] **Pin the JDK** that compiles (the Gradle daemon's, the CLI's), so outputs are reproducible
  and shared, and so `--check-outputs` can check them.
- [ ] **Pin private Maven groups** to their repository in standalone mode
  ([dependency confusion](security.md#maven-artifacts-in-standalone-mode)).
- [ ] **Isolate homes.** One `INGOT_HOME` per trust level on shared self-hosted runners.
- [ ] **Review every `ingot.lock` diff** as a dependency change: the lock is the anchor of every
  offline check.

## Never guaranteed

- That the code of a dependency, a processor or a prebuilt jar is safe.
- That a repository, a tag or a release asset stays available.
- That a library builds as an Ingot package: Ingot runs no library build, so generated sources,
  Kotlin or Scala and unusual layouts need adapting or are not supported
  ([which libraries Ingot can build](eligibility.md)).
- Protection against code that already runs as you, or against the `git`, JDK, `gpg` and
  `ssh-keygen` you choose ([the git binary](security.md#the-git-binary)).
