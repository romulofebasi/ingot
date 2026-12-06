# The content-addressed store

Ingot keeps every file of a cached source tree once, under the SHA-256 of its content, and
builds trees from those entries ([ADR-0012](adr/0012-global-content-addressed-store.md),
ING-31). This page describes the layout, how a tree is made from the store on each file
system, what is guaranteed when several processes share one `$INGOT_HOME`, the cache of
[compiled outputs](#compiled-outputs) of binary mode (ING-32), and `ingot store status`
and `ingot store prune`.

## What the store is for

Ingot 0.2 already keeps one tree per (package, version, commit) per machine in
`$INGOT_HOME/src`, shared by every project: three projects that share their dependencies use
1.013 times the disk of one ([benchmarks](benchmarks.md#adr-0011-budgets)). The store does not
change that figure much. What it adds:

- **Files shared across versions.** Most files of a library do not change between two
  releases. Ten versions of a 200-file package where each release changes 10 files take
  2.3 MiB instead of 9.0 MiB on APFS ([measurements](benchmarks.md#content-addressed-store-ing-31)).
- **Files shared across packages**, such as license files and generated sources.
- **One verification model per file.** An entry is named by the digest the content hash is
  built from ([ADR-0004](adr/0004-lockfile-as-integrity-record.md)), so it is checked by
  comparing bytes, and pruning works on whole files.

It does not make materialization faster. Creating a small file and creating a clone of one
cost about the same on APFS, and the store writes an entry before it clones it, so a tree
whose files are all new takes longer to write. The numbers are in
[benchmarks.md](benchmarks.md#content-addressed-store-ing-31). Warm commands are unaffected:
they trust the verification record of each tree and open no file of it
([verify once](lockfile.md#verify-once)).

## Layout

```
$INGOT_HOME
├── git/                              mirrors (docs/architecture.md, Caches)
├── store/
│   ├── sha256/<2>/<62>               one entry per content: read-only, never executable
│   └── tmp/                          entries being written
├── src/<path>@<version>-<commit>/    source trees, each file a clone, hard link or copy
├── verified/<key>                    verification records of the trees
├── build/
│   ├── <key>/                        one compiled package (binary mode, ING-32)
│   └── tmp/                          outputs being written
├── bindings/<checkout>/<key>         class paths Gradle resolved per checkout (ING-74)
└── projects/<key>                    projects that use this home, for prune
```

`<2>/<62>` is the lowercase hex SHA-256 of the file content split after two characters,
the same `hex(sha256(content))` the content hash is computed from. A symbolic link in a
package is created in the tree as a link, as before, and has no entry.

## How a tree file is made

`INGOT_STORE_LINK` chooses how a file of a tree is made from its entry:

| Value | Non-executable file | Executable file | Entries kept |
| :-- | :-- | :-- | :-- |
| `auto` (default) | `clone` on APFS, `hardlink` on Linux file systems and NTFS, `copy` elsewhere | the same as that link | on APFS, Linux and NTFS |
| `clone` | Copy-on-write clone of the entry | Clone, then made executable | yes |
| `hardlink` | Hard link to the entry | Copy | yes, except for executables |
| `copy` | The bytes written into the tree | the same | no |

- **Clone.** `Files.copy(entry, file, COPY_ATTRIBUTES)`. With `COPY_ATTRIBUTES` the JDK
  on macOS calls `clonefile(2)`, so the tree file shares the entry's blocks and has its own
  inode and mode; without it the JDK copies the bytes. That was measured on JDK 25.0.5 and
  APFS: two copies of a 300 MiB file took 0 MiB with the option and 600 MiB without it. On a
  file system that cannot clone the same call copies the bytes, so `clone` there keeps the
  entry and a full copy.
- **Hard link.** `Files.createLink`: the tree file is the entry's inode. See the
  [risk](#hard-links) below.
- **Copy.** The tree holds the only copy and no entry is written: the layout of Ingot 0.2.
  `copy` never uses more disk than 0.2 did.

`auto` clones only on APFS, the one file system where the clone was measured. On Linux file
systems (ext2, ext3, ext4, XFS, Btrfs, ZFS, F2FS, overlay and tmpfs) it hard-links, because
nothing can be cloned on ext4, the common Linux and CI file system, and a hard link is the only
way to share files there (ING-39). Recent OpenJDK releases also try a reflink (`FICLONE`) in
`Files.copy`, so Btrfs and XFS with reflinks may behave like APFS with
`INGOT_STORE_LINK=clone`; that was not verified. On Windows `auto` hard-links on NTFS
([Windows](#windows)). On any other file system (FAT, exFAT, ReFS, network mounts) `auto` copies
and keeps the 0.2 layout.

### The fallback chain

A clone or a hard link that fails for a reason other than a missing entry (a file system
without hard links, such as FAT, or a clone the file system refuses) is retried as a copy, a
warning names the reason once, and that store copies for the rest of the command. A partial
file left by the failed attempt is removed first. An entry removed by a concurrent prune
between its check and the link is written again from the bytes in memory and the link is
retried; that is not a failure.

### No native code

Java 25's foreign function API (`java.lang.foreign`) can call `clonefile(2)` or
`ioctl(FICLONE)` directly, and it works. It was evaluated and not used:

- A call to `Linker.downcallHandle` from code without native access prints a four-line
  `WARNING: A restricted method in java.lang.foreign.Linker has been called` on every JVM
  start. The CLI could pass `--enable-native-access`, but the core also runs inside the
  Gradle daemon and the Maven JVM, whose command lines Ingot does not own: every build would
  print the warning.
- With `--illegal-native-access=deny`, which JEP 472 plans to make the default in a later
  release, the call throws `IllegalCallerException`. A host that sets it would need a fallback anyway.
- `Files.copy` with `COPY_ATTRIBUTES` already clones on APFS, with no restricted method and
  no warning in any host.

## Read-only files and the executable bit

Entries are mode `0444`. Tree files are `0444`, or `0555` when git records the file as
executable (`100755`), as in Ingot 0.2. The content hash ignores modes, so one entry serves
files that differ only in their mode: a clone or a copy gets the tree file's own mode, and an
executable is never hard-linked, because a hard link shares its mode with the entry. An entry
whose mode was changed is set back to `0444` before it is cloned again. On Windows the DOS
read-only attribute takes the place of these modes, and nothing is executable
([the read-only mark on Windows](#the-read-only-mark-on-windows)).

### Hard links

A hard link is the entry itself under a second name. A tool that makes a tree file writable
and writes to it (an editor that offers to "make the file writable", a script that runs
`chmod -R u+w`) changes the entry and every tree of every project that links it. Read-only
modes stop accidental writes, not a tool that changes the mode first. Mitigations:

- A store entry is compared byte for byte with the content git serves before it is linked
  into a new tree; a damaged entry is written again with a warning, so a new tree never
  inherits the damage.
- `ingot lock --verify` and `ingot fetch --verify` hash every tree again and fail on a
  changed file.
- Clones do not have the problem: a write to a clone changes that file only.

The remaining risk is a tree that was linked before the write: it changes with the entry, and
a warm command, which trusts its verification record, does not notice until `--verify`.

Writing through a link is the exception, not the rule, which is why `auto` hard-links on Linux:

- In binary mode, the Gradle default, IDEs show sources jars, never the store's trees.
- Tree files are read-only, so formatters and scripts fail instead of writing; a write needs an
  explicit "make writable" or a process running as root (some containers).
- Dependencies are debugged with breakpoints, not edited in place.
- pnpm has hard-linked by default since 2017, with rare reports of damage.

Where the exception is likely (source mode with editors that offer to make files writable,
builds running as root that rewrite sources), set `INGOT_STORE_LINK=copy`, or run
`ingot lock --locked --verify` in CI. On APFS `auto` clones instead: a hard link there saves only
the clone's metadata (2.0 MiB against 2.3 MiB for ten versions) and is slower to create.

## Integrity

A tree made from the store holds the bytes git serves for the commit: every new entry is
written from those bytes, and every reused entry is compared with them first. The tree's
content hash is computed from the same bytes and checked against `ingot.lock` exactly as
before, a verification record is written, and the lock fast path and `--verify` are
unchanged ([lockfile.md](lockfile.md)). A tree from the store hashes the same as a tree
written by Ingot 0.2.

Vendored trees (`vendor/ingot`) and imported bundles (`.ingot/import`) are not made from the
store: they are written file by file as regular files with a link count of one, and every
check of [bundle.md](bundle.md) applies to them unchanged. A tree copied out of the cache into
a bundle is read and written, never linked.

## Volumes without extended attributes

On FAT and exFAT, macOS keeps the extended attributes of a file in a second file, an
AppleDouble file named `._<name>`, next to it. Every file a process writes gets one
(`com.apple.provenance`), and so does every directory, so a tree written there holds a
`._<name>` beside each of its entries (ING-38). Ingot refuses such a volume on macOS for
`$INGOT_HOME` (before it writes or hashes a tree), for a vendored tree, for an imported bundle
and its source, and for an export target, with a message that names the directory and the
volume type:

```console
$ INGOT_HOME=/Volumes/STICK/ingot ingot lock
error: the Ingot home (INGOT_HOME) /Volumes/STICK/ingot is on a volume of type msdos, where
macOS keeps the extended attributes of every file in an AppleDouble file (._<name>) next to it. ...
```

Ignoring the files instead was considered and rejected:

- **Verification would have a blind spot.** An AppleDouble file is recognizable only by its
  name and its first bytes (`00 05 16 07`); everything after the header is free. A rule that
  skips `._X` beside a listed `X` lets anyone who can write the tree (a pull request that
  edits `vendor/ingot`, a process that writes `$INGOT_HOME`) add such a file unnoticed.
- **Builds would read the skipped files.** Ingot does not decide what a build reads. A tool
  that copies a resources directory whole puts a `._` file, and the free bytes after its
  header, into the jar; a tool that compiles `**/*.java` hands `._Money.java` to `javac`,
  which rejects the header bytes and fails the build. Some tools exclude `._*` by default,
  others do not, and Ingot cannot guarantee it for every consumer (Gradle, Maven, the IDEs,
  tools that read `ingot.model/1`).
- **The volume loses more than that.** FAT stores no modes and no symbolic links and folds
  case, so a tree there differs from its commit in other ways too.

The check reads the type of the file system once per command (`FileStore.type()`, one
`statfs`) and only on macOS. Linux and Windows do not write AppleDouble files, so FAT there is
not refused. Network file systems mounted on macOS can also keep attributes as `._` files
(an SMB share without named streams, NFS, WebDAV); they are not refused by type, and
verification fails on the first `._` file it finds, naming it.

Workarounds: keep `$INGOT_HOME` and projects on APFS (or another file system with native
extended attributes). To carry an exported bundle on a FAT stick, archive it (`tar` or `zip`)
on APFS, copy the archive, and extract it on APFS before `ingot fetch --import`.

## Concurrency

Several processes and threads can write the same entry at once without a lock:

- An entry is written to a new name in `store/tmp/` (process id and a random number), created
  read-only, and renamed into `sha256/` atomically. A name under `sha256/` therefore always
  holds complete content; a process killed mid-write leaves only a file in `tmp/`, which prune
  removes.
- Two writers of one entry write the same bytes. A writer that finds the entry already
  published before its rename keeps that one; otherwise the last rename wins, and readers see
  one complete file or the other.
- Clones and copies are independent of the entry once made; a hard link keeps its inode when
  the entry is renamed over or deleted. Deleting an entry therefore never changes a tree.

## Compiled outputs

Binary mode of the Gradle plugin ([gradle-plugin.md](gradle-plugin.md#binary-mode),
ADR-0012 rule 3) compiles each package once per machine into `$INGOT_HOME/build/<key>/`,
where `<key>` is the hex SHA-256 of everything the class files depend on: the compile
recipe's version, the JDK that compiles, the options and `--release`, and the path, version,
commit and content hash of the package and of every package it compiles against, plus the
Maven artifacts of that closure and the package's annotation processors with their options
and the SHA-256 of every pinned processor jar ([ADR-0020](adr/0020-annotation-processors.md)),
and the package's `module` name, which its jar's manifest names as `Automatic-Module-Name`
unless the package has a `module-info.java` ([manifest](manifest.md#package)). A package with
Maven artifacts in that closure is compiled by the host build, and its entry is named by its
effective key instead: the SHA-256 of that planned key and of every entry of the class path the
host compiled it against, each with its digest, in one canonical format and order (packages by
the key of their entry, then Maven artifacts by their coordinates as resolved and the SHA-256 of
their file, then any other file by the SHA-256 of its content, each group sorted), so two
projects that resolve different artifacts never share it, and the key `ingot.lock` records
for it (`[[classpath]]`) is the key the host computes
([ADR-0032](adr/0032-outputs-keyed-by-the-effective-class-path.md)). The record names that class
path (`classpath` lines). An entry holds:

```
build/<key>/
├── ingot-output                      record: the key's inputs, the trees it was compiled from, jar digests
└── repo/<group as path>/<name>/<version>/
    ├── <name>-<version>.jar
    ├── <name>-<version>-sources.jar
    ├── <name>-<version>.pom
    └── <name>-<version>.module       Gradle module metadata
```

**Not in the content store.** Outputs are a separate cache, not entries under `sha256/`:

- The unit of sharing is the whole output, across projects, and the key already names it.
  Store entries would only add sharing between two outputs whose jars are byte for byte the
  same under different keys, which happens (a JDK patch release, a dependency release that
  changes no class), but those keys belong to different lock states and the older one is
  pruned with its trees.
- Placing a jar from the store costs a hash and, where clones are not available (`auto` on
  ext4), a full second copy kept nowhere else, so the store's rules would keep no entry there
  anyway.
- Prune would have to read every jar of every output to know which entries are live, as it
  reads trees today; an output's record names its trees instead.

**Writes.** An output is written in `build/tmp/` and renamed to `build/<key>` in one step, so
an output that exists is complete. Two processes that compile one key at once both write the
same bytes (jars have sorted entries and a fixed time); the second rename fails because the
directory exists, and that process removes its copy and uses the first one. No lock is taken.
Files are read-only.

**Record.** Besides the key's inputs it names the JDK identity that entered the key
(`compiler`, since ING-33), so `ingot store export` and `import` can compute an entry's key
again from a lock ([cache directories](cache.md#outputs-trusted-only-from-a-trusted-writer)).
Records written before have no `compiler`; their entries are used as before but not exported.
An entry written by `ingot store import` has the line `origin cache`: export leaves it out unless
asked ([cache directories](cache.md#commands)).

**Integrity.** The record holds the SHA-256 of both jars. The Gradle plugin trusts an output
that exists, as warm commands trust a tree's verification record; with
`-Pingot.verify=true` it checks the jars, and an output that differs is removed with a
warning and compiled again.

## `ingot store status`

```console
$ ingot store status
store     /Users/me/.ingot/store
link      clone (INGOT_STORE_LINK=auto)
entries   1203 files, 1.1 MiB
trees     10 in src/, 7.9 MiB (logical: clones and hard links share data with the store)
outputs   14 compiled packages in /Users/me/.ingot/build, 2.3 MiB
projects  3 registered
```

It reads no file content. Sizes are logical: a clone shares its blocks with the entry but
reports its full size, so the physical use of a cache is what `df` shows for its volume.

## Windows

The store works on Windows as elsewhere, with these differences (ING-65,
[ADR-0028](adr/0028-windows-support.md)):

- **Link mode.** `auto` hard-links on NTFS, the file system Windows installs on, and copies on
  FAT, exFAT and ReFS: FAT cannot link, and block cloning on ReFS is a later optimization.
  `INGOT_STORE_LINK` is honoured as on other systems.
- **The read-only mark.** Windows has no POSIX modes, so Ingot sets the DOS read-only attribute
  instead (ING-88, [ADR-0028](adr/0028-windows-support.md#amendment-ing-88-2026-12-05)): on every
  store entry, every tree file (in every link mode, so a copy carries its own mark) and every file
  of a compiled output, right after it is written and before it is renamed into view. Where POSIX
  modes exist nothing changes. Details are [below](#the-read-only-mark-on-windows).
- **Files in use.** An antivirus scanner that opens a new file, or a Gradle daemon or an IDE that
  holds a jar open, makes a delete or a rename fail for a moment. Deletes and renames under
  `INGOT_HOME` (store entries, trees, compiled outputs, records) retry with a growing pause for
  about 1.5 seconds, and then fail with a message that names the file and the likely holder.
  Entries and trees are still renamed into place whole, so a failure never leaves a partial entry
  under its final name. Excluding `INGOT_HOME` from real-time scanning avoids the wait.
- **Long paths.** Git runs with `core.longpaths=true`, so trees deeper than 260 characters below
  `%USERPROFILE%\.ingot` are fetched ([security.md](security.md#windows)).

### The read-only mark on Windows

**What it protects against.** Accidental writes: an editor, an IDE refactoring, a formatter or a
script that opens a tree file for writing fails instead of changing it. On NTFS the mark belongs
to the file record, so every hard link of an entry shares it: a write through any tree linked to
an entry fails, as a write to a `0444` file does on Linux.

**What it does not protect against.** A user or a process that clears the attribute on purpose
(Explorer's "Read-only" box, `attrib -R`, an editor that offers to make the file writable), and
administrators. Clearing it on one link clears it on the entry and on every tree linked to it, and
a write then changes all of them. The [mitigations](#hard-links) of POSIX systems still apply
unchanged: a store entry is compared with the content git serves before it is linked into a new
tree, an entry found without its mark gets it back when it is next used (which marks every tree
linked to it again), and `--verify` hashes every tree again; verification records are not
changed. Set `INGOT_STORE_LINK=copy` where trees are edited in place: each copy then has its own
mark, and clearing it changes that file only.

**How Ingot deletes a marked file.** Windows refuses to delete a read-only file, or to rename
another file over it. Every path where Ingot removes or replaces such a file (`store prune`, a
tree removed or replaced, the cleanup of a failed write and of temporary files, a compiled output
that is evicted or found changed, a unit's build output) goes through one rule:

1. Delete the file. Where nothing is marked (POSIX, or a file without the mark) this is all.
2. On "access denied", go on only if the file carries the mark and Ingot owns it: its path is
   inside `INGOT_HOME` (or the project directory Ingot is writing), it is not itself a symbolic
   link or junction, and its directory, with links and junctions resolved, is still inside. Ingot
   never follows a link to clear a mark. Otherwise the delete fails at once, without retries,
   with a message that says why the mark was left in place: the file is outside, it is a link or
   a junction, or its directory resolves to somewhere outside.
3. For a tree file, read it and find the store entry of its content, which may be another link of
   the same record. This is done once per delete, however many times a locked file is retried.
4. Clear the mark on the file being removed. On NTFS this clears it on every link of the record.
5. Delete it. If that fails, put the mark back on the file before reporting the failure.
6. Whether or not step 5 succeeded, set the mark again on the entry of step 3 if it still exists,
   which marks again every other tree linked to it. If that fails, the failure never replaces the
   outcome of step 5: it is attached to the delete's own failure, or dropped when the delete
   succeeded.

Windows has no link count that Java can read without native code, so Ingot does not ask whether
other links remain; it marks the entry again in every case, which is harmless when the entry is
the only name left. An entry that `store prune` removes is held by no remaining tree, so it has
no other link to restore.

Where the other links of a record stay writable:

- **Between steps 4 and 6**, for the duration of one delete. Nothing checks that window: a process
  that writes through another link exactly then is not stopped.
- **When step 3 cannot find the entry** (the file cannot be read, or the entry was removed
  meanwhile), or when step 6 cannot set the mark: the other links stay unmarked until the entry
  is next used to make a tree, which marks it again.
- **A tree linked to an old copy of an entry** that Ingot has since written again (a damaged
  entry, see [hard links](#hard-links)) loses its mark when that tree or that copy is removed; it
  already differs from its lock.

`ingot lock --verify` and `ingot fetch --verify` hash every tree again, so a write through a link
in any of these cases is reported.

**A volume that refuses the mark.** Some network drives (NAS, SMB or WebDAV) refuse to set the
attribute. Marking is best effort: the file stays writable there, as before ING-88, and Ingot
warns once per process, naming the volume. Nothing else changes.

**Two writers of one new entry.** When another process publishes an entry between this process's
check and its rename, the rename does not replace it: the entry holds the same bytes and is
already read-only, so this process keeps it and deletes its own temporary copy, with no retries.

**Copies of marked files.** Builds copy files that Ingot marks out of `INGOT_HOME`, and on
Windows a copy may keep the mark (ING-89, checked on the Windows job and on macOS):

- **Gradle.** A `Copy` or `Sync` task (`installDist` among them) or `processResources` gives a
  copy the mode of its source, so on macOS and Linux a copy of an output jar or a tree file was
  `0444` and the next copy over it failed with "Permission denied". On Windows Gradle does not
  carry the DOS attribute. In every `Copy` and `Sync` task (`processResources` and `installDist`
  included), the plugin gives a copy of a file under `INGOT_HOME` that is not writable write
  permission for its owner, on every system; the build's own read-only files keep their mode.
  Archive tasks (`Jar`, `Zip`) are left alone: they write no file that a later copy replaces.
  `gradle clean` deletes read-only files, so copies a build script makes itself (`Files.copy`)
  are removed too.
- **Maven.** maven-resources-plugin copies a package's resources from its tree into
  `.ingot/maven/<package>/target/classes`, and on Windows the copies keep the mark. The clean
  plugin of Maven 3.9 (3.2.0) cannot delete them, so the module of each package cleans with
  maven-clean-plugin 3.5.0 and `force`. The jars that `dependency:copy-dependencies` copies are
  built by Maven and never marked.
- **`ingot build`.** The jars of `build/dist/lib` are writable copies: the mark is cleared on
  Windows, and the owner gets write permission back elsewhere.
- **Your own copies.** A copy you make yourself of a file under `INGOT_HOME` (a script with
  `Files.copy`, `copy`, Explorer) keeps the mark on Windows. `gradle clean` deletes it; `mvn
  clean` deletes it with maven-clean-plugin 3.5.0 or newer and `<force>true</force>`, and older
  versions fail. Otherwise clear it with `attrib -R /S` on the directory.

**Deleting `INGOT_HOME` by hand.** Explorer asks about each read-only file. Use
`Remove-Item -Recurse -Force $env:USERPROFILE\.ingot` in PowerShell, or `attrib -R /S /D` on the
directory first, or `ingot store prune` to remove what no lock uses.

## `ingot store prune`

Prune removes what no lock on this machine references. The machine knows its locks through
`$INGOT_HOME/projects/`: every `lock` and `fetch` (and the bridges, which run the same code)
records its project directory there, before any tree is materialized, with one `stat` when
the project is already recorded. Prune then:

1. Reads `ingot.lock` of every recorded project. A project whose lock is gone has its
   registration removed. A lock that cannot be read stops the prune before anything is
   deleted, since what it references is unknown.
2. Removes every tree in `src/` that no lock references, with its verification record.
3. Removes every entry that no remaining tree holds, and temporary files.
4. Removes every compiled output whose record names a tree that no lock references: the
   package itself or any package it was compiled against. An output compiled against
   `decimal-java 0.9.0` goes when no lock selects that version any more, even if `money-java`
   is still used with another `decimal-java`. Two more kinds of output go after the grace
   period although their trees are locked: one whose record cannot be read (nothing can tell
   which trees it was compiled from, and no build can verify it), and one of a package with
   Maven artifacts stored under its planned key by Ingot before ING-74, which no build reads.
   Every other output whose trees are locked is kept.

Mirrors in `git/` are never removed, so a pruned tree that is needed again is extracted from
its mirror without the network.

Prune is safe while other commands run:

- Nothing written in the last hour is removed (trees, entries, registrations and temporary
  files). A command that is materializing a tree for a project whose lock does not exist yet
  is covered by that grace period.
- A tree being written uses entries that already exist; if prune deletes one between the
  check and the link, the writer writes it again from the bytes in memory.

Limits:

- A project that has not run an Ingot command since this version was installed is not
  registered, so its trees are removed after an hour. Its next command extracts them again
  from the mirrors. Run any command (`ingot fetch`) in each project once after upgrading to
  avoid that.
- A project moved or deleted while a build still reads its trees loses them; the next
  command extracts them again.
- Branches of one checkout share one lock file: the trees of the branch not checked out are
  removed and come back from the mirrors on the next command there.
- Compiled outputs are kept as long as their trees are referenced, whatever JDK compiled
  them: after a JDK upgrade the outputs of the old JDK stay until their package versions are
  no longer locked. Delete `$INGOT_HOME/build` to drop them all; the next build compiles what
  it needs. An output removed while a build reads its jar is compiled again by the next build.
- Maven artifacts of standalone mode (`$INGOT_HOME/maven/`, ING-34) are not store entries and
  prune does not touch them yet ([maven-artifacts.md](maven-artifacts.md#the-local-repository),
  ADR-0012 amended by ING-34). Each `[[maven]]` entry of a lock names exactly one file there, so
  a prune by lock reference can follow; until then, delete `$INGOT_HOME/maven/repository` while
  no build runs, and the next resolution downloads and checks what the locks need.

## Upgrading from Ingot 0.2

Nothing is migrated. A tree written by 0.2 is a directory of regular files with a
verification record; it keeps being used as it is, read and hashed as before. New trees are
made from the store. `ingot store prune` treats both alike, so a 0.2 tree that no lock
references is removed, and one that is referenced stays as copies until it is pruned and
extracted again.

## CI caches

Cache a [cache directory](cache.md), not `$INGOT_HOME`. `ingot store export` writes the locked
source trees and their compiled outputs into one, and `ingot store import` checks every source file
against `ingot.lock` before it writes it into this home's store and `src/`, and imports compiled
outputs only with `--trust-outputs`, under keys it computes again. A restored `$INGOT_HOME`, by
contrast, is trusted through its verification records, so CI that restores one must run
`ingot fetch --verify` ([verify once](lockfile.md#verify-once)).

If you do cache `$INGOT_HOME`: a cache action that archives it with tar keeps hard links as
links and turns clones into copies when it restores them, so a restored cache can be larger than
the original on APFS. On ephemeral runners, where the disk of one job does not matter,
`INGOT_STORE_LINK=copy` writes each file once and is the fastest choice.

### Imported trees

A tree written by `ingot store import` is made from the store like any other tree, from bytes
hashed as they are written, with files read-only and never executable (a cache entry carries no
modes). Its verification record is marked as imported (`ingot.verified/2`, `origin cache`), and
only such a record is trusted when the package has no mirror in `git/`: a tree written from git
still needs its mirror ([verify once](lockfile.md#verify-once)). Prune treats imported trees and
their outputs like any other.
