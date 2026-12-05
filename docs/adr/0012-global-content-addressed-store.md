# ADR 0012: A global content-addressed store, uncompressed locally

## Status

Accepted

## Date

2026-11-29

## Context

Every package version is a full copy in `~/.ingot/src` today, and every project compiles its dependencies. pnpm solved the same problem for npm with a global store addressed by content and links into projects. Compression was suggested; its trade-off differs between disk and network: jars are already deflate archives, and decompressing on every read slows the common path.

## Decision

1. Files are stored once under `~/.ingot/store/sha256/<2>/<rest>` by the SHA-256 of their content, the same digest the content hash already uses (ADR-0004).
2. Package trees are materialized from the store with copy-on-write clones (APFS `clonefile`, reflink) where available, hardlinks otherwise, and copies as the last resort. They stay read-only.
3. Compiled outputs are cached per machine, keyed by commit, JDK and compiler flags, so a package is compiled once for every project (ING-32).
4. The local store is not compressed. Compression (zstd bundles) is used only to move store entries and outputs between machines: CI caches and an optional team cache (ING-33).
5. `ingot store prune` removes entries no lock on the machine references.

Amended 2026-11-30 (ING-31), with the measurements in [benchmarks.md](../benchmarks.md#content-addressed-store-ing-31) and the design in [store.md](../store.md):

- Rule 2's order is kept for clones, but hard links are opt-in (`INGOT_STORE_LINK=hardlink`), not the fallback. A write through a hard link changes the entry and every tree that links it; on APFS a hard link saves only the clone's metadata and is slower to create than a clone. Where nothing can be cloned, the default copies each file into its tree and keeps **no** entry, so the store never uses more disk than Ingot 0.2 did. `auto` clones only where the clone was measured (APFS); `clone` can be forced elsewhere.
- Clones use `Files.copy` with `COPY_ATTRIBUTES`, which the JDK turns into `clonefile(2)` on macOS. The foreign function API is not used: a downcall prints a native-access warning in every JVM without `--enable-native-access`, including the Gradle daemon and the Maven JVM, which Ingot does not start.
- Modes are not part of the content hash, so entries are `0444` and never executable; the tree file carries the mode, and an executable is never hard-linked.
- A reused entry is compared byte for byte with the content git serves before it is cloned or linked, and written again when it differs.
- Writes take no lock: an entry is written to a temporary name and renamed; writers of one entry write the same bytes.
- Rule 5: the machine knows its locks through a registry of project directories (`$INGOT_HOME/projects/`) that `lock` and `fetch` write before materializing. Prune removes unreferenced trees too, and nothing written in the last hour.
- The store does not make materialization faster: on APFS, creating a clone costs about as much as writing a small file, and the entry is written first. Its gain is disk across versions and packages.

Amended 2026-11-30 (ING-32), with the design in [store.md](../store.md#compiled-outputs) and the measurements in [benchmarks.md](../benchmarks.md#binary-mode-ing-32):

- Rule 3's key is wider than "commit, JDK and compiler flags": it is the SHA-256 of the recipe version, the JDK vendor and version, the options and `--release`, and the path, version, commit and content hash of the package and of every package it compiles against, plus the Maven artifacts of that closure. A package compiled against another dependency version is another artifact.
- The release target is the package's `java` key, as in source mode, not the consumer's toolchain; the module metadata declares it as `org.gradle.jvm.version`.
- Outputs are a separate cache, `$INGOT_HOME/build/<key>/`, not entries of the content store: the unit of sharing is the whole output, and store entries would add a hash per jar and a full prune read for a gain only between byte-identical jars under different keys. They are written in `build/tmp` and renamed into place, like entries, and are read-only.
- Rule 5 covers them: prune removes an output when a tree it was compiled from is no longer referenced by a lock, after the same grace period.

Amended 2026-11-30 (ING-39), with the reasoning in [store.md](../store.md#hard-links):

- `auto` hard-links on Linux file systems (ext2, ext3, ext4, XFS, Btrfs, ZFS, F2FS, overlay, tmpfs), where nothing can be cloned and a copy shares nothing. The ING-31 amendment kept hard links opt-in everywhere; that took the rule from the exception. A write through a link needs a tool that makes a read-only file writable or a process running as root, binary mode (the Gradle default since ING-32) shows IDEs sources jars instead of store trees, and pnpm has hard-linked by default since 2017 with rare damage. APFS keeps clones; other file systems keep copies. `INGOT_STORE_LINK=copy` remains for setups where the exception is likely.

Amended 2026-11-30 (ING-33), with the design and the measurements in [cache.md](../cache.md):

- Rule 4 is kept for the local store and changed for transport: Ingot moves store entries and outputs between machines as a **cache directory**, a plain directory that Ingot does not compress, not as zstd bundles. On a realistic set, zstd and deflate (`java.util.zip`) differ by 3% of the size (sources compress about 6 to 1 with either, jars by about 10%), the JDK has no zstd, a zstd module would add a native library and a decompressor of untrusted input to the CLI for that 3%, and `actions/cache` already compresses its archive with zstd, so an archive compressed by Ingot would be compressed twice. A plain directory is verified by the bundle code with no archive path rules, and synchronizes entry by entry for a team cache. Compression belongs to the transport.
- Entries are per package: sources as a one-package bundle of the ING-15 format, named by the digest of a lock of that package alone, and outputs under their ING-32 key. A cache of an earlier lock serves every package that did not change.
- Sources from a cache are verified against `ingot.lock` file by file before they are written into the store; compiled outputs are imported only on request (`--trust-outputs`), under a key computed again from the lock, only with their whole closure, with a sample compiled again here together with its imported closure and compared byte for byte, and are not passed on to another cache without `--include-imported`. Trees imported this way are recorded as imported and trusted without a mirror.

Amended 2026-11-30 (ING-34), with the reasoning in [ADR-0018](./0018-maven-artifacts-in-standalone-mode.md) rule 7:

- Maven artifacts of standalone mode are not store entries. They live in `$INGOT_HOME/maven/repository`, Maven Resolver's local repository in the `maven2` layout, never in `~/.m2`, and class paths name those files. A jar is already one file per coordinate and version, so the store's dedup gains nothing, and class path archives keep their `.jar` names. Each file is checked against the SHA-256 in `ingot.lock` and its verification recorded once, like a tree. Rule 5 does not cover `maven/` yet: it is a cache the lock rebuilds, and a prune by lock reference is a follow-up.

Amended 2026-11-30 (ING-43), with the reasoning in [ADR-0020](./0020-annotation-processors.md) rules 11 and 12:

- The ING-32 key gains one line per annotation processor a package declares, in processor path order, one per processor option, sorted, and one per pinned processor jar with its SHA-256; without processors every key is unchanged. An output whose processor path is not pinned, or whose verified jars differ from the pins its key names, is never stored. A package with processors is compiled with `-proc:full` and its explicit processor path, and the sources processors generate go into its sources jar.

Amended 2026-12-05 (ING-74), with the reasoning in [ADR-0032](./0032-outputs-keyed-by-the-effective-class-path.md):

- Rule 3's key of a package with Maven artifacts in its compile closure no longer uses their declared coordinates alone: such a package is stored under its effective key, the SHA-256 of the planned key and every entry of the class path the host compiled it against, each with its digest. Every other key is unchanged. A package compiled against another resolution of its Maven artifacts is another output, whatever the build order.

## Consequences

### Positive

- Disk use and write time stop growing with the number of projects and versions.
- Hashes are verified per file, once.

### Negative

- Hardlinks share inodes: a tool that writes through a link would corrupt the store. Read-only permissions and clones mitigate it.

### Risks

- Interrupted writes leave partial entries. Mitigation: write to a temporary name and rename atomically.
- A tree that was hard-linked before a tool wrote through it changes with the entry until `--verify` runs. Mitigation (amendments): hard links only where nothing can be cloned (ING-39), read-only files, reused entries checked before they are linked again, and `--verify`.

## Alternatives Considered

- Per-project copies: the current behavior, wasteful at scale.
- Compressed local store: slower reads for a small disk gain over already compressed jars.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-31](https://github.com/romulofebasi/ingot/issues/33), [ING-32](https://github.com/romulofebasi/ingot/issues/34), [ING-33](https://github.com/romulofebasi/ingot/issues/35), [ING-34](https://github.com/romulofebasi/ingot/issues/36)
- [Architecture](../architecture.md)
- [Cache directories](../cache.md)
