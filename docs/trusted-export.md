# Trusted export: private packages in credentialless pull-request CI

A credential in a workflow that a pull request can modify can be read by that pull
request. When a project does not vendor its private packages ([vendor.md](vendor.md)), a
**trusted worker** fetches them with a read-only credential and hands a verified bundle to
the pull-request job, which has no credential at all. This is the second transport of
febasi-standards ADR-0004 and [ADR-0008](adr/0008-private-libraries-vendor-and-export.md).

Importing is an explicit choice in the manifest, so switching a project to imported sources
is a visible change in review:

```toml
[package]
name = "billing"
transport = "import"
```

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

On a developer machine with credentials and no imported bundle, `transport = "import"`
makes the commands warn and read git as usual. Under `--locked`, and in `ingot fetch` and
`ingot model`, a missing `.ingot/import` is an error, so CI never falls back to git
unnoticed; run locked builds locally with `--refresh`, which always reads git.

## What it protects, and what it does not

Trusted export keeps the **credential** out of pull-request jobs. It does **not** keep the
**private sources** confidential from a pull request: the pull-request job runs the pull
request's own code (build scripts, tests, the workflow file itself) with the imported
sources on disk, so that code can read them, print them or upload them.

- In a **private repository** whose collaborators may read the libraries, that is the
  intended trade-off: the sources are as visible as the project itself, and the credential
  never is.
- In a **public repository**, or one that accepts **pull requests from forks**, do not use
  trusted export for libraries that must stay confidential. Actions artifacts of a public
  repository can be downloaded by anyone, and a fork's pull request runs code its author
  wrote. Use it there only for libraries whose sources may be disclosed; otherwise build
  those pull requests without the private packages, or vendor only what may be published.

## The commands

`ingot fetch --export <dir>` fetches and verifies every package of `ingot.lock` and
writes them as a bundle into `<dir>`: one directory per package and an `ingot.provenance`
record with the lock entry and a SHA-256 per file, in the format of
[bundle.md](bundle.md). `<dir>` must not exist or be empty, and must not be a symbolic
link. Export never resolves and never reads a vendored tree or an imported bundle: every
tree comes from git (or the verified cache) and is compared with its locked hash, so a
worker cannot pass on a tree that only agrees with a forged lock.

`ingot fetch --import <dir>` runs no git process and contacts no host. It:

1. refuses to run unless the manifest says `transport = "import"`, and when `.ingot`,
   `.ingot/import` or `.ingot/tmp` is a symbolic link;
