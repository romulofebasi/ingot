# ADR 0015: Freshness without phoning home

## Status

Accepted

## Date

2026-11-30

## Context

Since ING-27 and ING-40 a warm command reads no git host: the fast path answers an unchanged
manifest from `ingot.lock` and the cache, and settled packages answer an edited one
([ADR-0004](./0004-lockfile-as-integrity-record.md), amendments of rule 3). That made the
no-op path fast and made two things invisible: new releases of the dependencies, and host-side
drift (a locked tag that was moved or deleted) on packages nothing re-reads. The second is
still caught by `--refresh`, but only if someone runs it.

Git-native dependencies have no Dependabot or Renovate support that understands
`ingot.toml`. Package managers that solve this tend to do it with a network call on every
build or a background service (npm's update notifier, Homebrew's auto-update), which costs
time, breaks offline work and leaks usage. Ingot's claim is speed and reproducibility
([ADR-0011](./0011-performance-budgets-and-benchmarking.md)); a check that adds latency to the
hot path, or that prints into machine-readable output, contradicts it.

The building blocks already exist: online commands list each host's tags (`git ls-remote`,
[minimal fetch](../architecture.md#minimal-fetch)), reads run in parallel within the per-host
limit ([parallel resolution](../architecture.md#parallel-resolution)), the language server
lists tags for completion, and `$INGOT_HOME` holds per-machine state.

## Decision

1. **`ingot outdated`** compares every package of `ingot.lock` with its host: the locked
   version, the newest compatible release (same major, above the lock; pre-releases only for a
   locked pre-release), the newest release of a higher major, the tag dates the mirror already
   has, and integrity drift: the locked tag moved (names another commit) or deleted. Each host
   is read with one `git ls-remote`, in parallel within the `INGOT_JOBS` per-host limit. It is
   read-only: it never writes `ingot.lock`, never creates or fetches into a mirror, and never
   downloads a tree to learn a date. A host that cannot be read is reported on its row and does
   not stop the others.
2. **Output contract.** Text for people; `--format json` (alias `--json`) emits
   `ingot.outdated/1`, validated by `schemas/ingot.outdated-1.schema.json`; fields are only
   added within `/1`. Exit codes: 0 when the report is complete; 1 when a tag moved or was
   deleted or a host could not be read (drift is an integrity problem, as for
   `ingot lock --refresh`); 2 for usage; with `--exit-code`, 3 when a direct dependency has a
   newer release. Updates count direct dependencies only, because only they can be raised by
   editing the manifest; indirect rows are shown and marked. A `rev` pin shows the newest
   release but is not counted as an update: it is a deliberate choice.
3. **`ingot update <path> [<version>]`** raises the root requirement of a direct dependency
   (default: the newest compatible release on the host; otherwise the given version, which must
   be a tag of the host, any major), rewrites only that string in `ingot.toml`, and locks. If
   locking fails, the manifest is restored. Indirect packages and `rev` pins are refused with a
   reason. This is the primitive the update workflow uses; it never edits by pattern matching.
4. **The freshness record.** `$INGOT_HOME/freshness/<sha256(url)[0:16]>` holds, per
   repository URL, the time of the last host read and every version tag with its commit. It is
   written by whatever command already read that host's tags: `lock` and `resolve` when they go
   to the network, `--refresh`, `outdated`, `update`, and language server completion. No
   command makes a network call to write it. Writing is best effort and atomic; an unreadable
   record is treated as absent.
5. **Hints.** After `lock`, `fetch`, `vendor`, `tree` and `resolve` (not `--json`), Ingot may
   print one line on stderr, computed from `ingot.toml`, `ingot.lock` and the records only:
   moved tags first, then compatible updates and new majors of direct dependencies, otherwise
   the number of packages whose host was not read for 14 days. It prints only when all hold:
   stdin and stdout are a terminal; no CI variable is set (`CI`, `GITHUB_ACTIONS`, `GITLAB_CI`,
   `BUILDKITE`, `JENKINS_URL` and the others in docs/freshness.md; `false` and `0` do not
   count); `INGOT_NO_UPDATE_HINTS` is not set; and no hint was shown for this project in the
   last 24 hours. The checks run cheapest first, and any failure is swallowed. `model`,
   `resolve --json`, `outdated --format json` and `lsp` never print a hint, so stdout and stderr
   of machine-readable commands are unchanged.
6. **What hints may claim.** A record may predate the lock (a teammate locked a release this
   machine has not seen), so a tag missing from a record is never called deleted by a hint or
   the editor; only `outdated`, which reads the host, reports deletions. A tag whose recorded
   commit differs from the lock is reported as "moved on the host" with the read date, and
   `outdated` confirms it.
7. **Language server.** Diagnostics come from the records only, never from the network:
   `update-available` (information) on the requirement string with the newest compatible
   release and the newest major; `tag-moved` (warning) on the dependency, or on
   `[dependencies]` for an indirect package. The existing update code action also reads the
   record, so it offers a release the mirror has not fetched yet. No code action crosses a
   major: completion lists every tag for that deliberate choice.
8. **CI templates** (docs/ci.md): a scheduled `ingot lock --locked --refresh` that opens or
   updates one issue on drift, and a scheduled `ingot outdated --format json` plus
   `ingot update` that opens one pull request per direct dependency. Both run on `schedule` and
   `workflow_dispatch` only, never on `pull_request`, use the default `GITHUB_TOKEN` with the
   minimum permissions, and pin every action by full commit SHA.
9. **Privacy.** Nothing leaves the machine beyond the git reads the user already makes to the
   hosts in `ingot.toml`. There is no Ingot service, no telemetry, no version check of Ingot
   itself, and no request a user did not cause. Records stay in `$INGOT_HOME`.

## Consequences

### Positive

- Updates and drift become visible without slowing any build: the warm path's added cost is an
  environment lookup and, on a terminal, one small file read (zero when a hint was shown in the
  last day). In CI and in every subprocess without a terminal it is the environment lookup only.
- `ingot outdated` is the explicit, parallel, read-only way to ask; the scheduled jobs make the
  ADR-0004 `--refresh` recommendation a ready-made workflow.
- Git-native dependencies get Dependabot-style pull requests without a hosted service.

### Negative

- Hints are only as fresh as the last host read on this machine; a project that only ever takes
  the fast path sees the "not checked for 14 days" hint until someone runs `ingot outdated`.
- Records accumulate one small file per repository URL ever read; `ingot store prune` does not
  remove them (they are tiny and cost nothing to keep).
- Pull requests opened with the default `GITHUB_TOKEN` do not trigger other workflows (GitHub's
  rule against recursive runs); docs/ci.md explains the options.

### Risks

- A noisy hint trains people to ignore it. Mitigation: one line, once a day per project, only on
  a terminal, never in CI, and a single opt-out variable.
- A record written from a different lock could suggest a moved tag that a teammate already
  accepted. Mitigation: the message names the read date and points to `ingot outdated`, which
  reads the host before anything is claimed as fact.
- Tag dates come from the mirror only, so new releases usually have none. Accepted: a date is
  not worth a download.
- A `rev` pin's reachability is not re-checked by `outdated` (ING-29 checks it when a command
  reads the commit online). Accepted for now; noted in docs/freshness.md.

## Alternatives Considered

- A background or every-build version check: rejected, it costs latency on the hot path and
  phones home on every build.
- Reading hosts lazily in the hint path with a short timeout: rejected, any network call in a
  warm command breaks the ADR-0011 no-op budget and offline work.
- Writing records from a separate `ls-remote` after every warm command: rejected for the same
  reason; records only come from reads that already happen.
- Hints on stdout or in the model: rejected, they would break machine-readable output.
- A hosted Ingot update service or bot: out of scope (issue #65), and it would see every
  project's dependency list.
- Failing `outdated` whenever updates exist: rejected as the default, since updates are
  information; `--exit-code` opts in.

## References

- Tracking: [ING-41](https://github.com/romulofebasi/ingot/issues/65)
- [ADR-0004](./0004-lockfile-as-integrity-record.md) (moved tags, the ING-27 and ING-40 amendments), [ADR-0011](./0011-performance-budgets-and-benchmarking.md) (budgets), [ADR-0006](./0006-ingot-model-integration-contract.md) (machine output)
- [Freshness](../freshness.md), [CI templates](../ci.md), [lockfile](../lockfile.md)
