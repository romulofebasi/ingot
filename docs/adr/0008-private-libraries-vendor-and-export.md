# ADR 0008: Private libraries in CI: vendor or trusted export

## Status

Accepted (with ING-14)

## Date

2026-11-29

## Context

febasi-standards ADR-0004 forbids library credentials in pull-request code and defines two transports: vendoring the tagged source with a provenance record, and a trusted worker on the protected branch that exports the pinned commit to a credentialless job. Both are manual procedures today (Soma ADR-0075).

## Decision

1. `ingot vendor` writes the locked sources into `vendor/ingot/` with a provenance record per package: repository, tag, commit, path and SHA-256 per file. Resolution prefers vendored trees, and `ingot vendor --verify` runs in the gate.
2. `ingot fetch --export <dir>` produces a bundle with the same record; `ingot fetch --import <dir>` verifies it against `ingot.lock` before use. A protected, dispatch-only worker holds the read-only credential.
3. The consumer's own ADR names the transport per library, as ADR-0004 requires.

Amended 2026-11-29 (ING-14): the details of decision 1, and the format decision 2 reuses.

4. Vendored trees and exported bundles share one format: a directory per package named `<path>@<version>` and an `ingot.provenance` record with the lock entry of each package, a SHA-256 per file, the digest of the lock it was written for, the Ingot version and the time ([bundle.md](../bundle.md)).
5. A bundle is never trusted; `ingot.lock` is. Every command that builds from a bundle checks it against the lock (commit and content hash), and refuses an unlisted, missing or modified file, a symbolic link anywhere, an unsafe path and a record for another lock. Bundles carry regular files only, so a package with a symbolic link cannot be vendored.
6. "Resolution prefers vendored trees" means: a vendored tree that matches the lock serves the locked commits, in the CLI and in both bridges, through the core. Tags still come from the hosts. With `--locked` a vendored tree that does not match the lock is an error; without it, `ingot lock` ignores a stale tree with a warning so the lock can move before `ingot vendor` runs again.
7. A bundle transport is an explicit opt-in in the root manifest (`transport = "vendor"` under `[package]`), so a change of transport shows in the manifest diff. A bundle directory without the opt-in is an error.
8. `--refresh` never serves a package from a bundle: it reads every locked commit from its host and compares its hash with the lock, and still checks the bundle against the lock.

Amended 2026-11-30 (ING-15): `ingot fetch --import <dir>` runs no git process, verifies the bundle against the checkout's own `ingot.lock` with the rules of decision 5, copies only the listed files into `.ingot/import/`, and verifies the copy before it replaces an earlier import. Builds then use `.ingot/import` as they use a vendored tree; a project has one or the other. Importing needs `transport = "import"` in the root manifest, and builds use `.ingot/import` only with the import record that `ingot fetch --import` writes under `INGOT_HOME`, so a committed `.ingot/import` is never used. Export never reads a bundle: it reads git and compares every tree with its locked hash. Trusted export protects the credential, not the confidentiality of the sources from pull-request code; it is not for public repositories or fork pull requests unless the libraries may be disclosed. The worker exports the lock of the protected branch, so a pull request that changes `ingot.lock` has no bundle until it merges.

Amended 2026-12-06 (ING-82): a second, pre-merge worker may export a pull request's lock, read as data at a commit a maintainer approved, under an export policy that Ingot enforces (`ingot fetch --export --policy`); see [ADR-0034](./0034-pre-merge-export.md).

## Consequences

### Positive

- The febasi-standards rule becomes two commands and one check.
- The same content hash verifies vendored, exported and fetched sources.

### Negative

- Vendored trees grow repositories.

### Risks

- A stale vendored tree. Mitigation: `vendor --verify` compares with the lock in the gate.
- A pull request that changes the lock and the vendored tree together (a forged hash with matching digests) passes every offline check. Mitigation: the lock change is in the reviewed diff, and `ingot lock --locked --refresh`, which never serves a package from a bundle and compares every locked hash with the tree its host serves, runs with credentials on the protected branch or on a schedule.

## Alternatives Considered

- Credentials in pull-request CI: readable by modified workflows.
- A private registry: another service and still a credential.

## References

- [Trusted export](../trusted-export.md), [vendoring](../vendor.md), [bundle format](../bundle.md)
- Tracking: [ING-14](https://github.com/romulofebasi/ingot/issues/14), [ING-15](https://github.com/romulofebasi/ingot/issues/15)
- [Architecture](../architecture.md)
