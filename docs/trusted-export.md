# Trusted export: pull request builds without the libraries' git credentials

A credential in a workflow that a pull request can modify can be read by that pull
request. When a project does not vendor its private packages ([vendor.md](vendor.md)), a
**trusted worker** fetches them with a read-only credential and hands a verified bundle to
the pull-request job, which holds no library credential, only the platform's scoped token.
This is the second transport of febasi-standards ADR-0004 and
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md); [pull request builds](pr-builds.md)
compares it with vendoring and caches and states its limits.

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
| The pull request makes the worker fetch other repositories | The scheduled worker exports the lock of the protected branch, never the pull request's. The [pre-merge worker](#pre-merge-export) exports a pull request's lock only after a maintainer approved that commit, and `--policy` refuses any repository outside the allowed hosts and prefixes before git runs |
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
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
        with:
          persist-credentials: false
      # Install ingot on the PATH here (see the README).
      - name: Export the locked sources
        env:
          INGOT_READ_TOKEN: ${{ secrets.INGOT_READ_TOKEN }}
        run: |
          # git reads the token through a credential helper; Ingot never reads it.
          # shellcheck disable=SC2016 # expanded by the helper, not here
          git config --global credential.https://github.com.helper \
            '!f() { echo username=x-access-token; echo "password=${INGOT_READ_TOKEN}"; }; f'
          ingot lock --locked --refresh
          ingot fetch --export ingot-bundle
      - uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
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
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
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
          # schedule or workflow_dispatch (never pull_request or push), whose commit is on main;
          # and pre-merge exports started by pull_request_target, which runs the workflow file
          # of the pull request's base branch and gets the credential only for main.
          runs=$(
            gh api "repos/${GITHUB_REPOSITORY}/actions/workflows/ingot-export.yml/runs?branch=main&status=success&per_page=30" \
              --jq '.workflow_runs[]
                    | select(.event == "schedule" or .event == "workflow_dispatch")
                    | select(.head_repository.full_name == env.GITHUB_REPOSITORY)
                    | "\(.id) \(.head_sha)"'
            # No branch filter and no commit check here: a pull_request_target run reports the
            # pull request's head branch and head commit, not main (see below).
            gh api "repos/${GITHUB_REPOSITORY}/actions/workflows/ingot-export-pr.yml/runs?event=pull_request_target&status=success&per_page=30" \
              --jq '.workflow_runs[]
                    | select(.event == "pull_request_target")
                    | select(.repository.full_name == env.GITHUB_REPOSITORY)
                    | "\(.id) -"' || true
          )
          rm -rf ingot-bundle   # never merge into a directory the pull request committed
          echo "$runs" | while read -r id sha; do
            [ -n "$id" ] || continue
            if [ "$sha" != "-" ]; then
              status=$(gh api "repos/${GITHUB_REPOSITORY}/compare/${sha}...main" --jq .status) || continue
              case "$status" in ahead|identical) ;; *) continue ;; esac
            fi
            dir=$(mktemp -d)
            if gh run download "$id" --repo "$GITHUB_REPOSITORY" --name "$BUNDLE" --dir "$dir"; then
              mv "$dir" ingot-bundle
              break
            fi
            rm -rf "$dir"
          done
          if [ ! -f ingot-bundle/ingot.provenance ]; then
            echo "No exported bundle matches this ingot.lock. A pull request that changes ingot.lock"
            echo "gets one when a maintainer approves its pre-merge export (ingot-export-pr.yml);"
            echo "then re-run this job."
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
- A pull request that changes `ingot.lock` has no bundle from this worker until the change
  merges, as febasi-standards ADR-0004 describes for the trusted worker. To build it before
  merge, add the [pre-merge export](#pre-merge-export). Never export a pull request's lock
  without `--policy`: the export reads whatever repositories that lock names with the
  worker's credential.

## Pre-merge export

A pull request that raises a private dependency can get a bundle before it merges, after a
maintainer approved its lock change ([ADR-0034](adr/0034-pre-merge-export.md)). A second
worker reads **one file** of the pull request, `ingot.lock` at the approved commit, as data. It
never checks out, builds or runs anything from the pull request, and never reads its
`ingot.toml`: export does not resolve, so the manifest, the trust policy and the export policy
all come from the default branch.

### The export policy

`ingot fetch --export <dir> --policy <file>` refuses a lock that names a repository outside the
policy, before any git process starts and before anything is written:

```toml
# .github/ingot-export-policy.toml, read from the default branch
packages = "base"          # "any" (default) or "base": see below

[[allow]]
host = "github.com"        # exact host; add ":port" when the URLs name one
prefix = "acme/"           # whole path segments; a trailing "/" means strictly below
schemes = ["https", "ssh"] # optional, this is the default; "git" may be added, "file" never
```

Every entry of the lock must pass, in this order (the rule name is in the error):

| Rule | The entry is refused when |
| :-- | :-- |
| `url` | Its source is not one of the [git URL forms](security.md#git-urls), or not in canonical form: a path segment with anything but ASCII letters, digits, `.`, `_`, `~` and `-`, a `.` or `..` segment, an empty segment, percent-encoding, a query, a fragment or a backslash. Nothing is decoded |
| `local` | It is a local path or a `file://` URL. A policy never allows one |
| `host` | No `[[allow]]` names its host (compared in lower case, port included) |
| `prefix` | No rule for that host has a prefix of its path: `acme/` covers `acme/money.git`, not `acmeevil/money.git` nor `acme` itself |
| `scheme` | The matching rules do not allow its scheme (`user@host:path` counts as `ssh`) |
| `revision` | It pins a commit without a tag (`rev`). With `packages = "base"`, an unchanged `rev` entry of the base lock passes; with `packages = "any"` there is no base, so every `rev` entry is refused |
| `new-package` | With `packages = "base"`: the base lock does not have it |
| `source` | With `packages = "base"`: its source or subdirectory differs from the base lock |
| `same-version` | With `packages = "base"`: the same version as the base lock, another commit |
| `raised-version` | With `packages = "base"`: a version that is not higher than the base lock's |
| `tag` | After the checks above pass: its host has no such tag, or the tag names another commit or another version. Only tags are read (`ls-remote`); no tree is fetched before every entry passes |

Every lock, with or without a policy, must also call a tagged entry by the version of its tag
(`version = "1.4.0"` with `tag = "v1.4.0"`, or `lib/v1.4.0` in `lib`); otherwise reading the lock
fails, so the commit of `v1.0.0` can never pass as an upgrade to `9.9.9`.

With `--policy`, git never follows an HTTP redirect (`http.followRedirects=false`, which wins over
the worker's git configuration). A renamed or transferred repository redirects to its new path,
and following it would send the worker's credential to a path the policy did not allow; the
export fails instead, saying the host redirected. Put the repository's new URL in `ingot.lock`
(through a manifest change and `ingot lock`). Other commands keep git's default, which follows
the first redirect: there is no policy to escape, and renamed repositories keep working.

```console
$ ingot fetch --export bundle --policy .github/ingot-export-policy.toml --base-lock base.lock
error: the export policy refuses 1 package of ingot.lock; no repository was read (docs/trusted-export.md#the-export-policy):
  example.com/acme/decimal: rule new-package: the base lock does not have it; a maintainer allows a new package by name with --allow-new example.com/acme/decimal
```

With `packages = "base"`, `--base-lock <file>` (the lock of the default branch) is required, and
a lock may only keep packages unchanged or raise their versions. A maintainer allows a new
package, or a changed source, by name with `--allow-new <path>` (repeatable); it must still pass
every repository rule. `--base-lock` and `--allow-new` are refused without
`packages = "base"`, and `--policy` only goes with `--export`.

The policy is the inner fence. The outer one is the token: give the worker a fine-grained token
that reads only the library repositories, so a mistake in either still leaves the other.

### The workflow

Create a second environment, `ingot-export-pr`: **required reviewers** (the maintainers),
**Prevent self-review** on, administrators **not** allowed to bypass, deployment branches
"main only", and the read-only token as `INGOT_READ_TOKEN`. Commit the policy file above to
`.github/ingot-export-policy.toml`. Then add this workflow next to `ingot-export.yml`; the
pull-request workflow above already accepts its bundles.

```yaml
# .github/workflows/ingot-export-pr.yml: pre-merge export, never runs pull-request code
name: ingot export (pull request)
run-name: "ingot export for #${{ github.event.pull_request.number }} at ${{ github.event.pull_request.head.sha }}"

on:
  pull_request_target:
    types: [opened, synchronize, reopened]
    paths: [ingot.lock]

permissions: {}

# A new push cancels a run of the same pull request that still waits for approval.
concurrency:
  group: ingot-export-pr-${{ github.event.pull_request.number }}
  cancel-in-progress: true

env:
  PR: ${{ github.event.pull_request.number }}
  HEAD_SHA: ${{ github.event.pull_request.head.sha }}

jobs:
  describe:
    # Same-repository pull requests into the default branch only. No credential.
    if: >-
      github.event.pull_request.head.repo.full_name == github.repository &&
      github.event.pull_request.base.ref == github.event.repository.default_branch
    runs-on: ubuntu-latest
    permissions:
      contents: read
    steps:
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1; the base branch, never the pull request
        with:
          persist-credentials: false
      - name: Read ingot.lock of the head commit, as data
        env:
          GH_TOKEN: ${{ github.token }}
        run: |
          case "$HEAD_SHA" in *[!0-9a-f]*) exit 1 ;; esac
          [ "${#HEAD_SHA}" -eq 40 ] || exit 1
          # One file of one commit through the API: nothing of the pull request is checked out.
          gh api "repos/${GITHUB_REPOSITORY}/contents/ingot.lock?ref=${HEAD_SHA}" \
            --jq 'if .type == "file" and .encoding == "base64" then .content else error("not a regular file") end' \
            | base64 -d > "$RUNNER_TEMP/pr.lock"
      - name: Show what an approval covers
        run: |
          # diff exits 1 when the files differ and 2 on trouble; only 0 and 1 are expected.
          status=0
          diff -u ingot.lock "$RUNNER_TEMP/pr.lock" > "$RUNNER_TEMP/lock.diff" || status=$?
          [ "$status" -le 1 ] || exit 1
          # The summary must show the whole change, so a lock or diff that may not fit fails the run.
          cap=262144
          for f in "$RUNNER_TEMP/pr.lock" "$RUNNER_TEMP/lock.diff"; do
            if [ "$(wc -c < "$f")" -gt "$cap" ]; then
              echo "::error::$(basename "$f") is larger than ${cap} bytes; review and export this lock by hand."
              exit 1
            fi
          done
          {
            echo "### ingot.lock of #${PR} at ${HEAD_SHA}"
            echo
            echo "Approving **export** reads, with the library credential, the repositories this lock names,"
            echo "as far as .github/ingot-export-policy.toml of the default branch allows. Diff against the base:"
            echo
            # Indented, never fenced: a lock cannot close the code block and restyle the summary.
            sed 's/^/    /' "$RUNNER_TEMP/lock.diff"
          } >> "$GITHUB_STEP_SUMMARY"

  export:
    needs: describe
    runs-on: ubuntu-latest
    environment: ingot-export-pr # required reviewers, default branch only, holds INGOT_READ_TOKEN
    permissions:
      contents: read
      pull-requests: read
    steps:
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
        with:
          persist-credentials: false
      - name: Check that the approved commit is still the head of the open pull request
        env:
          GH_TOKEN: ${{ github.token }}
        run: |
          now=$(gh api "repos/${GITHUB_REPOSITORY}/pulls/${PR}" --jq 'if .state == "open" then .head.sha else "closed" end')
          if [ "$now" != "$HEAD_SHA" ]; then
            echo "::error::#${PR} is now at ${now}, not ${HEAD_SHA}: approve the run for the new head instead."
            exit 1
          fi
      - name: Read ingot.lock of the approved commit, as data
        env:
          GH_TOKEN: ${{ github.token }}
        run: |
          case "$HEAD_SHA" in *[!0-9a-f]*) exit 1 ;; esac
          [ "${#HEAD_SHA}" -eq 40 ] || exit 1
          gh api "repos/${GITHUB_REPOSITORY}/contents/ingot.lock?ref=${HEAD_SHA}" \
            --jq 'if .type == "file" and .encoding == "base64" then .content else error("not a regular file") end' \
            | base64 -d > "$RUNNER_TEMP/pr.lock"
          cp ingot.lock "$RUNNER_TEMP/base.lock"
          cp "$RUNNER_TEMP/pr.lock" ingot.lock
      # Install ingot on the PATH here (see the README), from a release, never from the pull request.
      - name: Export it under the export policy of the default branch
        env:
          INGOT_READ_TOKEN: ${{ secrets.INGOT_READ_TOKEN }}
          INGOT_HOME: ${{ runner.temp }}/ingot-home
        run: |
          # git reads the token through a credential helper; Ingot never reads it.
          # shellcheck disable=SC2016 # expanded by the helper, not here
          git config --global credential.https://github.com.helper \
            '!f() { echo username=x-access-token; echo "password=${INGOT_READ_TOKEN}"; }; f'
          ingot fetch --export "$RUNNER_TEMP/ingot-bundle" \
            --policy .github/ingot-export-policy.toml --base-lock "$RUNNER_TEMP/base.lock"
      - uses: actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2
        with:
          name: ingot-bundle-${{ hashFiles('ingot.lock') }}
          path: ${{ runner.temp }}/ingot-bundle
          include-hidden-files: true
          retention-days: 3
```

The flow for a pull request that raises a private dependency:

1. The push starts the pull request's `ci` job, which finds no bundle and fails, and a run of
   `ingot-export-pr` named after the head SHA. Its `describe` job writes the lock diff of that
   SHA into the run summary; `export` waits for approval.
2. A maintainer reviews the lock diff in the run summary, checks that the SHA in the run name is
   the pull request's head, and approves `export`.
3. `export` checks the head again, reads the lock of that SHA, and exports it under the policy.
4. The maintainer re-runs the failed `ci` job (a run started with `GITHUB_TOKEN` cannot start
   it), which downloads the bundle named after its `ingot.lock` and imports it.

Pull requests opened with `GITHUB_TOKEN`, such as those of the
[updates workflow](ci.md#update-pull-requests), start no workflow, so neither `ci` nor this
export runs for them until someone closes and reopens them or pushes to them.

A pull request that adds a package is refused with rule `new-package`. Either merge it without a
pre-merge build, or dispatch a run with `--allow-new <path>` from a variant of this workflow
that takes the package path as a `workflow_dispatch` input, behind the same environment.

### Attacks on the recipe

| Attack | Why it fails |
| :-- | :-- |
| Pwn request: the pull request edits `ingot-export-pr.yml`, a build script or an action so the worker runs it | `pull_request_target` runs the workflow file of the base branch. The worker checks out the base branch and reads only `ingot.lock` of the pull request through the API, so there is nothing of the pull request on disk to run. No step interpolates pull-request text into a script: the number and the SHA go through `env`, and the SHA is checked to be 40 hexadecimal characters |
| The pull request edits `ingot.toml`, the trust policy or the export policy to widen what the worker reads | Those come from the base checkout. A change to them takes effect after it merges |
| The lock names a repository outside the organization, an encoded path (`%2e%2e`), a `..` segment, a look-alike host, a port, a local path or a remote helper | Refused by `--policy` before any git process starts (rules `url`, `local`, `host`, `prefix`, `scheme`) |
| The lock names an allowed repository but an unreleased commit (a branch, a fork in the network) | Rule `revision` for a `rev` entry; rule `tag` when the locked tag does not name that commit on the host |
| The lock labels a downgrade as an upgrade (`version = "9.9.9"` with `tag = "v1.0.0"`) | Reading the lock fails: a tagged entry's version must be its tag's. Rule `tag` checks it again against the host |
| An allowed repository was renamed or transferred, and its old URL redirects outside the prefix | With `--policy` git does not follow redirects; the export fails and the lock needs the new URL |
| Push after approval: the author pushes a new lock between review and approval, or while the export runs | Each run exports the lock of the SHA in its own event, read by SHA, so it cannot change under the run. The SHA is in the run name and the reviewed diff is in that run's summary. A new push cancels a run still waiting for approval (concurrency), and the approved job fails if the head moved. A later lock gets no bundle without a new approval, since import checks the bundle against the pull request's own lock |
| Approving a stale run: two pending runs, the reviewer approves the older one | The newer push cancelled the older run; if both were somehow pending, the older one fails its head check |
| A label applied by someone with triage access, or a label that survives a push | Not used: the gate is the environment's required reviewers |
| A pull request from a fork, or into another base branch with its own copy of the workflow | `describe` (and so `export`) runs only for same-repository pull requests into the default branch, and the environment allows only the default branch, so a pull request based on another branch never gets the secret |
| Artifact poisoning: another run uploads `ingot-bundle-<hash>` for the pull-request job to take | The pull-request job takes pre-merge bundles only from `pull_request_target` runs of `ingot-export-pr.yml` in this repository; a run started by `pull_request`, by `workflow_dispatch` on a branch or from a fork is skipped. A `pull_request_target` run of a pull request into another base branch runs that branch's workflow file, without the credential (the environment allows only main), so it can upload a bundle but not read a private library. Import checks every file against the pull request's own lock, so a foreign bundle can at most match what that lock already pins, which the pull request could build from its own code anyway. The lookup does not filter pre-merge runs by branch or commit: for a `pull_request_target` run, the Actions API reports the pull request's head branch as `head_branch` and its head commit as `head_sha` (checked on public runs for ING-83), so `branch=main` would never match and the commit is not on main |
| Cache poisoning: the worker restores a cache that pull-request code wrote, or saves one that later main builds restore | The worker uses no `actions/cache` and a fresh `INGOT_HOME` under `RUNNER_TEMP`. Do not add one: a `pull_request_target` run has the cache scope of the base branch |
| The worker's token is used for more than reading the lock | `permissions: {}` at the top; `describe` gets `contents: read`, `export` adds `pull-requests: read`. The checkout does not persist the token. The library token is only in `export`, behind the approval |
| A self-hosted runner shared with pull-request jobs | Out of the recipe: use GitHub-hosted runners, or a runner only trusted jobs use |
| The exported sources leak through the pull-request job | Not prevented, as for every trusted export ([what it protects](#what-it-protects-and-what-it-does-not)) |

The Ingot side of this flow is covered by tests with local stand-ins for the hosts
(`PreMergeExportTest`, `PreMergeExportCommandTest`, `PreMergeRedirectTest`); the workflows
above pass `actionlint`. The export, the artifact handoff and a full Gradle and Maven build in
a job with no library credential run in GitHub Actions every week
([the end-to-end run](pr-builds.md#the-end-to-end-run)), against a real private repository only
while the repository variable `INGOT_E2E_PRIVATE` is `true`, and against a local stand-in of
the same commit otherwise. The `pull_request_target` gate itself needs these workflows on the
default branch of a repository that uses them.
