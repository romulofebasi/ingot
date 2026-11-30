# Trusted export: private packages in credentialless pull-request CI

A credential in a workflow that a pull request can modify can be read by that pull
request. When a project does not vendor its private packages ([vendor.md](vendor.md)), a
**trusted worker** fetches them with a read-only credential and hands a verified bundle to
the pull-request job, which has no credential at all. This is the second transport of
febasi-standards ADR-0004 and [ADR-0008](adr/0008-private-libraries-vendor-and-export.md).

```console
# trusted worker, protected branch, read-only credential
$ ingot lock --locked
$ ingot fetch --export ingot-bundle
exported 2 packages to ingot-bundle

# pull-request job, no credential
$ ingot fetch --import ingot-bundle
imported 2 packages into .ingot/import
$ ./gradlew build -Pingot.locked=true
```

## The commands

`ingot fetch --export <dir>` fetches and verifies every package of `ingot.lock`, as
`ingot fetch` does, and writes them as a bundle into `<dir>`: one directory per package and
an `ingot.provenance` record with the lock entry and a SHA-256 per file, in the format of
[bundle.md](bundle.md). `<dir>` must not exist or be empty. The worker never resolves:
it exports exactly what its lock pins.

`ingot fetch --import <dir>` runs no git process and contacts no host. It:

1. reads `ingot.lock` of the checkout, the only thing it trusts;
2. checks the bundle against it with every rule of [bundle.md](bundle.md#verification):
   the same packages, each with the locked commit and content hash, every file with its
   recorded SHA-256, nothing extra, no symbolic link, no path outside the tree;
3. copies the listed files into a temporary directory next to `.ingot/import`, checks the
   copy again, and swaps it in.

A bundle that fails any check is refused and nothing is written. Afterwards, every Ingot
command in that checkout, the Gradle plugin and the Maven extension build from
`.ingot/import` exactly as from a [vendored tree](vendor.md#how-builds-use-it): each file is
checked against the record again on every build, and with `--locked` a bundle for another
lock is an error.

`.ingot/` holds generated files only; keep it out of version control. A project cannot
have both `vendor/ingot` and `.ingot/import`.

## Threat model

The pull-request job is untrusted: its workflow file, its build scripts and its
`ingot.lock` all come from the pull request.

| Concern | How it is handled |
| :-- | :-- |
| The pull request reads the credential | The job has none. Only the worker holds it, in an environment restricted to the protected branch, and the worker runs only the workflow file of that branch |
| The pull request makes the worker fetch other repositories | The worker exports the lock of the protected branch, never the pull request's |
| The bundle is altered in transit or replaced | Import checks every package against the checkout's `ingot.lock`: commit, content hash and every file. A modified, added or missing file, a link or an unsafe path is refused |
| The bundle was exported for another lock | Import compares every entry and the lock digest, and refuses with the differences |
| The pull request changes `ingot.lock` and supplies a matching bundle of its own | Possible, and harmless to the secret: the pull request can only build code that it shows in its own diff, as it can without Ingot. The lock change is reviewed before merge |
| Ingot executes something from the bundle | Never. Import copies regular files; packages have no build scripts |

The guarantee is about credentials, not about the code under review: a pull-request job
cannot obtain the read-only credential, and it builds the exact bytes `ingot.lock` pins or
nothing.

## GitHub Actions

Two workflows. The first one runs only on the protected default branch, holds the
credential, and uploads the bundle as a short-lived artifact. The second one runs for pull
requests with the repository's own `GITHUB_TOKEN` (read access to this repository's
artifacts, no access to the private libraries), downloads the bundle made for its
`ingot.lock` and imports it.

Set up an environment `ingot-export` (Settings, Environments) with the deployment branch
rule "main only", and store in it a fine-grained token with read-only `Contents` access to
the library repositories, as `INGOT_READ_TOKEN`. Record its rotation date.

```yaml
# .github/workflows/ingot-export.yml: trusted worker, never runs pull-request code
name: ingot export

on:
  push:
    branches: [main]
  schedule:
    - cron: "17 4 * * *"   # artifacts expire; keep a fresh bundle for open pull requests
  workflow_dispatch:

permissions:
  contents: read

jobs:
  export:
    if: github.ref == 'refs/heads/main'
    runs-on: ubuntu-latest
    environment: ingot-export
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      # Install ingot on the PATH here (see the README).
      - name: Export the locked sources
        env:
          INGOT_READ_TOKEN: ${{ secrets.INGOT_READ_TOKEN }}
        run: |
          # git reads the token through a credential helper; Ingot never sees it.
          git config --global credential.https://github.com.helper \
            '!f() { echo username=x-access-token; echo "password=${INGOT_READ_TOKEN}"; }; f'
          ingot lock --locked
          ingot fetch --export ingot-bundle
      - uses: actions/upload-artifact@v4
        with:
          name: ingot-bundle-${{ hashFiles('ingot.lock') }}
          path: ingot-bundle
          include-hidden-files: true
          retention-days: 7
```

```yaml
# .github/workflows/ci.yml: pull requests, no library credential
name: ci

on:
  pull_request:

permissions:
  contents: read
  actions: read

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          persist-credentials: false
      # Install ingot on the PATH here (see the README).
      - name: Download the bundle exported for this ingot.lock
        env:
          GH_TOKEN: ${{ github.token }}
          BUNDLE: ingot-bundle-${{ hashFiles('ingot.lock') }}
        run: |
          for run in $(gh run list --workflow ingot-export.yml --branch main --status success \
              --limit 20 --json databaseId --jq '.[].databaseId'); do
            gh run download "$run" --name "$BUNDLE" --dir ingot-bundle && break
          done
          if [ ! -f ingot-bundle/ingot.provenance ]; then
            echo "No exported bundle matches this ingot.lock. A pull request that changes ingot.lock"
            echo "builds its new pins after it merges, or after a maintainer runs the export for them."
            exit 1
          fi
      - name: Import and verify it against ingot.lock
        run: ingot fetch --import ingot-bundle
      - name: Build
        run: ./gradlew build -Pingot.locked=true
```

Notes:

- febasi-standards ADR-0004 describes a dispatch-only worker. The example also runs on
  pushes to `main` and on a schedule, which still runs only the protected branch's own
  workflow file; remove those triggers for a strictly dispatch-only worker.

- `include-hidden-files: true` matters: without it the artifact drops files such as
  `.gitignore` inside a package, and import then reports them missing.
- The artifact name carries the hash of `ingot.lock`, so a pull request finds the bundle
  for its own lock. Import does not rely on the name: it checks the content.
- A pull request that changes `ingot.lock` has no bundle until the change merges, as
  febasi-standards ADR-0004 describes for the trusted worker. If a maintainer exports a
  pull request's lock by hand before merging, they should review the lock change first:
  the export reads whatever repositories that lock names with the worker's credential.
