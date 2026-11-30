# ADR 0002: Package identity is the repository path, versions are semver tags

## Status

Accepted

## Date

2026-11-29

## Context

Maven identity (`groupId:artifactId`) is separate from location, which is why publishing needs a registry and why private artifacts need registry credentials. Go modules and SwiftPM use the repository location as the identity, which removes the registry and makes private code work with git access alone.

## Decision

1. A package is identified by its repository path: a host followed by at least two segments (`github.com/acme/money-java`). The default URL is `https://<path>.git`; a manifest may override the URL with `git`, but the identity stays the path.
2. A version is a semver tag `vMAJOR.MINOR.PATCH` with an optional pre-release. Manifests have no version field.
3. Different majors of one package are different identities on the class path and cannot coexist in one graph (see ADR-0003).
4. A commit pin (`rev`) is allowed only in the root manifest, to validate unreleased changes, as febasi-standards ADR-0002 allows for branches.
5. Subdirectory packages use prefixed tags (`lib/v1.2.0`), planned in ING-21.
   Amended 2026-11-30 (ING-21): decided in [ADR-0016](./0016-subdirectory-packages-and-workspaces.md). A package in a subdirectory is identified by its repository path followed by the subdirectory (`github.com/acme/mono/lib`), declared with `path = "lib"`; its versions are the tags `lib/vMAJOR.MINOR.PATCH`, and the repository root keeps `vMAJOR.MINOR.PATCH`. Major-version subdirectories (Go's `/v2`) are not supported, so rule 3 holds.

## Consequences

### Positive

- No registry, no namespace squatting, no publishing step.
- Private libraries need only git access.

### Negative

- Moving a repository changes its identity. Consumers must update their manifests.
- Case and URL variations could alias one repository. Paths are compared exactly as written.

### Risks

- Repository renames break consumers. Mitigation: git hosts redirect, and a future `[replace]` table can map old paths to new ones.

## Alternatives Considered

- Maven coordinates as identity: requires a registry to map coordinates to locations.
- Arbitrary URLs as identity: unreadable keys and many aliases for one repository.

## References

- Tracking: [ING-2](https://github.com/romulofebasi/ingot/issues/2), [ING-4](https://github.com/romulofebasi/ingot/issues/4), [ING-21](https://github.com/romulofebasi/ingot/issues/21)
- [ADR-0016](./0016-subdirectory-packages-and-workspaces.md): packages in subdirectories and workspaces

- [Architecture](../architecture.md)
