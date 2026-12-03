# Why a version: `ingot why` and `ingot why-not`

Minimal version selection ([ADR-0003](adr/0003-minimal-version-selection.md)) selects, for
each package, the highest minimum that any manifest reached from the root states. So every
selected version has one requirement that names it exactly, and every other version is out
for a reason that fits in a line. These two commands print them.

| Command | Answers | Exit codes |
| :-- | :-- | :-- |
| `ingot why <path>` | Which requirement, from which package and manifest line, set the version, and the chain from the root to it | 0; 1 when nothing in the build list requires the package |
| `ingot why-not <path> <version>` | Why that version is not selected, and what would have to change | 0; 1 when nothing in the build list requires the package |

Both accept `--json` (the [schemas](#json) below) and `--refresh`. Usage errors exit with 2.

## Where the answer comes from

Without `--refresh` neither command contacts a git host. They resolve again from the
manifests and the local mirrors, keeping every requirement the resolver reads, so the
explanation is the resolver's own traversal and never a separate reimplementation. The
mirrors hold the tags each host had at the last fetch, so the build list explained is the one
`ingot lock` wrote unless a manifest changed since; then the text says so on stderr and the
JSON has `"lock": "stale"`. A project whose mirrors are missing (a fresh `INGOT_HOME`, or one
served only by a [vendored tree](vendor.md)) fails with a message that suggests `ingot fetch`
or `--refresh`. With `--refresh` the hosts answer, as for `ingot resolve`. Nothing is written,
except that `--refresh` keeps the tag listing it reads as the
[freshness record](freshness.md#the-freshness-record).

## `ingot why`

```console
$ ingot why example.com/acme/decimal
example.com/acme/decimal 0.9.1 (2e2aaed)
selected by MVS: the highest version any requirement names

root
└── example.com/acme/money 1.4.0  ingot.toml:5
    └── example.com/acme/decimal 0.9.1  example.com/acme/money@706c432f1158/ingot.toml:5  <- decisive

also required, met by 0.9.1:
  0.9.0 by the root  ingot.toml:6
```

The tree is the chain from the root (or a workspace member) to the decisive requirement.
Each line is the package and the version the line above requires, with the manifest and line
that state it: a path relative to the project for the root and members, and
`path@commit/ingot.toml` for a package, so `git show` finds it in the mirror.

- **The decisive requirement** names the selected version. When several do, the first in
  traversal order is shown (breadth first, so it also has the shortest chain); the others
  are listed with the rest.
- **The other requirements** on the package follow, each with who states it and where. They
  ask for the selected version or less.
- **A superseded version** still counts: MVS reads the manifest of every version it reaches,
  also one a higher version of the same package replaced. When the decisive requirement comes
  from such a version, its line says `(superseded)`; that is why removing it from the newer
  release did not lower the package.
- **Kinds** are shown when they are not `compile`: `[runtime-only]`, `[compile-only]`,
  `[optional]`, and `[dev]` for the root's `[dev-dependencies]`. Every kind takes part in
  selection ([ADR-0017](adr/0017-dependency-kinds.md)).
- **A root `rev` pin** fixes the package to a commit and overrides every other requirement on
  it: the pin is marked `<- pin` and the others are listed as overridden. A package required
  by the pinned commit's manifest chains through the pin.
- **`provides`.** For a package that provides Maven coordinates, the `maven:` requirements it
  replaces are listed. `ingot why maven:group:artifact` says which package replaces the
  coordinate and why that package is at its version; for a coordinate no package provides, it
  lists the requirements Gradle or Maven receive.
- **Workspace members** are built from the workspace and never selected from git
  ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)). A member's requirements on
  packages from git are shown as `member <path>` with the member's manifest and line;
  `ingot why <member>` says it is a member and lists the members that require it.
- **Annotation processors** are not part of the build list
  ([ADR-0020](adr/0020-annotation-processors.md)): `ingot why maven:group:artifact` of a
  processor says so.

## `ingot why-not`

```console
$ ingot why-not example.com/acme/decimal 1.0.0 --refresh
example.com/acme/decimal 1.0.0 is not selected; 0.9.1 is
major: MVS never crosses a major version, and every requirement on example.com/acme/decimal names major 0:
  0.9.1 by example.com/acme/money 1.4.0  example.com/acme/money@290dc99c5670/ingot.toml:5  <- decisive
  0.9.0 by the root  ingot.toml:6
To select 1.0.0, each of them must move to major 1 (a new major is a new API): `ingot update example.com/acme/decimal 1.0.0` for the root's, a release that requires major 1 for each package's.
tag v1.0.0: present on the host (read now)
```

The version is classified in this order; the first that applies is the reason:

| Reason | When | What would change it |
| :-- | :-- | :-- |
| `member` | The package is a workspace member | Nothing: members are built from the workspace |
| `pinned` | The root pins the package by `rev` | Replace `rev` with `version` |
| `selected` | It is the selected version | `ingot why` shows the chain |
| `below` | A requirement asks for more; all such requirements are listed, the decisive one first | Each of them would have to ask for less; MVS never goes down |
| `major` | It is of another major than the selected one; every requirement is listed, since each names that major | Each requirement moves to the new major: `ingot update` for the root's, a release of each requiring package for theirs |
| `prerelease` | A pre-release above the selection that nothing names | A manifest that requires it exactly |
| `no-tag` | The tag listing at hand has no tag for it | Publish the tag; `--refresh` checks the host now |
| `above` | Nothing requires it | `ingot update <path> <version>` for a direct dependency; for an indirect one, a newer release of the package that requires it, or a requirement of your own |

`absent` (nothing in the build list requires the package) exits with 1.

**The tag.** Offline, whether the tag exists comes from what is already on this machine: the
[freshness record](freshness.md#the-freshness-record) of the last host read, then the tags of
the local mirror as last fetched. Each is a snapshot, so a tag published since is reported
absent with the date of the record, and the text suggests `--refresh`. With neither, the state
is `unknown`. With `--refresh`, the host's tags are read now.

## JSON

`--json` prints `ingot.why/1`
([schema](../schemas/ingot.why-1.schema.json)) or `ingot.why-not/1`
([schema](../schemas/ingot.why-not-1.schema.json)). Fields are only added within `/1`. Both
use one shape for a requirement:

| Field | Meaning |
| :-- | :-- |
| `by` | `root`, `member` or `package` |
| `package`, `version` | The requiring package or member and its version (`rev` for a root pin); `null` for the root, and the version is `null` for members |
| `selected` | The requiring version is in the build list; `false` when it was superseded |
| `file`, `line` | The manifest and the line of the requirement's key |
| `requires`, `requirement` | The package (or `maven:group:artifact`) and the requirement as written (`1.4.0`, `rev <commit>`) |
| `kind` | `compile`, `compile-only`, `runtime-only`, `optional` or `dev` |
| `effect` | `decisive`, `satisfied`, `pin`, `overridden`, `replaced` or `passed-through` |

`ingot.why/1` has `path`, `status` (`selected`, `pinned`, `member`, `provided`, `maven`,
`processor`, `absent`), `version`, `commit`, `lock` (`current`, `stale`, `absent`),
`decisive`, `chain` (root first, `decisive` last), `others`, `replaces` and `providedBy`.
`ingot.why-not/1` has `path`, `version`, `selected`, `reason`, `blocking`, `direct` (the root
or a member requires the package), `tag` (`name`, `state`, `source`, `read`) and `lock`.

## In the editor and in `ingot outdated`

The [language server](ide-integration.md#tier-3-ingot-lsp-and-the-intellij-plugin) hover on a
dependency adds the decisive requirement in one line ("Selected by") and the two commands,
explained from the saved manifests and the mirrors without reading a host.
[`ingot outdated`](freshness.md#ingot-outdated) names `ingot why-not` for a package with a
newer release.
