# CI: checks, drift watch and update pull requests

## First: private libraries in pull request builds

If your project depends on private git libraries, decide first how pull request jobs get them.
A credential in a job that runs pull-request code can be read by that pull request, so Ingot
offers **pull request builds without the libraries' git credentials**: a trusted worker or a
developer still holds that credential, the job keeps the platform's scoped token, pull-request
code can read the sources it builds, private Maven repositories are not covered, and cached
binaries need their own trust.

| Transport | In one line |
| :-- | :-- |
| [Vendoring](vendor.md) | Commit the locked sources; builds need nothing from CI |
| [Trusted export](trusted-export.md) | A protected worker exports the lock of `main`; the pull-request job imports it |
| [Pre-merge export](trusted-export.md#pre-merge-export) | The same worker exports a pull request's changed lock, after a maintainer approves it |

[Pull request builds](pr-builds.md) compares them with caches, states the limits in full, and
links the end-to-end run in Actions. With only public dependencies, skip to the gate below.

## Checks and scheduled workflows

Ingot needs no service of its own in CI. This page covers the gate every pull request runs,
and two scheduled workflows that give back, as information, what the warm path no longer
reads on every build ([freshness](freshness.md), [ADR-0015](adr/0015-freshness-without-phoning-home.md)).

| Workflow | Runs on | Does | Token permissions |
| :-- | :-- | :-- | :-- |
| Your build | `pull_request`, `push` | `ingot lock --locked` (and `ingot fetch --verify` with a restored cache) | `contents: read` |
| [`ingot-drift.yml`](ci/ingot-drift.yml) | daily `schedule`, `workflow_dispatch` | `ingot lock --locked --refresh`; opens or updates one issue when it fails | `contents: read`, `issues: write` |
| [`ingot-updates.yml`](ci/ingot-updates.yml) | weekly `schedule`, `workflow_dispatch` | `ingot outdated --format json`, then `ingot update` and one pull request per update | `contents: write`, `pull-requests: write` |

Copy the two templates into `.github/workflows/` of your repository. For a library,
`ingot init --library` writes a locked CI job and a release workflow with the API diff gate
([publishing a library](release.md#publishing-a-library)). Update hints are always
off in CI ([the hint](freshness.md#the-hint)); these workflows are their CI counterpart.

## The gate

```yaml
- run: ingot lock --locked        # fails when ingot.lock is not what ingot.toml resolves to
- run: ingot fetch --verify       # only when $INGOT_HOME is restored from a cache
```

`--locked` never writes; it fails on any difference. With an empty `$INGOT_HOME` every tree
is hashed as it is written, so this is already a full check
([lockfile CI notes](lockfile.md#ci)).

## Drift watch

The fast path and [settled packages](lockfile.md#settled-packages) do not read the hosts of
untouched packages, so a tag moved or deleted on a host is found by the next command that
reads it ([ADR-0004](adr/0004-lockfile-as-integrity-record.md), rule 3). The drift workflow
makes that read happen every day: `ingot lock --locked --refresh` reads every package from its
host and fails on a moved or deleted tag, and on a lock that is out of date.

On failure it writes the command's output and an `ingot outdated` report into an issue titled
"Ingot: the scheduled lock check fails". While that issue is open, later failures add a comment
instead of a new issue. The run stays red, so the Actions tab shows it too. Close the issue
after fixing the lock: a moved tag is never accepted automatically; if the new commit is
legitimate, delete that `[[package]]` entry from `ingot.lock`, run `ingot lock` and review the
change.

## Re-resolving from the manifests

Offline checks (`--locked` on the fast path, `--verify`) compare the build with `ingot.lock`.
The lock's digests (`inputs`, `maven-inputs`, `[[processor-path]]`) are plain SHA-256, not keyed:
a hand-edited lock whose digests were recomputed passes them, and only review of the lock diff
or a run that resolves again from the manifests catches it (security review of ING-43). So CI
should also resolve from the manifests, on a schedule or on protected branches:

| Mode | Command | Re-resolves |
| :-- | :-- | :-- |
| Standalone | `ingot build --locked --refresh` | Every git package from its host, the Maven graph and every package's processor path; any difference with the lock fails |
| Gradle bridge | `./gradlew build -Pingot.locked=true -Pingot.refresh=true` | Every git package from its host. Gradle resolves processor paths and Maven artifacts itself on every build, and the core checks processor jars against the lock |
| Maven bridge | `mvn verify -Dingot.locked=true -Dingot.refresh=true` | The same, with Maven resolving |

The [drift workflow](#drift-watch) runs `ingot lock --locked --refresh`, which re-reads git
packages only: `ingot lock` does not resolve Maven artifacts or processor paths. For a standalone
project with `maven:` dependencies or annotation processors, replace that command in the template
with `ingot build --locked --refresh`. See also
[build customization](build-customization.md#ci-re-resolve-from-the-manifests).

## Update pull requests

Once a week the updates workflow reads `ingot outdated --format json` and, for every direct
dependency with a newer release, runs `ingot update <path> <version>` on a fresh branch from
the default branch and opens a pull request:

| Update | Branch | Title |
| :-- | :-- | :-- |
| Newest compatible release | `ingot/compatible/<path>/<version>` | `chore(deps): update <path> to <version>` |
| Newest release of a higher major | `ingot/major/<path>/<version>` | `chore(deps): update <path> to <version> (new major)` |
| All compatible updates (`INGOT_GROUP: compatible`) | `ingot/compatible-updates` | `chore(deps): compatible updates of git dependencies` |

- A branch that already exists is left alone, so a pull request under review is not rewritten.
- When a newer release of the same package and kind comes out, its pull request closes the
  older one as superseded and deletes its branch.
- `ingot update` changes only the requirement string in `ingot.toml` and writes `ingot.lock`
  with the new commit and content hash; when locking fails (a conflict between majors, a broken
  release), no pull request is opened and the run logs a warning.
- Indirect packages, `rev` pins, packages with drift and hosts that could not be read are
  skipped. Drift is the drift workflow's job.

### What the default token can and cannot do

- **It never sees untrusted code.** Both workflows run only on `schedule` and
  `workflow_dispatch`, never on `pull_request` or `pull_request_target`, so no secret and no
  write token is ever exposed to a pull request from a fork.
- **Least privilege.** The drift workflow can read code and write issues; the updates
  workflow can push branches and open pull requests. Neither can change workflows
  (`workflows: write` is not granted), settings or releases.
- **Pinned actions.** Every `uses:` names a full commit SHA, with the version in a comment.
  Keep them pinned when you update them.
- **Allow pull requests.** In the repository (or organization) settings, under Actions,
  enable "Allow GitHub Actions to create and approve pull requests", or `gh pr create` fails.
- **Checks on bot pull requests.** Events caused by the default `GITHUB_TOKEN` do not start
  other workflows, so the update pull requests do not run your `pull_request` checks on their
  own. Close and reopen one, push to it, or let your required checks also run on
  `workflow_dispatch`. To have them run automatically, create the pull requests with a GitHub
  App token instead (for example from `actions/create-github-app-token`, pinned by SHA); that
  is a deliberate choice to give the workflow a credential, so it is not the default.

### Private dependencies

`GITHUB_TOKEN` reads only the repository the workflow runs in. When `ingot.toml` names other
private repositories, add a read-only credential as a secret (a fine-grained token with
"Contents: read" on those repositories, or a GitHub App) and uncomment the
"Git credentials for private dependencies" step: `gh auth setup-git` installs it as git's
credential helper, so it never appears in a URL or in the logs. Scheduled runs are the only
ones that see it. See [private libraries](adr/0008-private-libraries-vendor-and-export.md) for
the other options.

### Installing Ingot

Both templates build Ingot from its release tag with the JDK the job already sets up
(`INGOT_REF`), because no prebuilt archives are published yet. Pin `INGOT_REF` to the release
you use locally; `ingot outdated` and `ingot update` need v0.6.0 or later.

## Trying the templates

The templates were run end to end against local repositories for ING-41: the run blocks were
executed as Actions runs them, with a recording stand-in for `gh`, through nothing newer, one
compatible and one major update, a second run that leaves existing branches alone, a newer
release that supersedes an open pull request, grouped compatible updates, a clean drift check,
and a moved tag that opens an issue and then comments on it. Before relying on them, run each
once with `workflow_dispatch` in your repository.
