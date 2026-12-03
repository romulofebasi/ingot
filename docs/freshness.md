# Freshness: updates and host drift

Ingot's warm commands read no git host ([the fast path](lockfile.md#the-fast-path),
[settled packages](lockfile.md#settled-packages)). That keeps builds fast and offline-safe,
and it means a build never notices on its own that a dependency released a new version, or
that a host moved or deleted a tag the lock pins. This page is how Ingot tells you anyway,
without a network call on the hot path ([ADR-0015](adr/0015-freshness-without-phoning-home.md)).

| Tool | When | Reads the hosts |
| :-- | :-- | :-- |
| [`ingot outdated`](#ingot-outdated) | You ask, or a scheduled job | Yes: one `git ls-remote` per repository, in parallel |
| [`ingot update`](#ingot-update) | You apply one update | Yes: the package's tags, then `ingot lock` |
| [The hint](#the-hint) | After `lock`, `fetch`, `vendor`, `tree`, `resolve` at a terminal | Never |
| [Language server](#language-server) | While editing `ingot.toml` | Never (completion still lists tags on request) |
| [Scheduled CI](ci.md) | Daily, on the default branch | Yes |

## `ingot outdated`

```console
$ ingot outdated
package                       locked              compatible  latest
example.com/acme/decimal      0.9.1 (2026-09-14)  -           -       indirect
github.com/acme/money-java    1.4.2 (2026-10-02)  1.5.0       2.0.0
github.com/acme/time-java     2.1.0 (2026-08-30)  -           -       tag v2.1.0 moved

error: tag v2.1.0 of github.com/acme/time-java moved: ingot.lock has commit 5be27d4f0c1a..., the host now has 9f8e7d6c5b4a.... If the new commit is legitimate, delete that [[package]] entry from ingot.lock and run `ingot lock`, so the change is visible in review.

`ingot why-not <path> <version>` explains what holds a package back, for example `ingot why-not github.com/acme/money-java 1.5.0`
3 packages checked in 0.4s: 1 compatible update, 1 new major version, 1 moved tag (direct dependencies; `ingot update <path>` applies one)
```

For every package of `ingot.lock`:

| Column | Meaning |
| :-- | :-- |
| `locked` | The locked version, with the tag's date when the mirror has it |
| `compatible` | The newest release above the locked version within its major. Pre-releases only when the locked version is a pre-release. |
| `latest` | The newest release of a higher major (a breaking change); for a `rev` pin, the newest release of any major |
| note | `indirect` for a package only other packages require; `tag vX moved`, `tag vX deleted`, `host not read` |

What it does and does not do:

- **Read-only.** It never writes `ingot.lock`, never creates or fetches into a mirror and
  never downloads a tree. Each repository is listed once with `git ls-remote`, in parallel
  within the `INGOT_JOBS` per-host limit; the listing is kept as the
  [freshness record](#the-freshness-record).
- **Drift.** A locked tag that names another commit on the host (`moved`) or no longer exists
  (`deleted`) is reported as an error, as `ingot lock --refresh` would fail on it. The build is
  still safe: every command keeps using the locked commit and checks it against the locked
  hash ([ADR-0004](adr/0004-lockfile-as-integrity-record.md)). This is the check the fast path
  and settled packages defer.
- **Dates** come from tags the mirror already holds; a release published after the mirror
  was written has none, because learning it would mean downloading it.
- **`rev` pins** have no tag to move. Their newest release is shown, but they are not counted
  as updates, and the reachability of the pinned commit
  ([minimal fetch](architecture.md#minimal-fetch)) is checked when a command reads that commit
  online, not by `outdated`.
- A host that cannot be read is reported on its row (`?`) and in the errors; the others are
  still reported.
- **Held back.** When a package has a newer release, the text names
  [`ingot why-not`](why.md#ingot-why-not), which says what keeps that release out of the
  build list: a requirement, a major boundary, or nothing at all (then `ingot update` would
  take it). An indirect package is named first.

### Exit codes

| Code | Meaning |
| :-- | :-- |
| 0 | The report is complete. Updates may exist; they are information. |
| 1 | A tag moved or was deleted, or a host could not be read. |
| 2 | Usage error. |
| 3 | Only with `--exit-code`: the report is complete and a direct dependency has a newer release (compatible or major). |

### JSON

`ingot outdated --format json` (or `--json`) prints `ingot.outdated/1`, described by
[`schemas/ingot.outdated-1.schema.json`](../schemas/ingot.outdated-1.schema.json). Fields are
only added within `/1`; ignore the ones you do not know.

```json
{
  "schema": "ingot.outdated/1",
  "checked": "2026-11-30T12:00:00Z",
  "packages": [
    {
      "path": "github.com/acme/money-java",
      "source": "https://github.com/acme/money-java.git",
      "direct": true,
      "requirement": "1.4.0",
      "locked": {"version": "1.4.2", "tag": "v1.4.2", "commit": "a91f3c0b...", "date": "2026-10-02T09:12:44Z"},
      "compatible": {"version": "1.5.0", "tag": "v1.5.0", "commit": "c3d2e1f0...", "date": null},
      "latest": {"version": "2.0.0", "tag": "v2.0.0", "commit": "0e1f2a3b...", "date": null},
      "drift": null,
      "error": null
    }
  ],
  "summary": {"packages": 1, "updates": 1, "compatible": 1, "major": 1, "moved": 0, "deleted": 0, "errors": 0}
}
```

`drift` is `null` or `{"kind": "moved" | "deleted", "tag", "locked", "host"}` (`host` is
`null` for a deleted tag). `summary.updates`, `compatible` and `major` count direct
dependencies only, without `rev` pins.

## `ingot update`

```console
$ ingot update github.com/acme/money-java
updated github.com/acme/money-java from 1.4.0 to 1.5.0 in ingot.toml
wrote ingot.lock
$ ingot update github.com/acme/money-java 2.0.0
updated github.com/acme/money-java from 1.5.0 to 2.0.0 in ingot.toml
wrote ingot.lock
```

- Without a version it moves to the newest compatible release the host has now. With one
  (`2.0.0` or `v2.0.0`) it moves to that release, in any major; it must be a tag of the host.
- Only the requirement string changes in `ingot.toml`: comments, order, quoting and the
  `version` or `tag` spelling stay as they were.
- It then runs `ingot lock`. If locking fails (a two-majors conflict, a broken manifest in
  the new release), `ingot.toml` is restored and nothing changes.
- An indirect package is refused with the packages that require it: update one of them, or
  add the package to `[dependencies]` to raise it deliberately. A `rev` pin is refused; choose
  its commit by hand.

## The freshness record

Every command that already reads a host's tags keeps what it saw in
`$INGOT_HOME/freshness/<sha256(url)[0:16]>`: the time of the read and every version tag with
its commit, including the prefixed tags of packages in subdirectories (`lib/v1.2.0`), so one
read serves every package of the repository and each package compares with its own tags
([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)). Ingot 0.6 and earlier ignore a record with
prefixed tags.
 That is `ingot lock` and `ingot resolve` whenever they go to the network, every
`--refresh`, `ingot outdated`, `ingot update`, and the language server's version completion.
No command reads a host to write a record. Writing is best effort; a record that cannot be
read counts as missing.

Records belong to the machine, not the checkout, and they are shared by every project that
uses the same repository URL. They are a few hundred bytes each and are not removed by
`ingot store prune`. Deleting `$INGOT_HOME/freshness` is always safe.

## The hint

After `ingot lock`, `fetch`, `vendor`, `tree` or `resolve`, Ingot may print one line on
stderr:

```console
$ ingot lock --locked
resolved 24 packages (24 git, 0 maven) in 0.1s from ingot.lock and the cache
ingot.lock is up to date
ingot: 1 locked tag moved on the host, 3 updates available, 1 new major version; run `ingot outdated`
```

It is computed from `ingot.toml`, `ingot.lock` and the freshness records, and it never
contacts a host. What it says, in this order:

- **Moved tags**: a locked tag that named another commit when its host was last read, by any
  command or project on this machine. A tag missing from a record is not reported: the lock
  may name a release published after that read. `ingot outdated` reads the host and says for
  sure.
- **Updates**: direct dependencies with a newer compatible release, and with a new major.
- Otherwise, **unchecked packages**: packages whose host was not read for 14 days (or never
  on this machine), so the moved-tag check above has nothing recent to go on.

It is printed only when all of these hold, checked cheapest first:

1. A terminal is attached (standard input and output). Builds, IDEs and bridges that run
   Ingot as a subprocess never see it.
2. No CI is detected: none of `CI`, `CONTINUOUS_INTEGRATION`, `BUILD_NUMBER`, `RUN_ID`,
   `GITHUB_ACTIONS`, `GITLAB_CI`, `BUILDKITE`, `CIRCLECI`, `TRAVIS`, `TF_BUILD`,
   `JENKINS_URL`, `TEAMCITY_VERSION`, `BITBUCKET_BUILD_NUMBER`, `CODEBUILD_BUILD_ID`, `DRONE`,
   `APPVEYOR`, `SEMAPHORE`, `WOODPECKER` is set (`false` and `0` do not count).
3. `INGOT_NO_UPDATE_HINTS` is not set (set it to `1` to turn hints off; `0` and `false` leave
   them on).
4. No hint was shown for this project in the last 24 hours
   (`$INGOT_HOME/freshness/hinted/`).
5. There is something to say.

Commands with machine-readable output never print it: `ingot model`, `ingot resolve --json`,
`ingot outdated --format json` and `ingot lsp`. `outdated` and `update` print the full story
instead.

The cost on a warm command is an environment lookup and, at a terminal, one small file read,
plus reading the lock, the manifest and one record per package on the one run a day that may
print. The [bench gate](benchmarks.md#pull-request-gate) runs without a terminal and guards the
`no-op` and `warm` scenarios.

## Language server

`ingot lsp` shows the records in the editor, never reading a host for it
([IDE integration](ide-integration.md#tier-3-ingot-lsp-and-the-intellij-plugin)):

| Code | Severity | Where | Says |
| :-- | :-- | :-- | :-- |
| `update-available` | Information | The requirement string | The newest compatible release and the newest major, compared with the locked version (or the requirement before the first lock), and the date of the host read |
| `tag-moved` | Warning | The dependency, or `[dependencies]` for an indirect package | The locked tag named another commit at the last host read; both commits, abbreviated |

The "Update to ..." code action reads the same record, so it can offer a release the mirror
has not fetched. It stays within the major; completion lists every tag when you want to
cross one. A completion listing refreshes the record, so the diagnostics catch up on the next
edit.

## Privacy

Nothing leaves your machine beyond the git reads you already make to the hosts in
`ingot.toml`, with your git credentials, exactly as `ingot lock` does. There is no Ingot
service, no telemetry, no usage ping and no check for new versions of Ingot itself. The
records and the hint stamp stay in `$INGOT_HOME`.

## In CI

Hints are off in CI. Use the scheduled workflows in [ci.md](ci.md) instead: one runs
`ingot lock --locked --refresh` and opens an issue on drift, the other opens one pull request
per update.
