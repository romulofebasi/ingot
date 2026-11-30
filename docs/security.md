# Security model

Ingot downloads source code written by other people and makes it part of your build.
This page states what Ingot protects, what it does not, and where the trust boundaries
are.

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

- **Pinned content.** After `ingot lock`, every build uses exactly the commits and file
  contents recorded in `ingot.lock`, or fails. The local cache is checked when it is
  written and on `--verify`; see below for what happens between the two.
- **Moved tags are loud.** A tag that points at a different commit than the lock says is
  an error, never an update.
- **No credential handling.** Ingot runs the system `git` with prompts disabled. It does
  not read, store, forward or print credentials, and it never puts tokens in URLs.
- **No build-time code from dependencies.** An Ingot package has no build script. The
  standalone build (v0.7.0) will run annotation processors only when the consumer
  enables them per package.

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
- **Authenticity of the first resolution.** The first `ingot lock` trusts whatever the
  host serves. Signed tags and release signatures are planned for v1.0.0.

## CI and private repositories

A credential in a workflow that a pull request can modify can be read by that pull
request. For private dependencies in CI, follow
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md): vendor the sources, or let a
protected worker export a verified bundle to the credentialless job.

With the trusted export, the pull-request job holds no credential (it can still read the
imported sources, so it is not for public repositories or fork pull requests unless the
libraries may be disclosed), and
`ingot fetch --import` checks the bundle against the checkout's `ingot.lock` before anything
builds from it ([trusted-export.md](trusted-export.md#threat-model)).

On self-hosted runners that run both pull-request and protected-branch jobs, pull-request
code can write `~/.ingot` (verification records, import records, mirrors) and poison later
jobs: give each kind of job its own `INGOT_HOME`, or use ephemeral runners.

A vendored tree is in the repository, so a pull request can change it. It is verified
against `ingot.lock` file by file on every build, and a changed, added or missing file, a
symbolic link or a record for another lock fails the build
([bundle threat model](bundle.md#threat-model)).

On macOS, Ingot refuses FAT and exFAT volumes for `INGOT_HOME` and for bundles: the OS writes
an AppleDouble file `._<name>` beside every file there, and verification never skips a file it
does not expect ([store.md](store.md#volumes-without-extended-attributes)).

## Reporting a vulnerability

While the repository is private, report issues directly to the maintainer. A public
security policy ships with the public release (ING-18).
