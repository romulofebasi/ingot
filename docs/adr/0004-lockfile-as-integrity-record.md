# ADR 0004: The lockfile is an integrity record

## Status

Accepted

## Date

2026-11-29

## Context

With MVS the versions are reproducible from manifests alone (ADR-0003). What is not reproducible is what a tag points at: tags can be moved and history can be rewritten. Git object ids are SHA-1 in most repositories. Vendored copies and exported bundles do not have git object ids at all.

## Decision

1. `ingot.lock` records, per package: path, version, source URL, tag, full commit id, content hash and sorted dependency paths.
   Amended 2026-12-04 (ING-50): with a trust policy, an entry also records the `signer` of its tag, written only for a verified tag, so `lock-version` stays `1`; a change of signer is accepted only with `--refresh` and an explicit acknowledgment ([ADR-0022](./0022-signed-tags-and-trust-policy.md), [trust.md](../trust.md)).
2. The content hash is SHA-256 over the sorted list of `path NUL hex(sha256(content)) LF`, independent of the git object format.
   Amended 2026-11-30 (ING-21): for a package in a repository subdirectory the tree is that subdirectory, with paths relative to it, so the hash still covers exactly what is built; such an entry records `subdir`, written only for it, so every other entry and `lock-version = 1` are unchanged ([ADR-0016](./0016-subdirectory-packages-and-workspaces.md)).
3. A tag that points at a different commit than the lock records is always an error. Accepting it requires deleting the entry by hand.
   Amended 2026-11-29 (ING-27): the rule applies whenever Ingot reads tags from a host. The lock fast path reads no tags, so a moved tag is reported on the next command that consults the network (`--refresh`, a manifest change, a missing cached commit or a cold cache), never accepted. The fast path still checks every tree against its locked hash, so it cannot build different code. CI that restores `$INGOT_HOME` from a cache runs `ingot lock --locked --refresh` on a schedule. See [The fast path](../lockfile.md#the-fast-path).
   Amended 2026-11-30 (ING-40, maintainer decision): when the manifest changed, a package the lock still settles (same URL, no required version above its locked version, the tags in the mirror, and the mirror's tag of the locked version naming the locked commit) is answered from the lock and the mirror without reading its host. A moved tag on such an untouched package is detected by the next `--refresh` or a scheduled CI job running `ingot lock --locked --refresh`, not by every online command. Packages whose requirements rise above the lock, new packages and changed revisions are still read from their hosts, and this rule applies to them. `--refresh` reads every package from its host. Every tree is still checked against its locked hash. See [Settled packages](../lockfile.md#settled-packages).
   Amended 2026-11-30 (ING-41): `ingot outdated` reads every locked package's host without writing anything and reports a moved or deleted tag as an error, and the scheduled drift template runs `ingot lock --locked --refresh` daily ([CI](../ci.md)). Between reads, a moved tag seen by any host read on the machine is shown as a hint and an editor warning, never accepted ([ADR-0015](./0015-freshness-without-phoning-home.md)).
4. `--locked` fails on any difference between resolution and lock. CI uses it.
5. The file is deterministic: sorted entries and a fixed field order.

Amended 2026-11-30 (ING-34): Maven artifacts resolved in standalone mode are integrity-recorded too ([ADR-0018](./0018-maven-artifacts-in-standalone-mode.md)). An additive `maven-inputs` field and `[[maven]]` entries record each artifact's version, effective scope, the SHA-256 of its file (not the repository's SHA-1) and its dependencies. A locked version whose bytes differ is an error, as a moved tag is (rule 3), and is accepted only by deleting the entry by hand. `lock-version` stays `1`; the section is outside the `inputs` digest and the package digest, and the core keeps it when it rewrites the git entries ([lockfile.md](../lockfile.md#maven-artifacts)).

## Consequences

### Positive

- Moved tags and tampered caches are detected; moved tags on the next read of that package's host, at the latest by a scheduled `--refresh` (amendments to rule 3).
- The same hash verifies git checkouts, vendored trees and exported bundles.
- Clean diffs in review.

### Negative

- Locking requires fetching every package's full tree once to hash it.

### Risks

- A moved tag on an untouched package goes unnoticed until `--refresh` or a change that reads that host (rule 3, ING-40 amendment). Mitigation: the scheduled `ingot lock --locked --refresh` job ([docs/ci.md](../ci.md)), `ingot outdated` and its hints (ADR-0015), and the locked hash, which keeps different code out of every build in between.
- The first resolution trusts the host. Mitigation: signed tags and release signatures in v1.0.0 (ING-19).

## Alternatives Considered

- Commit ids only: SHA-1 and not applicable to vendored copies.
- A version-pin lockfile like npm: redundant with MVS.

## References

- Tracking: [ING-21](https://github.com/romulofebasi/ingot/issues/21), [ING-5](https://github.com/romulofebasi/ingot/issues/5), [ING-19](https://github.com/romulofebasi/ingot/issues/19), [ING-40](https://github.com/romulofebasi/ingot/issues/64), [ING-41](https://github.com/romulofebasi/ingot/issues/65), [ING-34](https://github.com/romulofebasi/ingot/issues/36)
- [Architecture](../architecture.md)
