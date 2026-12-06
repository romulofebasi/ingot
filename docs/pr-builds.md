# Pull request builds without the libraries' git credentials

A credential in a job that runs pull-request code can be read by that pull request: its build
scripts, tests and workflow file are the pull request's own. Ingot lets the pull-request job
build private git libraries **without the libraries' git credentials**.

> **The promise:** pull request builds without the libraries' git credentials.
> **The limits:** a trusted worker or a developer still holds that credential, the job keeps
> the platform's scoped token, pull-request code can read the sources it builds, private Maven
> repositories are not covered, and cached binaries need their own trust.

The five limits, in full:

1. **Someone stays authenticated.** The credential moves out of the pull-request job, not out of
   your CI: a trusted worker on the protected branch (trusted export), or the developer who runs
   `ingot vendor`, still reads the libraries with it.
2. **The job keeps the platform's token.** The pull-request job still uses the CI platform's
   scoped token, for example `GITHUB_TOKEN` with `contents: read` and `actions: read` to check
   out and to download the bundle. Ingot reads no token; git is never run with one.
3. **The sources are readable by pull-request code.** The job builds them, so its code can read,
   print or upload them. Do not use this in a public repository, or for fork pull requests, for
   libraries that must stay confidential ([property 7](guarantees.md#7-confidentiality-of-private-sources)).
4. **Private Maven repositories are not covered.** This is about git packages. `maven:`
   dependencies in standalone mode, and the artifacts Gradle or Maven resolve themselves, come
   from Maven repositories with their own credentials ([Maven artifacts](maven-artifacts.md)).
5. **Cached binaries need their own trust.** A cache directory can carry compiled jars, which are
   used only with `--trust-outputs`, as far as you trust whoever wrote it; prebuilt jars only on
   your opt-in and a trusted signer ([cache](cache.md#trust), [prebuilt](prebuilt.md)).

## Choose a transport

| | Vendoring | Trusted export (main) | Pre-merge export | Cache directory |
| :-- | :-- | :-- | :-- | :-- |
| What it is | `ingot vendor` commits the locked sources under `vendor/ingot` | A worker on the protected branch exports the lock of `main` as an artifact; the job imports it | The same worker exports a pull request's lock after a maintainer approves it | `ingot store export` / `import` carries trees and jars between machines |
| Who holds the credential | The developer who vendors | The worker, in a protected environment | The worker, behind required reviewers and an [export policy](trusted-export.md#the-export-policy) | The job that writes the cache |
| A pull request that changes `ingot.lock` | Vendors again in the same pull request; review shows the sources | Builds after it merges | Builds after approval, before merge | Needs the credential for what the cache lacks |
| Cost | Repository size; every update is a source diff | Two workflows and an environment | A third workflow, a policy file and an approval per lock change | A cache step; not a credential boundary |
| Confidentiality from pull-request code | None: the sources are committed | None (limit 3) | None (limit 3) | None |
| Guide | [Vendoring](vendor.md) | [Trusted export](trusted-export.md) | [Pre-merge export](trusted-export.md#pre-merge-export) | [Cache directories](cache.md) |

- **Vendor** when the libraries are few or small, and a source diff in review is welcome. A
  vendored build runs no git process and needs nothing from CI.
- **Use trusted export** when vendoring would bloat the repository, or the libraries change
  often. Add the **pre-merge export** when pull requests that raise a private dependency must
  build before they merge, as update pull requests do.
- **A cache directory is not a credential boundary.** It skips work another machine did, and its
  sources are checked against the lock, but a package the cache lacks is fetched from git, which
  needs the credential. A project with `transport = "vendor"` or `"import"` gets no sources from
  caches at all; caches still help with compiled outputs.

## Prepare

1. Opt in, in the root `ingot.toml`, so the choice shows in review: `transport = "vendor"` or
   `transport = "import"` under `[package]`.
2. Vendoring: run `ingot vendor` and commit `vendor/ingot`. Trusted export: create the
   `ingot-export` environment and token and add the two workflows of
   [trusted export](trusted-export.md#github-actions); for the pre-merge flow, also the
   `ingot-export-pr` environment, the policy file and its workflow.
3. Keep `.ingot/` out of version control.

## Import and build

```console
# vendoring: nothing to import
$ ./gradlew build -Pingot.locked=true

# trusted export: the pull-request job, no library credential
$ ingot fetch --import ingot-bundle
imported 2 packages into .ingot/import
$ ./gradlew build -Pingot.locked=true      # or: mvn verify -Dingot.locked=true
```

Import runs no git process and contacts no host; it checks every file of the bundle against the
checkout's own `ingot.lock`. Builds then check the imported tree against the lock again.

## Update dependencies

A dependency update changes `ingot.lock`, so the bundle of `main` no longer matches:

- **Vendoring:** run `ingot vendor` in the same pull request; the vendored diff is reviewed with
  the lock diff.
- **Trusted export:** the pull request builds after it merges and the worker runs again, or
  before it merges with the [pre-merge export](trusted-export.md#pre-merge-export), after a
  maintainer reviewed the lock diff. Update pull requests opened with `GITHUB_TOKEN` (the
  [updates workflow](ci.md#update-pull-requests)) start no workflow until someone reopens or
  pushes to them.

## The end-to-end run

The [PR builds e2e workflow](https://github.com/romulofebasi/ingot/actions/workflows/pr-builds-e2e.yml)
(`.github/workflows/pr-builds-e2e.yml`, `scripts/pr-builds-e2e.sh`) runs this guide in GitHub
Actions, with real job permissions and artifacts, on pull requests that touch the export, import
or bridge code and every week:

1. **tools** builds this checkout's CLI, Gradle plugin and Maven extension.
2. **worker** checks `scripts/pr-builds-e2e/ingot.lock` against the private library's host
   (`ingot lock --locked --refresh`), exports it with `ingot fetch --export`, and uploads the
   bundle as an artifact named after the lock's hash.
3. **pr**, with only `contents: read` and no secret, fails if the runner's git configuration
   has a credential helper, downloads the bundle (an artifact of the same run), puts a `git`
   on the `PATH` that fails the job if anything runs it, imports the bundle into a Gradle and a
   Maven project, and runs a full `./gradlew build -Pingot.locked=true` and
   `mvn verify -Dingot.locked=true`.

The private library is `github.com/romulofebasi/ingot-e2e-private`, one tagged commit that
`scripts/pr-builds-e2e.sh library` writes identically every time, so the committed lock pins
the same commit wherever the library lives. Which worker runs depends on one switch, the
repository variable `INGOT_E2E_PRIVATE`:

| | `INGOT_E2E_PRIVATE` unset | `INGOT_E2E_PRIVATE=true` |
| :-- | :-- | :-- |
| `pull_request` runs | Stand-in | Stand-in |
| Scheduled and dispatched runs | Stand-in, with a notice | The real private repository, through the `ingot-e2e` environment; a missing secret fails the run |

The stand-in is a local bare copy of the same commit, read through `url.insteadOf`. The real
worker gets `INGOT_E2E_READ_TOKEN` from the environment `ingot-e2e`, whose deployment
branches are `main` only: a pull request, or a dispatch of another branch, never reaches the
secret, even if it edits the workflow. The worker writes the token to a file only git's
credential helper reads and removes it from the environment before Ingot starts. The
pull-request job is identical either way. So the weekly run exercises a real private
repository only while `INGOT_E2E_PRIVATE` is `true`.

To enable the real library, a maintainer:

1. creates the private repository `romulofebasi/ingot-e2e-private` (empty), then pushes the
   library to it: `sh scripts/pr-builds-e2e.sh library /tmp/ingot-e2e-private`, then
   `git -C /tmp/ingot-e2e-private push https://github.com/romulofebasi/ingot-e2e-private.git main v1.0.0`;
2. creates a fine-grained personal access token with access to that repository only and the
   permission "Contents: read-only";
3. in `romulofebasi/ingot`, creates the environment `ingot-e2e` with deployment branches limited
   to `main` (no required reviewers needed), and stores the token in it as the environment
   secret `INGOT_E2E_READ_TOKEN`;
4. sets the repository variable `INGOT_E2E_PRIVATE` to `true`;
5. runs the workflow once with `workflow_dispatch` on `main` and checks that the job
   "Trusted worker exports the private library" ran instead of the stand-in.

What the run does not cover: the artifact lookup across workflow runs and the
`pull_request_target` gate of the pre-merge export, which need the workflows on the default
branch of a repository that uses them. The pre-merge recipe's lookup is written against what
GitHub reports for such runs (see [trusted export](trusted-export.md#attacks-on-the-recipe)).