2. reads `ingot.lock` of the checkout, the only thing it trusts;
3. checks the bundle against it with every rule of [bundle.md](bundle.md#verification):
   the same packages, each with the locked commit and content hash, every file with its
   recorded SHA-256, nothing extra, no symbolic link, no path outside the tree;
4. copies the listed files into a temporary directory under `.ingot/tmp`, checks the copy
   again, and swaps it in as `.ingot/import` (restoring the previous import if the swap
   fails);
5. writes an **import record** in `$INGOT_HOME/imports/`: the project's real path and the
   SHA-256 of the imported `ingot.provenance`.

A bundle that fails any check is refused and nothing is written. Afterwards, every Ingot
command in that checkout, the Gradle plugin and the Maven extension build from
`.ingot/import` exactly as from a [vendored tree](vendor.md#how-builds-use-it): each file is
checked against the record again on every build, and with `--locked` a bundle for another
lock is an error.

### Why an import record

`.ingot/import` sits in the checkout, so a pull request could commit one. Builds use it only
when this machine's `INGOT_HOME` holds a record for this project whose provenance digest
matches. The record is outside the checkout, so a committed or copied `.ingot/import`, or
one whose record was edited after the import, is refused with a message saying so. The
record needs no git, so it works the same for any checkout or CI layout. The manifest opt-in
alone would not be enough: a pull request can also edit `ingot.toml`, but then the change of
transport is in the diff, and the import record still has to come from a real import.

`.ingot/` holds generated files only; keep it out of version control. A project cannot
have both `vendor/ingot` and `.ingot/import`.

## Threat model

The pull-request job is untrusted: its workflow file, its build scripts and its
`ingot.lock` all come from the pull request.

| Concern | How it is handled |
| :-- | :-- |
| The pull request reads the credential | The job has none. Only the worker holds it, in an environment restricted to the protected branch, and the worker runs only the workflow file of that branch |
| The pull request reads the private sources | Not prevented: it runs its own code next to them (see above). Do not use trusted export in public repositories or for fork pull requests unless the libraries may be disclosed |
| The pull request makes the worker fetch other repositories | The worker exports the lock of the protected branch, never the pull request's |
| The protected branch vendors, or holds a forged lock hash with a matching tree | Export reads git, never a bundle, and compares each tree with its locked hash, so the forgery fails on the worker |
| The bundle is altered in transit or replaced | Import checks every package against the checkout's `ingot.lock`: commit, content hash and every file. A modified, added or missing file, a link or an unsafe path is refused |
| The bundle was exported for another lock | Import compares every entry and the lock digest, and refuses with the differences |
| The pull request commits `.ingot/import` | Not used: there is no import record for it on the runner |
| The pull request switches the project to imported sources | Needs `transport = "import"` in `ingot.toml`, a visible change |
| The pull request changes `ingot.lock` and supplies a matching bundle of its own | Possible, and harmless to the credential: the pull request can only build code that it shows in its own diff, as it can without Ingot. The lock change is reviewed before merge |
| Another workflow run poisons the artifact the pull request downloads | The example selects only runs of the export workflow on this repository's `main` branch, started by `schedule` or `workflow_dispatch`, whose commit is on `main`; import then checks the content anyway |
| A symbolic link in the checkout redirects where import writes | Refused: every directory from the project down to `.ingot/import` and `.ingot/tmp` must be a real directory |
| Ingot executes something from the bundle | Never. Import copies regular files; packages have no build scripts |

The guarantee is about the credential and about integrity: a pull-request job cannot obtain
the read-only credential, and it builds the exact bytes `ingot.lock` pins or nothing.
Files are verified when a command starts and read by the compiler afterwards; see
[time of check to time of use](bundle.md#threat-model).

## GitHub Actions

Two workflows. The first one runs only from the protected default branch, holds the
credential, and uploads the bundle as a short-lived artifact. The second one runs for pull
requests with the repository's own `GITHUB_TOKEN` (read access to this repository's
artifacts, no access to the private libraries), downloads the bundle made for its
`ingot.lock` and imports it.

Set up an environment `ingot-export` (Settings, Environments) with the deployment branch
rule "main only", and store in it a fine-grained token with read-only `Contents` access to
the library repositories, as `INGOT_READ_TOKEN`. Record its rotation date.

The export workflow is dispatch-only, as febasi-standards ADR-0004 describes, plus a
daily schedule so a bundle for the current lock is always available within the artifact
retention. Both triggers run the workflow file of `main`, never one from a pull request.
After a change to `ingot.lock` merges, a maintainer dispatches it (or waits for the
schedule).

```yaml
# .github/workflows/ingot-export.yml: trusted worker, never runs pull-request code
name: ingot export

on:
  workflow_dispatch:
  schedule:
    - cron: "17 4 * * *"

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
          ingot lock --locked --refresh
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
          # gh 2.40 or newer, as preinstalled on GitHub-hosted runners.
          # Only runs of the export workflow from this repository's main branch, started by
          # schedule or workflow_dispatch (never pull_request or push), whose commit is on main.
          runs=$(gh api "repos/${GITHUB_REPOSITORY}/actions/workflows/ingot-export.yml/runs?branch=main&status=success&per_page=30" \
            --jq '.workflow_runs[]
                  | select(.event == "schedule" or .event == "workflow_dispatch")
                  | select(.head_repository.full_name == env.GITHUB_REPOSITORY)
                  | "\(.id) \(.head_sha)"')
          rm -rf ingot-bundle   # never merge into a directory the pull request committed
          echo "$runs" | while read -r id sha; do
            [ -n "$id" ] || continue
            status=$(gh api "repos/${GITHUB_REPOSITORY}/compare/${sha}...main" --jq .status) || continue
            case "$status" in ahead|identical) ;; *) continue ;; esac
            dir=$(mktemp -d)
            if gh run download "$id" --repo "$GITHUB_REPOSITORY" --name "$BUNDLE" --dir "$dir"; then
              mv "$dir" ingot-bundle
              break
            fi
            rm -rf "$dir"
          done
          if [ ! -f ingot-bundle/ingot.provenance ]; then
            echo "No exported bundle matches this ingot.lock. A pull request that changes ingot.lock"
            echo "builds its new pins after it merges and the export runs again."
            exit 1
          fi
      - name: Import and verify it against ingot.lock
        run: ingot fetch --import ingot-bundle
      - name: Build
        run: ./gradlew build -Pingot.locked=true
```

Notes:

- `include-hidden-files: true` matters: without it the artifact drops files such as
  `.gitignore` inside a package, and import then reports them missing.
- The artifact name carries the hash of `ingot.lock`, so a pull request finds the bundle
  for its own lock. Import does not rely on the name, nor on which run produced it: it
  checks the content against the checkout's `ingot.lock`. The run selection only keeps a
  pull request from picking up, or being blocked by, an artifact that a workflow run it
  controls uploaded.
- Each candidate is downloaded into a fresh directory, so a partial download never mixes
  with another one.
- The worker runs `ingot lock --locked --refresh` before exporting: it compares the locked
  commits and hashes with the hosts, so the worker never exports a lock the hosts disagree
  with.
- A pull request that changes `ingot.lock` has no bundle until the change merges, as
  febasi-standards ADR-0004 describes for the trusted worker. If a maintainer exports a
  pull request's lock by hand before merging, they should review the lock change first:
  the export reads whatever repositories that lock names with the worker's credential.
