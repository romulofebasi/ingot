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

## Consequences

### Positive

- Disk use and write time stop growing with the number of projects and versions.
- Hashes are verified per file, once.

### Negative

- Hardlinks share inodes: a tool that writes through a link would corrupt the store. Read-only permissions and clones mitigate it.

### Risks

- Interrupted writes leave partial entries. Mitigation: write to a temporary name and rename atomically.

## Alternatives Considered

- Per-project copies: the current behavior, wasteful at scale.
- Compressed local store: slower reads for a small disk gain over already compressed jars.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-31](https://github.com/romulofebasi/ingot/issues/33), [ING-32](https://github.com/romulofebasi/ingot/issues/34), [ING-33](https://github.com/romulofebasi/ingot/issues/35)
- [Architecture](../architecture.md)
