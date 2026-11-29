# ADR 0004: The lockfile is an integrity record

## Status

Accepted

## Date

2026-11-29

## Context

With MVS the versions are reproducible from manifests alone (ADR-0003). What is not reproducible is what a tag points at: tags can be moved and history can be rewritten. Git object ids are SHA-1 in most repositories. Vendored copies and exported bundles do not have git object ids at all.

## Decision

1. `ingot.lock` records, per package: path, version, source URL, tag, full commit id, content hash and sorted dependency paths.
2. The content hash is SHA-256 over the sorted list of `path NUL hex(sha256(content)) LF`, independent of the git object format.
3. A tag that points at a different commit than the lock records is always an error. Accepting it requires deleting the entry by hand.
   Amended 2026-11-29 (ING-27): the rule applies whenever Ingot reads tags from a host. The lock fast path reads no tags, so a moved tag is reported on the next command that consults the network (`--refresh`, a manifest change, a missing cached commit or a cold cache), never accepted. The fast path still checks every tree against its locked hash, so it cannot build different code. CI that restores `$INGOT_HOME` from a cache runs `ingot lock --locked --refresh` on a schedule. See [The fast path](../lockfile.md#the-fast-path).
4. `--locked` fails on any difference between resolution and lock. CI uses it.
5. The file is deterministic: sorted entries and a fixed field order.

## Consequences

### Positive

- Moved tags and tampered caches are detected; moved tags on the next network read (amendment to rule 3).
- The same hash verifies git checkouts, vendored trees and exported bundles.
- Clean diffs in review.

### Negative

- Locking requires fetching every package's full tree once to hash it.

### Risks

- The first resolution trusts the host. Mitigation: signed tags and release signatures in v1.0.0 (ING-19).

## Alternatives Considered

- Commit ids only: SHA-1 and not applicable to vendored copies.
- A version-pin lockfile like npm: redundant with MVS.

## References

- Tracking: [ING-5](https://github.com/romulofebasi/ingot/issues/5), [ING-19](https://github.com/romulofebasi/ingot/issues/19)
- [Architecture](../architecture.md)
