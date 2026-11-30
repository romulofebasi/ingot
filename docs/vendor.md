# Vendoring: `ingot vendor`

`ingot vendor` copies the source of every locked package into `vendor/ingot/` in your
project, with a provenance record. Commit the result, and every build, in CI or on a
machine without credentials, uses the vendored copy without contacting a git host. This is
the default transport for private libraries in febasi-standards ADR-0004 and
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md).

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
   `ingot.provenance` and `.gitattributes`, in a temporary directory next to
   `vendor/ingot`.
3. Verifies the new tree against the lock, then swaps it in. An interrupted run leaves the
   previous tree in place.

When the vendored tree already matches the lock, nothing is written and the command
prints `vendor/ingot is up to date`.

The format and every check are in [bundles and `ingot.provenance`](bundle.md).

## How builds use it

When `vendor/ingot/` exists, the CLI, the [Gradle plugin](gradle-plugin.md) and the
[Maven extension](maven-extension.md) build from it. Nothing has to be configured: each one
runs the core, and the core serves a locked package from the vendored tree when the tree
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

A pull request that changes a pinned version changes `ingot.lock` and the vendored tree in
one diff. Review the lock change as you would any dependency update. Vendoring means the
commits are not checked against the hosts in pull-request CI; run
`ingot lock --locked --refresh` where credentials are available (the protected branch, or
a scheduled job) to catch a locked commit that the host does not have or a tag that moved.

## Limits

- The whole build list is vendored. Vendoring only some packages is not supported.
- Packages whose tree holds a symbolic link cannot be vendored (see
  [symbolic links](bundle.md#symbolic-links)).
- Files that your operating system or editor drops into the tree, such as `.DS_Store`,
  fail verification. Remove them; a global git ignore keeps them out of commits.
- A `.gitignore` inside a package can hide vendored files from your commit. Verification
  in CI then reports them missing; force-add them with `git add -f`.
