# ADR 0034: Pre-merge export of a pull request's lock, under an export policy and a maintainer gate

## Status

Accepted (with ING-82)

## Date

2026-12-06

## Context

Trusted export ([ADR-0008](./0008-private-libraries-vendor-and-export.md)) exports the lock of
the protected branch, so a pull request that raises a private dependency has no bundle until it
merges. That conflicts with "build before merge". Exporting a pull request's lock by hand is
possible but undesigned: `ingot fetch --export` reads every repository the lock names with the
worker's credential, so a lock written by the pull request could make the worker read any
repository the credential reaches and hand its sources to the pull request (ING-82, #161).

Three things are attacker-controlled in a pull request: its files (including `ingot.lock`,
`ingot.toml` and workflow files on its branch), the timing of its pushes, and, for anyone with
triage access, its labels. The worker must not run anything from it, must read only the lock as
data, must read only repositories the organization meant to expose, and must export only a lock
a maintainer looked at.

The pieces already exist: the lock parser refuses any source that is not one of the documented
git URL forms ([ING-71](https://github.com/romulofebasi/ingot/issues/71), ING-72, ING-73);
export never resolves and compares every tree with its locked hash; import checks the bundle
against the pull request's own lock.

## Decision

1. **The worker reads data, not code.** A pre-merge worker reads one file of the pull request,
   `ingot.lock` at the exact head commit that was approved, through the GitHub Contents API (or
   `git cat-file blob <sha>:ingot.lock` after fetching that commit, never `git show`, which can
   run a textconv driver). It never checks out, builds or runs pull-request content, and never
   reads the pull request's `ingot.toml`: export does not resolve, so the base branch's manifest
   (its trust policy included) and its policy file are used.
2. **`ingot fetch --export <dir> --policy <file>`.** The policy is enforced by Ingot, not only by
   the workflow, so a recipe cannot drop a check by accident. With `--policy`, before any git
   process starts and before anything is written, every lock entry must pass:
   - the URL rules of the lock parser (checked again, for defense in depth);
   - a stricter canonical form: path segments of ASCII letters, digits, `.`, `_`, `~` and `-`
     only, no `.` or `..` segment, no empty segment, no percent-encoding, query, fragment or
     backslash. Anything else is refused, never decoded;
   - one `[[allow]]` rule whose `host` equals the URL's host (case-insensitive, with the port if
     the URL names one), whose `prefix` is a prefix of the path on whole segments (`acme/` does
     not cover `acmeevil/`; a trailing `/` means strictly below), and whose `schemes` include
     the URL's (`https` and `ssh` by default; `git` on request; local paths and `file://` never);
   - a tag: a `rev` entry passes only unchanged from the base lock, because no tag vouches for
     its commit.

   After those offline checks pass, the worker reads the tags of the allowed repositories from
   their hosts (no tree is fetched yet) and refuses an entry whose tag does not name the locked
   commit and version there (rule `tag`). Without that, a lock could pass off any commit of an
   allowed repository as a release, and its content hash would agree. Independently of any
   policy, reading a lock fails when a tagged entry's `version` is not the version its tag names
   (with the subdirectory prefix), so a lock cannot label the commit of `v1.0.0` as `9.9.9` and
   pass it for an upgrade in base-lock mode (adversarial review of this ADR).

   With `--policy`, every git process runs with `http.followRedirects=false`, passed the way
   `git -c` is so it wins over the worker's configuration: a renamed or transferred repository
   redirects, and git would carry the host's credential to a path the policy did not allow. A
   renamed repository then needs its new URL in the lock. Other commands keep git's default
   (follow the initial redirect): without a policy there is no prefix to escape, and developers
   rely on renamed repositories still resolving.
3. **Base-lock mode.** `packages = "base"` in the policy makes `--base-lock <file>` (the lock of
   the protected branch) mandatory. Every entry must then be in the base lock with the same
   source and subdirectory, either unchanged (same version, same commit) or at a strictly higher
   version. A new package, a changed source, a downgrade or a version that moved to another
   commit is refused, unless a maintainer names the package with `--allow-new <path>`; such a
   package still has to pass every repository rule. `--allow-new` and `--base-lock` are refused
   without `packages = "base"`, and `--allow-new` must name a package of the lock.
4. **The policy file** is TOML, read from the protected branch, never from the pull request:

   ```toml
   packages = "base"          # "any" (default) or "base"

   [[allow]]
   host = "github.com"
   prefix = "acme/"
   schemes = ["https", "ssh"] # optional; this is the default
   ```

   Unknown keys, an empty prefix, a prefix with an unsafe segment and an empty or unknown scheme
   list are errors. Every refused entry is reported with its package path and the rule name
   (`url`, `local`, `host`, `prefix`, `scheme`, `revision`, `new-package`, `source`,
   `same-version`, `raised-version`, `tag`).
5. **The maintainer gate is a GitHub environment with required reviewers**, not a label. The
   recipe runs on `pull_request_target` (the workflow file of the base branch, never the pull
   request's) for same-repository pull requests that change `ingot.lock`, and binds the approval
   to one head commit:
   - each run carries the head SHA of its event in its name and exports the lock of exactly that
     SHA, read by SHA, so what is exported cannot change after approval;
   - a first job without credentials writes the lock diff for that SHA into the run summary, so
     the reviewer approves what they see;
   - a concurrency group per pull request with `cancel-in-progress` cancels a run still waiting
     for approval when a new push arrives, so a new push invalidates a pending approval;
   - the approved job checks through the API that the pull request is open and its head is still
     that SHA before it reads anything, and fails otherwise;
   - the environment holds the credential, allows only the default branch, and should have
     "Prevent self-review" on and administrator bypass off.

   Labels were rejected: anyone with triage access can apply one, a label is not bound to a
   commit and survives later pushes, and removing it on `synchronize` races with the export.
6. **Consumption is bound to the lock bytes, not to the approval.** The bundle is named after
   the hash of the exported lock, and the pull-request job imports only a bundle that matches its
   own `ingot.lock` file by file. A push that changes the lock has no matching bundle; a push that
   leaves it byte-identical reuses the approved export, because nothing the worker read changed.
   The pull-request job accepts pre-merge bundles only from `pull_request_target` runs of the
   export workflow on the default branch of the same repository.

## Consequences

### Positive

- A pull request that raises a private dependency builds before merge, after one approval, with
  no credential in its job.
- A lock that names a repository outside the policy is refused before any network access, with
  the package and the rule.
- The policy works for any CI: it lives in Ingot, and the workflow only passes files.

### Negative

- A second environment and a policy file to maintain; an approval per lock change.
- The pull-request job runs before the approval and fails for lack of a bundle; a maintainer
  re-runs it after the export (events made with `GITHUB_TOKEN` do not start workflows).
- A pull request that adds a package needs `--allow-new` from a maintainer, which the recipe
  does not automate; or the policy can use `packages = "any"`, which relies on host and prefix
  alone.

### Risks

- The policy bounds repositories and requires matching tags, not which releases are wise: an
  approved lock can raise to any tagged version of an allowed repository. Mitigation: review of
  the lock diff, the trust policy of the base manifest (signed tags) applied by the export, and
  a fine-grained token that reaches only the library repositories.
- Confidentiality of the exported sources from pull-request code is unchanged (out of scope):
  the pull-request job can read whatever it imports.
- A misconfigured environment (no reviewers, any branch, bypass allowed) removes the gate.
  Mitigation: the documented settings, and the head check that fails a stale approval.

## Alternatives Considered

- A label applied by maintainers: rejected (decision 5).
- `workflow_run` after the pull request's CI: its payload and artifacts come from a run of
  pull-request code, a classic artifact-poisoning path, and it adds a full CI run of latency.
- `workflow_dispatch` with the PR number and SHA as inputs: sound, and binds the SHA
  explicitly, but anyone with write access can dispatch; the reviewers of the environment would
  still be the gate. Kept as a variant in the guide's notes rather than the main recipe.
- Enforcing the policy only in YAML (for example with `jq` over the lock): duplicated parsing of
  URLs, easy to drop, and impossible to test as Ingot's own rules.
- Resolving the pull request's manifest on the worker (`ingot lock --locked --refresh`):
  resolution reads manifests of dependencies, which can name repositories outside the lock.

## References

- [Trusted export](../trusted-export.md#pre-merge-export), [guarantees](../guarantees.md),
  [ADR-0008](./0008-private-libraries-vendor-and-export.md), [git URLs](../security.md#git-urls)
- Code: `ingot-core` `bundle.ExportPolicy`, `Workspace.export`; `ingot-cli` `Main.fetch`
- Tracking: [ING-82](https://github.com/romulofebasi/ingot/issues/161); the end-to-end run on
  GitHub: [ING-83](https://github.com/romulofebasi/ingot/issues/162)
