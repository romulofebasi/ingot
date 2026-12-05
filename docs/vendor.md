# Vendoring: `ingot vendor`

`ingot vendor` copies the source of every locked package into `vendor/ingot/` in your
project, with a provenance record. Commit the result, and every build whose lock is current
for its manifest, in CI or on a machine without credentials, uses the vendored copy without
contacting a git host ([how builds use it](#how-builds-use-it)). This is
the default transport for private libraries in febasi-standards ADR-0004 and
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md).

Vendoring is an explicit choice in the manifest, so switching a project to vendored sources
is a visible change in review:

```toml
[package]
name = "billing"
transport = "vendor"
```

```console
$ ingot vendor
wrote ingot.lock
vendored 2 packages into vendor/ingot

$ git add ingot.lock vendor/ingot && git commit -m "build: vendor ingot packages"

$ ingot vendor --verify
verified 2 vendored packages in vendor/ingot
```

## What it does

1. Locks, as `ingot lock` does, and writes `ingot.lock` when it changed. The current
   vendored tree is not read: the sources come from the git hosts or the verified cache,
   so a vendored tree that was edited is replaced, never copied.
2. Writes every locked package to `vendor/ingot/<package path>@<version>/`, plus
   `ingot.provenance` and `.gitattributes`, in a temporary directory under `.ingot/tmp/`.
   `.ingot/` holds generated files only: add `/.ingot/` to `.gitignore` and never commit it.
3. Verifies the new tree against the lock, then swaps it in. If the new tree cannot be
   moved in, the previous one is moved back, so `vendor/ingot` is never left missing.

`ingot vendor` refuses to run without `transport = "vendor"`, and when `vendor`,
`vendor/ingot`, `.ingot` or `.ingot/tmp` is a symbolic link: it writes, moves and deletes
only inside the project.

When the vendored tree already matches the lock, nothing is written and the command
prints `vendor/ingot is up to date`.

The format and every check are in [bundles and `ingot.provenance`](bundle.md).

## How builds use it

When `vendor/ingot/` exists and the manifest says `transport = "vendor"`, the CLI, the
[Gradle plugin](gradle-plugin.md) and the [Maven extension](maven-extension.md) build from
it. A `vendor/ingot/` without that opt-in is an error, never silently used. The opt-in
without `vendor/ingot/` is an error under `--locked` and in `ingot fetch` and
`ingot model`, and a warning otherwise, so a missing tree never falls back to git unnoticed. Nothing else
has to be configured: each one runs the core, and the core serves a locked package from the
vendored tree when the tree
matches `ingot.lock`.

- Every command that builds from the vendored tree verifies all of it first: each file is
  read and compared with the record. An edited, added or missing file stops the build and
  the message names it.
- With `--locked` (`-Pingot.locked=true` in Gradle, `-Dingot.locked=true` in Maven), and in
  `ingot fetch` and `ingot model`, a vendored tree that does not match `ingot.lock` is an
  error.
- Without `--locked`, `ingot lock` and the bridges can still move the lock forward: a
  vendored tree written for the previous lock is ignored with a warning, and the packages
  come from git until you run `ingot vendor` again.
- When the lock was written by `ingot lock` for the current manifest (it has an `inputs`
  digest, see [the fast path](lockfile.md#the-fast-path)), a locked build reads no tag and
  runs no git process at all. Otherwise resolution reads tags from the hosts first.

## In CI

Run both checks in the gate. Neither needs a credential.

```console
$ ingot vendor --verify      # the vendored tree matches ingot.lock, file by file
$ ingot lock --locked        # ingot.lock matches the manifest
```

`ingot vendor --verify` reads only `ingot.lock` and `vendor/ingot/`; it runs no git
process.

These checks run offline, so they compare the vendored tree with `ingot.lock`, not with the
hosts. A pull request can change a vendored file and also rewrite its digests, the package
hash in the record and the hash in `ingot.lock`, so that every offline check agrees. Only
the hosts can tell. Where credentials are available (the protected branch after merge, or a
scheduled job), run:

```console
$ ingot lock --locked --refresh
```

With `--refresh` (and in `ingot resolve`, which always asks the hosts) no package is read
from the vendored tree: every locked commit is fetched
from its host, its tree is hashed and compared with the hash in `ingot.lock`, and the
vendored tree is still checked against the lock. A forged hash, a commit the host does not
have and a moved tag all fail there. `ingot fetch --refresh` does the same without
resolving.

Review every change to `ingot.lock` as you would any dependency update: a pull request
that changes it and the vendored tree together builds its own code in pull-request CI until
the refreshed check runs.

## Limits

- The whole build list is vendored. Vendoring only some packages is not supported.
- Packages whose tree holds a symbolic link cannot be vendored (see
  [symbolic links](bundle.md#symbolic-links)).
- Files that your operating system or editor drops into the tree, such as `.DS_Store`,
  fail verification. Remove them; a global git ignore keeps them out of commits.
- A `.gitignore` inside a package can hide vendored files from your commit. Verification
  in CI then reports them missing; force-add them with `git add -f`.
