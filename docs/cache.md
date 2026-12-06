# Cache directories: CI caches and team caches

A clean CI machine starts with an empty `$INGOT_HOME`: it fetches every locked package from its
host and compiles every package that binary mode needs, work that the previous run on `main`
already did. A **cache directory** carries that work from one machine to another (ING-33,
[ADR-0012](adr/0012-global-content-addressed-store.md) rule 4): the source trees of a lock and
the compiled packages of binary mode, written by `ingot store export` and read by
`ingot store import`.

```console
# after a build on main
$ ingot store export ingot-cache --prune
exported 12 source trees and 12 compiled packages to /runner/ingot-cache (0 already there, 0 removed)

# on a clean machine, before the build
$ ingot store import ingot-cache --trust-outputs
imported 12 source trees (0 already here) and 12 compiled packages (0 already here) from /runner/ingot-cache
checked 1 compiled package by compiling again: identical
$ ./gradlew build -Pingot.locked=true      # no git host is asked, no package is compiled
```

With the cache directory of the previous run, a clean run of a generated 30-package graph in binary
mode took 2.0 s (import 1.8 s, most of it the default check, build 0.2 s) against 6.8 s cold
([measurements](benchmarks.md#cache-directories-ing-33)).

## What it holds

```
ingot-cache/
├── ingot-cache                 "ingot.cache/1": marks the directory and its format
├── sources/<digest>/           one locked package, as a one-package bundle
│   ├── ingot.provenance        kind = "cache": the lock entry and the SHA-256 of every file
│   ├── .gitattributes
│   └── <package path>@<version>/...
└── outputs/<key>/              one compiled package, a copy of $INGOT_HOME/build/<key>
    ├── ingot-output            its record: the key, the package, the JDK, the jar digests
    └── repo/...                jar, sources jar, POM, Gradle module metadata
```

- A **source entry** is a [bundle](bundle.md) of one package, in the same format and checked by
  the same code as a vendored tree or an exported bundle. Its directory is named by the
  digest of a lock that holds only that package's `[[package]]` entry
  ([`lock` digest](bundle.md#ingotprovenance)), and its record names the same digest.
- An **output entry** is an entry of the [output cache](store.md#compiled-outputs), named by its
  key: the SHA-256 of the recipe, the JDK, the options, the package's `module` name, and the
  commit and content hash of the package and of everything it compiles against. The record names the JDK identity that entered
  the key (`compiler`, written since this version), so the importer can compute the key again.
- Nothing else belongs in the directory. `store export` refuses to write into a directory with
  anything else in it; `store import` skips a stray file or a misnamed entry with a warning, since
  no lock reads it and one bad entry of a shared cache must not stop every project. An entry that
  the importing lock uses is always checked, and any fault in it is an error.

### One format with trusted export

ING-15 already had a verified source format: the bundle of [trusted export](trusted-export.md).
A cache directory does not add a second one. Its source entries **are** bundles (kind `cache`),
one per package instead of one per lock, so that a cache written for one lock still serves the
packages that did not change in the next one. What differs is where the result goes and what
opts in:

| | Trusted export (`fetch --export` / `--import`) | Cache directory (`store export` / `import`) |
| :-- | :-- | :-- |
| Purpose | Give a job without the libraries' git credentials the private sources | Skip work another machine already did |
| Destination | `.ingot/import` in the project, the project's source | `$INGOT_HOME`, the machine cache; nothing in the project |
| Opt-in | `transport = "import"` in `ingot.toml` plus an import record | The command; the project keeps `transport = "git"` |
| Unit | One bundle for the whole lock | One bundle per package, plus compiled outputs |
| Sources verified against `ingot.lock` | Every file, on every build | Every file, once, when written into `$INGOT_HOME/src` |
| Compiled outputs | No | Only with `--trust-outputs` ([trust](#trust)) |

A project with `transport = "vendor"` or `"import"` gets its sources from its own transport
([ADR-0008](adr/0008-private-libraries-vendor-and-export.md)): `store export` writes no source
entries for it and `store import` reads none, so the cache never becomes a second way to move
private sources around a transport someone chose on purpose. Compiled outputs work for such
projects as for any other, since their keys are the same commits and content hashes.

## Commands

`ingot store export <dir> [--prune] [--include-imported]`

1. Checks `ingot.lock` against the manifest, as `ingot lock --locked` (fast path, no git when
   the home already answers).
2. Writes a source entry for every locked package, from the tree the lock was verified against,
   unless the entry is already there and verifies. A package whose tree holds a symbolic link is
   skipped with a warning; git serves it, as for [bundles](bundle.md#symbolic-links).
3. Copies every compiled output of this home whose key, computed again for this lock with the
   JDK its record names, is its own name. Outputs compiled by Ingot before this version have no
   JDK in their record and are not exported; the next build that compiles them writes it.
   An output that this home **imported** from a cache directory (its record says
   `origin cache`) is not written into `<dir>` unless `--include-imported` is given: it was
   trusted on the word of that cache's writer, and passing it on would extend that trust to
   whoever reads `<dir>` ([trust](#outputs-trusted-only-from-a-trusted-writer)). The same holds
   for an output downloaded as a [prebuilt jar](prebuilt.md) (`origin prebuilt`). One that is
   already in `<dir>` and verifies is kept, so exporting back into the directory it came from,
   as the CI example does, needs no flag.
4. With `--prune`, removes every entry the current lock does not use, so the directory holds
   one lock. Without it, entries of earlier locks stay: a team cache shared by many projects.

`<dir>` must be missing, empty, or a cache directory, and not a symbolic link. Entries are
written in a temporary directory next to `<dir>` and renamed into place.

`ingot store import <dir> [--trust-outputs [--check-outputs <n>]]`

1. Checks the layout: the marker with its exact content, and `sources/` and `outputs/` as real
   directories. Stray files and misnamed entries are skipped with a warning.
2. For every locked package whose tree this home has not verified yet, takes the entry named by
   the digest of its lock entry, if any, and checks it with every rule of
   [bundle verification](bundle.md#verification) against that entry of the checkout's
   `ingot.lock`: the same path, version, source, tag, commit and content hash, every file with its
   recorded SHA-256, nothing else. The files are then written into `$INGOT_HOME/src` through the
   store and hashed again from the bytes being written; they must add up to the locked hash.
   Entries for other lock entries are not read.
3. With `--trust-outputs`, fetches from git the locked packages the cache did not have (and only
   those), then imports the [compiled outputs](#outputs-trusted-only-from-a-trusted-writer) this
   lock needs and this home lacks. An output is imported only when every package it compiles
   against is imported with it or already compiled in this home; otherwise it is skipped with a
   warning and the build compiles it.

A package missing from the cache is not an error: the build fetches it as usual. An entry this
lock uses that fails a check is an error and stops the import; trees already written by it were
verified one by one, and no output is written unless every output this lock uses passed. A
malformed entry of another lock is skipped with a warning.

Imported trees get a [verification record](lockfile.md#verify-once) marked as imported, so the lock
fast path, `ingot fetch` and the Gradle plugin use them without a git mirror. `--verify` on such a
tree reads it from its host, since there is no mirror to compare with.

The commands are in the CLI. A Gradle-only CI installs the CLI for these two steps; the build
itself needs nothing new.

## Keys and partial hits

Every entry is keyed by what it holds, not by the lock as a whole:

- a source entry by its lock entry (commit and content hash among them);
- an output entry by its compile key, which covers the closure it was compiled against, and for a
  package with Maven artifacts the class path its host resolved.

So a cache written for an earlier lock still serves every package whose entry did not change.
When one dependency moves, its sources and the outputs of it and of the packages compiled
against it are missing; everything else is imported, and the build fetches and compiles only the
rest.

A CI cache service stores one archive per string key. Use the lock as the key and a prefix as
the fallback:

| | Value | Effect |
| :-- | :-- | :-- |
| `key` | `ingot-<os>-<jdk>-<hash of ingot.lock>` | An exact hit when the lock did not change |
| `restore-keys` | `ingot-<os>-<jdk>-` | Otherwise the most recent cache of an earlier lock: a partial hit |

The archive is still one per key; the partial hit comes from importing per entry. Export with
`--prune` before saving under a new key, so each archive holds one lock and does not grow. The JDK
is in the key because outputs compiled by another JDK have other keys and would only take space.

For a team cache (a shared directory, or an object store bucket synchronized with
`rsync` or `aws s3 sync`), export without `--prune`: entries of many locks and projects live side
by side, and a synchronization transfers only new entries.

## Compression

ADR-0012 rule 4 said "zstd bundles". A cache directory is a plain directory, and Ingot does not
compress it. Measured on a realistic set (12 source trees from the JDK's `src.zip`, 1006 files,
18.5 MiB; 12 compiled outputs from real libraries, a jar and a sources jar each, 11.9 MiB),
through `tar` on an Apple M3 Pro (APFS), median of 5 runs:

| Content | Method | Size (MiB) | Ratio | Pack (ms) | Unpack (ms) |
| :-- | :-- | --: | --: | --: | --: |
| sources | none | 18.5 | 100% | 416 | 388 |
| sources | deflate (`java.util.zip`, gzip -6) | 3.0 | 16% | 458 | 418 |
| sources | zstd -3 | 2.7 | 15% | 407 | 380 |
| sources | zstd -T0 --long=30 (`actions/cache`) | 2.6 | 14% | 407 | 377 |
| outputs | none | 11.9 | 100% | 29 | 29 |
| outputs | deflate | 10.8 | 91% | 214 | 38 |
| outputs | zstd -3 | 10.8 | 91% | 34 | 26 |
| both | none | 30.3 | 100% | 460 | 414 |
| both | deflate | 13.8 | 45% | 658 | 409 |
| both | zstd -T0 --long=30 (`actions/cache`) | 13.4 | 44% | 428 | 420 |

- Sources compress about 6 to 1 with any method; jars, already deflated, about 10%.
- zstd and deflate differ by 3% of the total size. zstd is faster on jars, which deflate spends
  CPU on for almost nothing.
- `actions/cache` already archives its path with `tar` and compresses it with `zstd -T0 --long=30`.
  An archive compressed by Ingot would be compressed a second time for nothing.

Options considered:

1. **zstd in a separate module.** The JDK has no zstd, and the core stays JDK only
   ([ADR-0005](adr/0005-jdk-only-core-and-system-git.md), [ADR-0013](adr/0013-module-boundaries.md)).
   A module with a zstd library (JNI or a pure Java port) would be a second distribution of the
   CLI for a 3% gain over deflate, a native library in the CLI's native image, and a
   decompressor of untrusted input in the process.
2. **Deflate archives in the core** (`java.util.zip`). Possible, but every archive format
   needs its own path and link rules on extraction (the zip-slip class of bugs), while a plain
   directory is checked by the same code that checks bundles, with the file system refusing what
   it refuses. And the CI cache would compress it again.
3. **A plain directory, compressed by the transport.** Chosen. `actions/cache` compresses with
   zstd; a team cache synchronizes entry by entry (`rsync -z`, object stores that compress), which
   an archive would prevent; whoever needs one file can run `tar --zstd -cf cache.tar.zst ingot-cache`.

## Trust

### Sources: never trusted

Every imported file is checked against the checkout's `ingot.lock`, which is reviewed in pull
requests, with the rules of [bundle verification](bundle.md#verification). A cache written by
anyone yields the locked bytes or an error. The limit is the one of every offline check: a pull
request that changes `ingot.lock` and supplies a matching tree builds its own code, as it can
without Ingot ([vendor.md](vendor.md#in-ci)); `--refresh` reads the hosts and catches a forged
hash.

### Outputs: trusted only from a trusted writer

A compiled jar cannot be checked against the lock: nothing in `ingot.lock` describes it. A cache
written by an untrusted job and read by a protected-branch job is a path to shipping bytecode an
attacker compiled. Ingot cannot tell who wrote a directory, so the defense has three parts:

1. **Opt-in.** `store import` reads `outputs/` only with `--trust-outputs`. Without it, compiled
   packages in the cache are reported and ignored, and the build compiles.
2. **Binding to the lock.** An output is imported only when its key, computed again on the
   importing machine from this checkout's lock, its verified sources and the JDK the record
   names, is the entry's name. A record that names another key than its directory is refused.
   The POM, the module metadata and the record written into `$INGOT_HOME/build` are generated
   locally; only the two jars come from the cache, and each must have the SHA-256 the record
   names. So a cache cannot place an output under another package, version or dependency set.
   An output of a package with Maven artifacts carries the class path its host compiled it against
   (ING-74, [ADR-0032](adr/0032-outputs-keyed-by-the-effective-class-path.md)): its key is computed
   again from the lock and that class path, so a record whose class path was changed does not give
   its name and is ignored. The class path itself is the writer's claim, which the importer cannot
   check without the artifacts; it is trusted on the same terms as the jars. An entry of such a
   package without a class path, written before ING-74, is never imported.
3. **Closures complete.** An output is imported only when every package it compiles against is
   imported with it or already compiled in this home, under the key its class path names for it
   when it has one. A writer cannot leave a dependency out to
   keep a poisoned dependent away from the check: that dependent is skipped and compiled here.
4. **A reproducibility check.** Binary mode's recipe gives the same bytes for the same inputs on
   the same JDK (sorted entries, fixed times). `--check-outputs <n>` (default 1) draws `n` outputs
   at random among **all** the outputs to import that this JDK can compile without Maven
   artifacts, and compiles each again from the verified sources. Every imported package it
   compiles against is compiled here too, first, and compared as well: no compile of the check
   reads a jar from the cache, so a poisoned dependency cannot make a poisoned dependent compile
   to the same bytes. Any difference refuses every output of the cache with a message saying the
   writer may not be trusted.

   What it guarantees, against a writer who knows these rules: among the `N` outputs this JDK can
   check, a writer that poisons one output escapes with probability at most `(N - n) / N` per
   import, and less when the poisoned output is a dependency, since checking any package that
   compiles against it compiles it too. The best target for such a writer is a package nothing
   else in the lock depends on. Outputs this JDK cannot compile (they need Maven artifacts, or
   their key names another JDK, for example when the CLI runs on another JDK than the build) are
   never checked; the import says how many. So it is a tripwire against a careless or a
   one-time poisoning, not a proof. Raise `n` up to `N` (which compiles everything and saves only
   the fetch) where that matters, run the CLI on the build's JDK, and keep the writer trusted.
5. **No onward trust.** Outputs written into a home by an import are marked as imported and are
   not exported to another cache directory without `--include-imported`, so a poisoned output
   that slipped past the check does not spread from one cache to the next by itself.

The writer is trusted when only reviewed code runs in the jobs that save the cache: in the
example below, pushes to the protected default branch.

### GitHub Actions cache scopes

GitHub's cache is scoped by the ref of the run that saves it, and the rules decide who can poison
whom ([GitHub documentation](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache)):

- A run can restore caches created for its **own ref** and for the **default branch**. A run
  for a pull request can also restore caches of the pull request's **base branch**.
- A run cannot restore caches of child or sibling branches. A `pull_request` run saves into the
  scope of the pull request's merge ref (`refs/pull/<n>/merge`), which only runs of that same
  pull request can restore.
- A key, once saved in a scope, cannot be overwritten in that scope.
- Only trusted triggers (`push`, `schedule`, `workflow_dispatch`, `repository_dispatch` and a few
  others) may save into the default branch's scope. Runs of low-trust triggers that also resolve
  to the default branch, such as `pull_request_target`, `issue_comment` and `workflow_run`, get
  read-only access to it unless the workflow declares a write-capable `cache-mode`.

So a pull request, from a fork or not, can **read** `main`'s cache, and **nothing it saves is
ever restored by a run on `main`**. The rules do not protect against:

- **A write-capable `cache-mode` on a low-trust trigger.** `cache-mode: write` on a
  `pull_request_target` or `workflow_run` workflow lets it save into `main`'s scope. Never declare
  it on a workflow that builds or tests pull-request code. Conversely, `cache-mode: read` on a
  workflow that only runs for pull requests makes its token unable to save at all.
- **Code merged into `main`.** It runs in the job that exports; that is the review boundary,
  as for everything else the job produces.
- **Self-hosted runners shared between pull requests and `main`**, where a pull request can write
  the runner's disk directly ([security.md](security.md#ci-and-private-repositories)).
- **Confidentiality.** A pull request from a fork can restore `main`'s cache, including the
  sources and jars of private dependencies. In a public repository with private dependencies, do
  not cache them, as for [trusted export](trusted-export.md#what-it-protects-and-what-it-does-not).
- **Eviction.** Caches of pull requests count toward the repository's quota, so a pull request
  can make `main`'s cache be evicted. That costs a cold run, never integrity.

### Example workflow

Only pushes to `main` save the cache; pull requests restore it and never save. Actions are pinned
by commit.

```yaml
# .github/workflows/ci.yml
name: ci

on:
  push:
    branches: [main]
  pull_request:

permissions:
  contents: read

jobs:
  build:
    runs-on: ubuntu-latest
    env:
      INGOT_CACHE: ${{ github.workspace }}/../ingot-cache
    steps:
      - uses: actions/checkout@11d5960a326750d5838078e36cf38b85af677262 # v4.4.0
        with:
          persist-credentials: false
      - uses: actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880 # v6.3.0
        with:
          distribution: temurin
          java-version: "25"
      # Install ingot on the PATH here (see the README).
      - name: Restore the cache directory
        id: ingot-cache
        uses: actions/cache/restore@0057852bfaa89a56745cba8c7296529d2fc39830 # v4.3.0
        with:
          path: ${{ env.INGOT_CACHE }}
          key: ingot-${{ runner.os }}-jdk25-${{ hashFiles('ingot.lock') }}
          restore-keys: ingot-${{ runner.os }}-jdk25-
      - name: Import it
        if: steps.ingot-cache.outputs.cache-matched-key != ''
        # Sources are checked against ingot.lock. Compiled packages are trusted because only
        # pushes to main save this cache, and runs on main restore only main's caches.
        run: ingot store import "$INGOT_CACHE" --trust-outputs
      - name: Build
        run: ./gradlew build -Pingot.locked=true
      - name: Export the cache directory
        if: github.event_name == 'push' && github.ref == 'refs/heads/main' && steps.ingot-cache.outputs.cache-hit != 'true'
        run: ingot store export "$INGOT_CACHE" --prune
      - name: Save it
        if: github.event_name == 'push' && github.ref == 'refs/heads/main' && steps.ingot-cache.outputs.cache-hit != 'true'
        uses: actions/cache/save@0057852bfaa89a56745cba8c7296529d2fc39830 # v4.3.0
        with:
          path: ${{ env.INGOT_CACHE }}
          key: ${{ steps.ingot-cache.outputs.cache-primary-key }}
```

Notes:

- `restore` and `save` are separate steps, so the `if:` on `save` is the write policy. A pull
  request that edits its own copy of the workflow to save anyway saves into its merge-ref scope,
  which no run on `main` restores.
- Keep the JDK in the key (`jdk25`) in step with `setup-java`. The outputs carry their JDK in their
  keys anyway; the prefix keeps archives of another JDK from being restored for nothing.
- Cache the cache directory, not `$INGOT_HOME`. A restored home would be trusted through its
  verification records ([verify once](lockfile.md#verify-once)); a cache directory is verified
  file by file on import.
- A pull request that changes `ingot.lock` restores `main`'s latest archive through
  `restore-keys`, imports what still matches, and fetches the rest from the hosts.

## Limits

- On macOS, a cache directory and the home it is imported into must not be on FAT or exFAT,
  where the OS writes an AppleDouble file `._<name>` beside every file; both commands refuse such
  volumes before writing anything, as Ingot does for `INGOT_HOME` and bundles
  ([store.md](store.md#volumes-without-extended-attributes)).
- Imported trees have no executable bit: a cache entry, like a vendored tree, does not carry
  modes. The content hash does not cover modes, and compiling does not need them.
- Outputs that need Maven artifacts to compile are imported but never chosen for the
  reproducibility check, since the CLI does not resolve Maven artifacts.
- The cache is checked when it is imported; a file of `$INGOT_HOME` changed afterwards is the
  case of [verify once](lockfile.md#what-the-warm-path-catches-and-what-needs---verify).
- There is no hosted cache service. A team cache is any shared directory or bucket that only
  trusted jobs write.
