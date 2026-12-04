# IntelliJ plugin

The IntelliJ plugin (`ingot-intellij`, ING-20) shows a project's Ingot graph in the IDE and
keeps `ingot.lock` in view. It is tier 3 of [IDE integration](ide-integration.md): projects
imported through the Gradle or Maven bridges, or opened after `ingot ide sync`, already build
and navigate without it.

| Feature | What it does | Network |
| :-- | :-- | :-- |
| Ingot tool window | The dependency graph: the root, its workspace members and what each requires, then every git package once. Each row has the version, the commit, git or Maven, and how it is required (`compile-only`, `runtime-only`, `optional`, `dev`). The details pane shows the tag, the full commit, the repository and the subdirectory; "Why This Version?" adds the requirement chain from `ingot why` | No, unless the cache lacks a locked commit (see [How it works](#how-it-works)) |
| Lock notifications | When `ingot.toml` or `ingot.lock` changes on disk (a save, a `git pull`, a lock from a terminal) and when the project opens: a warning when the lock is missing or no longer matches the manifest, with "Run ingot lock", and when a locked tag moved at the last host read | No |
| Check for Updates | Runs `ingot outdated` on request: newer compatible releases and new majors are marked in the tree, a moved or deleted tag is a warning | Yes, on request |
| Add Dependency from Git | Enter a package path (`github.com/acme/money-java`), list its version tags, pick one: the plugin adds `"path" = "version"` to `[dependencies]` of `ingot.toml` (undoable) and runs `ingot lock` | Yes, on request |
| Editing `ingot.toml` | In IDEs with the IntelliJ Platform LSP API, `ingot lsp` runs for `ingot.toml`: version completion from git tags, hover with the locked commit, lock diagnostics and quick fixes | Yes while you type a version: completion lists the tags with `git ls-remote`, as [`ingot lsp`](ide-integration.md#tier-3-ingot-lsp-and-the-intellij-plugin) does |

The actions are in Tools, Ingot, and on the tool window's toolbar.

## Requirements

- IntelliJ IDEA 2026.2 or 2026.3 (builds 262 and 263), the IDEs the Plugin Verifier checks.
  The plugin requires only the platform module, and the LSP editing support is optional: it
  loads in IDEs with the LSP module (`com.intellij.modules.lsp`), which IntelliJ IDEA has.
- The `ingot` command, installed as [Install](install.md) describes. The plugin does not
  bundle it.

## How it works

The plugin contains no resolver ([ADR-0006](adr/0006-ingot-model-integration-contract.md)).
Every answer comes from the `ingot` command, run as a process, and is read as data:

| Question | Command | Contract |
| :-- | :-- | :-- |
| The graph | `ingot model --no-fetch` | [`ingot.model/1`](model.md) |
| Why a version was selected | `ingot why <path> --json` | [`ingot.why/1`](why.md) |
| Newer releases and moved tags | `ingot outdated --format json` | [`ingot.outdated/1`](freshness.md) |
| Lock problems | `ingot lsp`: the diagnostics of `ingot.toml` (`lock-missing`, `lock-stale`, `lock-missing-entry`, `tag-moved`) | LSP |
| The tags of a repository | `ingot lsp`: completion inside a version string | LSP |
| Writing the lock | `ingot lock` | |

A refresh first asks `ingot lsp` for the lock problems, which needs no network. Only when the
lock matches the manifest does it run `ingot model --no-fetch`, which then answers from the
lock and the cache. A stale lock would make the CLI resolve, so the plugin shows "Run ingot
lock" instead of resolving behind your back. When the cache lacks a locked commit (a fresh
clone, a pruned store), `ingot model` still reads the host, as it does in a terminal; run
`ingot fetch` once to avoid it. Locking, Check for Updates and listing tags read the hosts
because you asked, and version completion in the editor reads them as you type, as `ingot lsp`
does in any editor.

## Finding and running `ingot`

The executable is, in order: the path in Settings, Tools, Ingot (used alone when set, so a
wrong path is reported instead of replaced), the first `ingot` on the `PATH` of your login
shell, `$INGOT_INSTALL_DIR`, `~/.local/bin` (where `scripts/install.sh` installs), then the
Homebrew prefixes (`/opt/homebrew/bin`, `/usr/local/bin`, `/home/linuxbrew/.linuxbrew/bin`).
On Windows the Homebrew prefixes are replaced by `%LOCALAPPDATA%\Programs\ingot` (where
`scripts/install.ps1` installs) and the Scoop shims (`%SCOOP%\shims`, or `~\scoop\shims`), and
only `ingot.exe` is accepted: a `.bat` or `.cmd` runs through `cmd.exe`, which would parse
the arguments as a command line.

- The command runs with a fixed argument list, without a shell, in the project directory, with
  the environment of your login shell (so `INGOT_HOME`, `INGOT_GIT` and git's credential
  helpers apply as in a terminal) and `INGOT_NO_UPDATE_HINTS=1`. The plugin passes no
  credentials and stores none.
- Every command runs off the UI thread, with a timeout (Settings, Tools, Ingot; 120 seconds by
  default) and a cancel button; cancelling or timing out destroys the process.
- Output is untrusted data: JSON is parsed with size and depth limits, a document with another
  `schema` is refused, and text shown in notifications is escaped.
- In a project you have not trusted (the IDE's trusted-project prompt), the plugin runs
  nothing: no CLI command and no language server.
- The plugin reads the root `ingot.toml` of the project directory. In a
  [workspace](manifest.md#workspace), open the workspace root.

## Building, testing and verifying

The plugin is a Gradle build of its own in `ingot-intellij/`, outside the root build, because
it downloads full IntelliJ IDEA distributions (about 1.5 GB each, 4 GB once extracted) to
compile, test and verify against. `./gradlew check` at the root never touches it.

```console
$ ./gradlew -p ingot-intellij check          # compile with -Werror and run the tests
$ ./gradlew -p ingot-intellij buildPlugin    # build/distributions/ingot-intellij-<version>.zip
$ ./gradlew -p ingot-intellij verifyPlugin   # the Plugin Verifier against both IDEs
$ ./gradlew -p ingot-intellij runIde         # an IDE with the plugin installed, for a manual check
```

- **Java target.** IntelliJ IDEA 2026.2 and 2026.3 run on JetBrains Runtime 25, and their
  platform classes are Java 25 class files, so the plugin is compiled for Java 25
  (`pluginJavaRelease` in `ingot-intellij/gradle.properties`), the same release as the rest of
  the repository. It does not depend on `ingot-core`: it talks to the CLI, so the IDE never
  loads a second resolver.
- **Supported IDEs.** `platformVersion` (the IDE compiled and tested against) is the oldest
  supported major, so an API newer than it fails the build. `pluginSinceBuild` and
  `pluginUntilBuild` (262 to 263.\*) bound the IDEs that install it, and `verifierVersions` lists
  the IDEs the Plugin Verifier checks: the latest release of each of the two newest majors.
  When a major ships, bump `verifierVersions` and `pluginUntilBuild`, and move
  `platformVersion` and `pluginSinceBuild` to the older of the two.
- **Verifier rules.** The build fails on compatibility problems, an invalid plugin, missing
  dependencies, and the use of internal, non-extendable, override-only or scheduled-for-removal
  API. Deprecated API is reported but does not fail the build.
- **Tests.** Light platform tests (`BasePlatformTestCase`) cover the `ingot.toml` edit of Add
  Dependency from Git, including undo. The process handling (arguments, failures, timeouts,
  cancellation, untrusted projects, the `ingot lsp` conversation) runs against a fake `ingot`
  script (`FakeIngot`) that answers from files, never the real CLI or the network. The JSON
  readers are tested against documents shaped as the CLI prints them.
- **CI.** The IntelliJ plugin workflow (`.github/workflows/intellij.yml`) runs the tests, builds
  the zip, runs the Plugin Verifier and uploads the zip as the `intellij-plugin` artifact on
  every pull request and push to `main` that touches `ingot-intellij/`. It is not a required
  check.

## Installing a build

Until the plugin is on the JetBrains Marketplace, install the zip from a build: Settings,
Plugins, the gear menu, Install Plugin from Disk, and pick
`ingot-intellij/build/distributions/ingot-intellij-<version>.zip` (or the zip of the
`intellij-plugin` artifact of a workflow run). Publication is tracked in
[RELEASING.md](../RELEASING.md#intellij-plugin).

## Limits

- One manifest per project: the `ingot.toml` in the project directory.
- The tool window reads the graph, it does not edit it beyond adding a dependency; change
  versions in `ingot.toml` (with completion from `ingot lsp`) or with `ingot update`.
- Listing tags needs a package path the host can answer for; a dependency with a custom `git`
  URL is added with its path and then needs the `git` key by hand.
- Add Dependency from Git edits a `[dependencies]` table of `"path" = ...` lines. A manifest
  that spells its dependencies as an inline table (`dependencies = { ... }`), dotted keys or
  `[dependencies.<path>]` tables is refused with a message, and the dependency is added by hand.
