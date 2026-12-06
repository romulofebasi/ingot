# Commands

Every `ingot` command, grouped by what you are doing. `ingot --help` and
`ingot <command> --help` print the same list and each command's options.

The CLI is optional for Gradle and Maven builds, which lock during the build; it is required
for the standalone commands ([do I need the CLI?](install.md#do-i-need-the-ingot-cli)).

Two options apply across the board: `--locked` fails instead of changing `ingot.lock` (use it
in CI), and `--json` prints machine output for tools.

## Declare and lock

| Command | What it does |
| :-- | :-- |
| `ingot init` | Detect Gradle (Kotlin or Groovy DSL), Maven or a standalone project from its files, and print the setup as a unified diff: `ingot.toml` (a workspace for a multi-project build), the settings plugin or `.mvn/extensions.xml`, `.gitignore` entries. `--yes` applies it; `--mode gradle\|maven\|standalone`, `--single` (no workspace), `--force` (edit files with uncommitted changes), `--no-plugin-repository`. A build file it cannot edit safely gets the snippet to add by hand and exit code 1. Ends with the offline `ingot doctor` ([first use](first-use.md)) |
| `ingot doctor` | Check git, the JDK and the build tool for the project, `INGOT_HOME`, the lock against the manifest and the tools of the trust policy, with a fix for each problem; read-only and offline, `--online` asks each git host once, `--json` for tools ([check the setup](install.md#check-the-setup)) |
| `ingot resolve` | Print the build list without writing anything |
| `ingot lock` | Resolve and write `ingot.lock`; with a [trust policy](trust.md), each tag's signature is verified and its signer recorded. `--refresh --accept-signer <path>=<signer>` accepts a changed signer ([signer changes](trust.md#signer-changes)) |
| `ingot fetch` | Download and verify the sources of every locked package; `--export <dir>` writes them as a bundle, `--import <dir>` checks a bundle against `ingot.lock` and uses it ([bundles](bundle.md)) |
| `ingot vendor` | Copy the locked sources into `vendor/ingot` with a provenance record; `--verify` checks them offline ([vendoring](vendor.md)) |

## Inspect and explain

| Command | What it does |
| :-- | :-- |
| `ingot tree` | Show the dependency graph with resolved versions and commits |
| `ingot why <path>` | Show the requirement chain, with each manifest and line, that selected a package's version; offline, `--json` for tools ([why](why.md)) |
| `ingot why-not <path> <version>` | Explain why a version is not selected: the requirement, the major boundary, a pre-release or a missing tag ([why](why.md)) |
| `ingot model` | Emit [`ingot.model/1`](model.md) JSON for bridges and tools |

## Stay current

| Command | What it does |
| :-- | :-- |
| `ingot outdated` | Compare every locked package with its host: newer compatible and major releases, and moved or deleted tags. Read-only; `--format json` for tools ([freshness](freshness.md)) |
| `ingot update <path> [<version>]` | Raise one direct dependency (default: its newest compatible release) and write `ingot.lock` |

## Account for what you ship

| Command | What it does |
| :-- | :-- |
| `ingot sbom` | Print a CycloneDX 1.6 (default) or SPDX 2.3 SBOM of `ingot.lock`; `--format spdx`, `--output <file>` ([SBOM and licenses](sbom.md)) |
| `ingot licenses` | List the license of every locked package, unknown ones flagged; `--policy <file>` fails CI on a violation, `--json` for tools |

## Release

| Command | What it does |
| :-- | :-- |
| `ingot init --library` | The `init` diff plus a library publishing kit: manifest checks, the tags `ingot release` reads, `.github/workflows/ingot-release.yml` (the API diff gate on pull requests, a signed release on demand) and `ingot-ci.yml` (`--locked`) when `origin` is on GitHub, `TRUST.md` for consumers and the `ingot: package` badge. `--package <path>` when there is no `origin`, `--release-key <file>.pub`; never pushes or tags ([publishing a library](release.md#publishing-a-library)) |
| `ingot release [major\|minor\|patch]` | Compare the API of `HEAD` with the last release tag, refuse a version that does not match it, and create the tag with `--yes`; never pushes. `--sign --package <path>` names the package in the signed tag message for [bound trust rules](trust.md#binding-a-signature-to-the-package); `--prebuilt <dir>` also builds a jar the signed tag vouches for ([releases](release.md), [prebuilt binaries](prebuilt.md)) |
| `ingot api-diff <from> <to>` | List the API changes between two versions (tags, versions, commits or jars), each classified major or minor; `--json` for tools |

## Build without Gradle or Maven

The [standalone mode](standalone.md). These commands compile, so the native binary hands
them to a JDK 25 ([native image](native-image.md)).

| Command | What it does |
| :-- | :-- |
| `ingot build` | Compile the package and workspace members with javac into `build/libs`, against the locked git packages and Maven artifacts; skipped when nothing changed |
| `ingot test` | Build, then run the tests with the JUnit Platform console launcher; `--tests <pattern>`, `--tag <expr>` |
| `ingot run [-- <args>]` | Build, then run `[package] main` with the runtime class path |
| `ingot package` | Build, then write `build/dist/<name>.jar` with its `lib/`, or one runnable jar with `--fat` |

## Editors

| Command | What it does |
| :-- | :-- |
| `ingot lsp` | Serve the `ingot.toml` language server on stdin and stdout, for editors |
| `ingot ide sync` | Write Eclipse (jdt.ls) and IntelliJ project files from the model, for projects without Gradle or Maven |

More in [IDE integration](ide-integration.md).

## Store and caches

| Command | What it does |
| :-- | :-- |
| `ingot store status` | Show the content-addressed store, the cached source trees and the registered projects |
| `ingot store prune` | Remove cached trees and store entries that no lock on this machine references |
| `ingot store export` / `import <dir>` | Carry locked sources and compiled packages between machines, checked against `ingot.lock` ([cache directories](cache.md)) |

## Behavior worth knowing

- **No network when the lock answers.** `lock`, `fetch` and `model` answer from `ingot.lock` and
  the cache, and a manifest change re-reads only the packages it touches; `--refresh` asks every
  host, as a scheduled CI job should ([fast path](lockfile.md#the-fast-path),
  [settled packages](lockfile.md#settled-packages)).
- **Verify once.** Each source tree is hashed once and recorded; `--verify` hashes every tree
  again ([verify once](lockfile.md#verify-once)).
- **Parallel.** At most 8 git operations per host at once; `INGOT_JOBS` changes the limit, never
  the result ([parallel resolution](architecture.md#parallel-resolution)).
- **One copy per file.** Sources live once in `$INGOT_HOME/store`, cloned into trees on APFS and
  hard-linked on Linux; `INGOT_STORE_LINK` overrides it ([the store](store.md)).
- **Update hints without phoning home.** At a terminal, never in CI, at most one line a day about
  newer releases or a moved tag, from what online commands already read;
  `INGOT_NO_UPDATE_HINTS=1` turns it off ([freshness](freshness.md), [CI templates](ci.md)).

## Environment variables

| Variable | Effect |
| :-- | :-- |
| `INGOT_HOME` | Cache and store root (default `~/.ingot`) |
| `INGOT_JOBS` | Git operations per host at once (default 8; 1 is sequential) |
| `INGOT_STORE_LINK` | How source files are placed from the store: `auto` (default), `clone`, `hardlink` or `copy` ([the store](store.md)) |
| `INGOT_MAVEN_REPO` | Local Maven repository `ide sync` and `licenses` read (default `~/.m2/repository`) |
| `INGOT_NO_UPDATE_HINTS` | `1` turns the daily update hint off; it is already off in CI and without a terminal |
| `INGOT_GIT` | The git executable to run ([security](security.md#the-git-binary)) |
