# ADR 0033: A localised, guided CLI

## Status

Accepted (2026-12-06, by the maintainer, after the adversarial review)

## Date

2026-12-05

## Context

The `ingot` command grew one command at a time, and its user interface shows it:

- **Help is one block.** `Main.HELP` is a single text of about 120 lines. `ingot --help`,
  `ingot help` and `ingot <command> --help` all print it, and `-h` anywhere before `--` does too.
  Options are listed once for every command, with the commands they apply to in parentheses.
  There are no examples, and the only link is the README.
- **Errors give no next step.** An unknown command prints `ingot: unknown command "lokc"` and
  `Run ingot --help for usage.` (exit 2). There is no suggestion, and no way to search for an error
  other than pasting its text, which names the user's paths and packages.
- **Consuming is guided, publishing is not.** [ADR-0029](0029-guided-adoption.md) gave existing
  projects `ingot init` (detection, a diff, `--yes`) and `ingot doctor`, and `init` already
  writes a manifest in an empty directory. A library author who wants to ship through git still
  assembles the rest by hand from four guides: `vX.Y.Z` tags and `ingot release --sign`
  ([releases](../release.md)), a trust policy consumers can copy ([trust](../trust.md)), the
  `ingot: package` badge ([brand](../brand.md)) and CI that runs with `--locked` ([CI](../ci.md)).
- **There is no machine-level setting.** `INGOT_HOME` is a cache (CI jobs point it at a cache
  directory, `store prune` cleans it). Behaviour is set per project in `ingot.toml` or per shell
  with `INGOT_*` variables ([commands](../commands.md#environment-variables)).
- **Everything is English**, written as concatenated strings:
  - 373 `new IngotException(...)` sites: 246 in `ingot-core`, 59 in `ingot-build`, 35 in
    `ingot-cli`, 30 in `ingot-maven-resolver`, 3 elsewhere; plus 135 `TomlException` sites and
    one each of `CompileException` and `MajorConflictException`. (The IntelliJ plugin has its
    own, unrelated `IngotException`, which this decision does not touch.)
  - 82 sites in the core put another exception's `getMessage()` inside their own message.
  - About 230 print or usage sites in `ingot-cli` and 90 in `ingot-build`.
  - The CLI prints exceptions as `error: <message>` on stderr; `ingot outdated` also prints
    `error: <problem>` lines on stdout for moved and deleted tags (`OutdatedReport.java`). The
    Gradle plugin and the Maven extension print `ingot: <message>`.

The audience this ADR is written for reads Portuguese, Chinese and Japanese first. The JDK itself
localises `javac` and `java` into Japanese and Simplified Chinese, so JVM users in those markets
expect it; Gradle and Maven do not.

### What Synapse does

Synapse (`syn`, Rust) is the reference for the experience asked for:

- Messages live in Fluent files, `i18n/en/synapse.ftl` and `i18n/pt-BR/synapse.ftl`, embedded
  in the binary. Keys are stable across releases; every key exists in `en`.
- Precedence is `--lang` > `SYNAPSE_LANG` > system locale > `en`. Unknown locales fall back to `en`
  silently. Unicode isolation marks are turned off for the terminal.
- Errors carry a message key and named arguments (`Error::fluent_key`, `fluent_args`); the output
  layer renders them. Exit codes follow a small documented table.
- `syn setup` is guided once per machine (locale, output format, a self-profile). `syn init` runs
  it inline on a fresh interactive machine. CI, pipes, `--no-input` and `SYNAPSE_AGENT` fall back
  to defaults and never wait on a prompt.
- Tests pin `SYNAPSE_LANG=en`. Nothing checks that `pt-BR` has the same keys and arguments as
  `en` (today they match by care), and errors print no code to search for.

Ingot takes the shape (keys and named arguments, a fixed precedence, a guided setup that never
blocks automation) and adds what Synapse lacks: a completeness check, a pseudo-locale, and stable
error codes.

### Constraints specific to Ingot

- **The core depends on the JDK only** ([ADR-0005](0005-jdk-only-core-and-system-git.md)), and
  the native CLI carries no third-party runtime library ([native image](../native-image.md)).
  Resources it reads must be listed in its reachability metadata, which is recorded by the
  tracing agent over the smoke tour.
- **The core is embedded by the bridges**, which run on the build's JVM. ADR-0031
  ([#182](https://github.com/romulofebasi/ingot/pull/182)) proposes compiling the core with
  `--release 21` for them, so anything added to the core must use the Java 21 API only.
- **Machine output is a contract.** `ingot.model/1`, `--json` reports (`ingot.doctor/1`,
  `ingot.why/1`, `ingot.outdated/1`, `ingot.licenses/1`, `ingot.api-diff/1`), SBOMs, `ingot.lock`,
  `vendor/ingot` provenance and the schemas are read by the bridges, the IntelliJ plugin and CI.
  The IntelliJ plugin runs `model --no-fetch`, `why --json`, `outdated --format json` and `lock`,
  and shows the last line of stderr when a command fails (`IngotCli.Result.error`).
- **The language server** turns core exceptions into diagnostics (`Diagnostics.java`) with
  stable `code`s (`lock-stale`, `two-majors`, ...) that code actions depend on.
- **The Windows console** writes in its code page (`Main.outputCharset`, ING-66); a code page
  without CJK characters cannot show Chinese or Japanese.
- **Tests run in-process** through `Main(out, err, env, cwd, ...)`, and many assert English text,
  as does `scripts/native-smoke.sh`.

## Decision

### 1. Help from one command table

1. **A declarative command table in `ingot-cli`.** Each command is a record: name, group (the
   sections of [commands](../commands.md)), a one-line summary, a synopsis, its options (name,
   value, a description, whether it repeats), two or three examples, and the documentation pages
   it links to. The table replaces `Main.HELP` and the per-command `allow(...)` lists: a command's
   options are validated against its entry, so help and parsing cannot drift.
   `ingot-build`'s commands (`build`, `test`, `run`, `package`, `release`, `api-diff`) get entries
   in the same table; the native CLI shows their help without starting a JVM.
2. **Three ways in, one output.**
   - `ingot help` and `ingot` alone print the overview: commands grouped as in the docs, the
     global options, and how to get more.
   - `ingot help <command>` and `ingot <command> --help` (or `-h`) print the command page:
     synopsis, description, options, examples, exit codes when the command has its own (3 for
     `outdated --exit-code` and `licenses --policy`), and links. Subcommands work the same:
     `ingot help store import`, `ingot store import --help`.
   - `--help` after `--` belongs to the program (`ingot run -- --help`), as today.
3. **Topics.** `ingot help topics` lists short pages for concepts that span commands: `lock`,
   `trust`, `prebuilt`, `workspace`, `modes`, `cache`, `environment`, `exit-codes`, `errors`. Each
   is a screen at most, ending with the link to the full guide. Topics are not a second manual:
   the guides stay the reference.
4. **Did you mean.** An unknown command, subcommand, option or topic is a usage error (exit 2)
   that suggests the closest known names: Damerau-Levenshtein distance at most 2 and at most a
   third of the length, plus prefix matches (`ingot loc` suggests `lock`). Up to three
   suggestions, never applied automatically: no `help.autocorrect`, because `release --yes` and
   `init --yes` write. Options are matched against the command's own options first, then against
   the global ones, and an option that belongs to another command says which
   (`--fat is an option of ingot package`).
5. **Exit codes stay as they are, documented in one place.** 0 success; 1 a failure the user can
   act on; 2 a usage error, including `ingot` with no arguments (it prints the overview); 3 a
   check that completed and found something (`outdated --exit-code`, `licenses --policy`).
   `ingot help`, `ingot help <command>` and `--help` exit 0. `ingot help exit-codes` prints the
   table. The JVM hand-off returns the child's code unchanged.
6. **Width.** Help wraps at `COLUMNS` when set, else 80, with `java.text.BreakIterator` for the
   locale, so Chinese and Japanese text can break between characters and not only at spaces.
7. **Generated from the same table, never committed:**
   - a man page, `ingot.1` (en-US), shipped in the release archive, Homebrew and Scoop;
   - a Markdown reference;
   - shell completions for bash, zsh, fish and PowerShell (`ingot completions <shell>` prints
     one), completing commands, subcommands, options and help topics. Package paths and versions
     are not completed: that would need the lock or the network at every key press.

   Because none of them is committed, no test compares generated text with a file; tests run the
   completion scripts' generator and check the names it emits against the table.

### 2. Accessibility rules for every human output

- **No meaning carried by colour or by a symbol alone.** Ingot prints no colour today. If colour
  is added, it is decoration on top of words: `doctor` keeps `ok`, `warn` and `fail`
  (`Check.Status.word`), `outdated` keeps its words. `NO_COLOR` set to anything non-empty turns
  colour off, as do a pipe and `TERM=dumb`.
- **Screen readers.** Prompts (`setup`) are line based: a question, the choices as a
  numbered list, and an answer typed and confirmed with Enter. No cursor-driven menus, no
  spinners or redrawn lines; progress, if any, is a new line. The tree drawing characters are
  layout; every fact they show is also in words or in `--json`.

### 3. Onboarding: `ingot setup`, a first-run hint and a library publishing kit

#### `ingot setup`

1. **Once per machine, optional, re-runnable.** It writes a small TOML file:
   - `INGOT_CONFIG`, when set, overrides everything;
   - Linux and macOS: `$XDG_CONFIG_HOME/ingot/config.toml`, else `~/.config/ingot/config.toml`;
   - Windows: `%APPDATA%\ingot\config.toml`.

   Not in `INGOT_HOME`, which is a cache. The core's TOML reader parses it; an unknown key is a
   warning, not a failure, because several Ingot versions may share one file.
2. **What it asks, and nothing more.**
   - **Language**: the shipped locales, with the system locale preselected.
   - **Update hints**: on or off (today only `INGOT_NO_UPDATE_HINTS=1` turns them off).
   - It then runs the machine half of the offline `ingot doctor` (git, JDK, build tools,
     `INGOT_HOME`) so the person learns what is missing before a first build fails.
3. **What it deliberately does not ask.**
   - **No default output format.** Synapse lets the user default to JSON. In Ingot that would make
     the same command print different bytes on two machines, under scripts and the IntelliJ
     plugin. Machine output is chosen per invocation with `--json` or `--format`.
   - **No default trust mode.** Trust is a project decision in the root `ingot.toml`, reviewed and
     committed ([ADR-0022](0022-signed-tags-and-trust-policy.md)). A machine default would make two
     machines lock the same manifest differently.
   - **No credentials, hosts or proxies.** Git's own configuration owns them (ADR-0005).
4. **Never blocks automation.** Prompts appear only when stdin and stdout are a terminal, no CI
   is detected (below), and neither `--no-input` nor `INGOT_NO_INPUT=1` is given. Otherwise
   `ingot setup` takes its answers from flags (`ingot setup --lang pt-BR --update-hints off`) and,
   with none, writes nothing, says so, and exits 0.
5. **`ingot setup --show`** prints each setting, its value and why, without prompting and without
   writing: `language  en-US (CI detected: GITHUB_ACTIONS)`, `language  pt-BR (INGOT_LANG)`,
   `language  ja-JP (system locale ja_JP.UTF-8)`, `config  ~/.config/ingot/config.toml (not
   found)`. It is the first thing to paste into a support question.
6. **`ingot init` does not run `ingot setup` inline.** Synapse does, because its setup captures an
   identity that `syn init` seeds. Ingot's setup holds only preferences, and the system locale is
   already a good default, so an extra prompt before the diff a person came for is a cost
   without a benefit.

#### The first-run hint

The hint tells a person which language Ingot chose and that `ingot setup` changes it. It is
printed only when all of these hold:

- the command **succeeded**, and the hint goes to stderr after its output, the way update hints
  work ([freshness](../freshness.md)). It is never printed by a failing command, so it can never
  be the last stderr line that the IntelliJ plugin shows as the error;
- no config file exists, a person is at a terminal, no CI is detected, and the command printed no
  machine output (`--json`, `model`, `sbom`, `lsp`);
- the choice is worth mentioning: the resolved locale is not en-US, or the system locale is a
  non-English one that Ingot does not ship (a German system gets English and is told why);
- it has not been shown before for this `INGOT_HOME`, recorded next to the update-hint state.

An English-speaking user on an English system never sees it.

#### A library publishing kit: `ingot init --library`

There is no generic `ingot new`. New projects are created with Spring Initializr, `gradle init`,
Maven archetypes and IDE wizards, which Ingot would duplicate poorly, and `ingot init` already
covers existing projects and writes a manifest in an empty directory. What only Ingot can offer
is the path from a library to a release that consumers can verify.

1. **`ingot init --library`** runs the usual detection and diff of ADR-0029, then adds what a
   library author needs to ship through git. Like `init`, it is a dry run that prints a unified
   diff and a summary; `--yes` applies; it is idempotent and never edits a file it cannot parse.
   - **The package path** comes from `--package <path>` or the `origin` remote, as `init` does
     for workspaces; without either it stops and asks for `--package`, because every other piece
     names the path.
   - **Semver tags.** It lists the existing tags that `ingot release` would read (`vX.Y.Z`, or
     `<subdir>/vX.Y.Z` for a package in a subdirectory) and the ones it would ignore, and prints
     the command for the first release (`ingot release --yes --sign`, which makes `v0.1.0`).
   - **A release workflow template**, written to `.github/workflows/ingot-release.yml` when
     `origin` is on GitHub (on another host the steps are printed instead). On pull requests it
     runs `ingot release` as a dry run, the API diff gate: the required level is shown, and a
     change that needs a major release is visible before merge. A manual dispatch with a level
     runs `ingot release <level> --yes --sign` and pushes the tag, but only when the repository
     has a dedicated SSH release key in the secret `INGOT_RELEASE_KEY` (the `release-bot` pattern
     of [trust](../trust.md#binding-a-signature-to-the-package)); without it the job prints the
     command to run on the maintainer's machine, which stays the recommended path. gitsign is
     not used: Ingot reports gitsign tags as `UNSUPPORTED`, which `require` mode refuses
     ([trust](../trust.md#sigstore-and-gitsign)).
   - **A trust snippet for consumers.** From the signing key git is configured with
     (`gpg.format`, `user.signingkey`), or the release key's public half when one is given: the
     public SSH key line, or the OpenPGP fingerprint and an exported key file, as
     `[trust-signers]` and a `[trust-packages]` rule for the package path with
     `bind = "message"`. It is written to a `TRUST.md` section consumers copy, never into the
     author's own `[trust]`. Without a signing key it prints how to create one.
   - **The `ingot: package` badge** ([brand](../brand.md)), as a Markdown line added to the top of
     `README.md` when the file has a recognisable first heading, else printed.
   - **A CI job with `--locked`**: `.github/workflows/ingot-ci.yml` running `ingot lock --locked`
     and the build's test command (`ingot test`, `./gradlew check` or `mvn verify`), on the
     same GitHub condition as the release workflow.
2. **Nothing is pushed, tagged or published** by `init --library`. It writes files; the first
   tag is the author's explicit `ingot release`.
3. **Templates are code in `ingot-cli`**, versioned with Ingot, and pin the Ingot version that
   wrote them, as `init` pins the plugin version.
4. **Recommendation, not part of this decision's code:** mark
   [`romulofebasi/ingot-touchstone`](https://github.com/romulofebasi/ingot-touchstone) as a GitHub
   template repository, so "Use this template" gives a working library with the kit already
   applied. It is a repository setting for Rômulo to approve.

### 4. Errors: stable codes

#### The registry

1. **One core `enum ErrorCode`.** Its constants are the codes: `E0102`, `W0301`. A duplicate does
   not compile. Each constant has its area and a one-line English meaning used in
   `docs/errors.md`. Printed, a code is `ING-` plus the constant: `ING-E0102`. Areas: `00xx`
   usage, `01xx` manifest and TOML, `02xx` lock, `03xx` resolution, `04xx` git and sources, `05xx`
   trust, `06xx` store and cache, `07xx` build, `08xx` release and API, `09xx` adoption, doctor and
   setup, `10xx` Maven artifacts. `E` codes are errors, `W` codes warnings.
2. **One code per meaning, not per throw site.** "The manifest has a syntax error" is one code
   whichever of the TOML parser's sites detects it; the text still names the line and the problem.
   373 sites map to roughly 120 to 150 codes.
3. **Codes are never reused.** A code that no longer applies stays in the enum, annotated
   `@Deprecated`, and stays in `docs/errors.md` marked retired with the version that retired it,
   so an old log line still leads somewhere.
4. **`docs/errors.md`** lists every code: the meaning, typical causes and the fix. `ingot help
   ING-E0102` (and `ingot help E0102`) prints that entry. A test renders `ingot help` for every
   enum constant and requires an entry, so a new code cannot ship undocumented.

#### Exceptions carry a code, `getMessage()` stays English

1. **`IngotException(ErrorCode code, String english)` is the only constructor** (with a cause
   variant). `TomlException`, `CompileException` and `MajorConflictException` take a code the
   same way. `e.code()` returns it.
2. **`getMessage()` is the English text, without the code.** The language server, logs, tests and
   any caller that composes messages keep working unchanged.
3. **The prefix is added where the message is printed**, through `e.code()`:
   - the CLI: `error: [ING-E0102] <text>` on stderr, and `warning: [ING-W0301] <text>`;
   - `ingot outdated`'s report lines on stdout get the same form (`error: [ING-E0204] tag v1.4.0 of
     ... was deleted on its host ...`), through the same renderer; they stay on stdout, where the
     drift workflow template captures them;
   - the Gradle plugin and the Maven extension: `ingot: [ING-E0102] <English text>`.

   The English `error:`, `warning:` and `ingot:` prefixes stay so scripts that look for them keep
   working. The bracketed code is the same in every language, so a Japanese and a Portuguese
   user find the same page.
4. **Wrapped causes: the outermost code wins.** When an exception wraps another (the 82 core sites
   that embed `getMessage()` today), only the outer code is printed. The inner text is passed as a
   named argument, `{cause}`, and shown verbatim and untranslated: it is often a JDK or git
   message Ingot cannot translate, and translating only part of a chain would mix languages
   inside one sentence anyway.

### 5. Localisation

#### What is localised and what never is

| Localised | Never localised |
| :-- | :-- |
| Help, topics, prompts, `setup` dialogue | `ingot.model/1` and every `--json` or `--format json` report |
| Human reports: `tree`, `why`, `outdated`, `licenses`, `doctor`, `store status`, `init` summaries | SBOMs, `ingot.lock`, `vendor/ingot` provenance, files and templates `init` writes |
| Error, warning and note text | The `error:`, `warning:`, `note:` and `ingot:` prefixes and the error code |
| Number grouping and byte sizes in human text | Versions, commits, hashes, paths, package names, dates (ISO 8601 everywhere) |
| | Wrapped cause text (`{cause}`), git's and the JDK's messages |
| | JSON field values such as `ingot.doctor/1` `summary` and `fix` (English, with stable `id`s) |
| | Unified diffs printed by `init` |
| | The Gradle plugin and Maven extension output (build logs), for now |
| | The language server's diagnostics and the IntelliJ plugin's UI, for now |

A test runs every command that has machine output under each shipped locale and under the
pseudo-locale, and requires the bytes on stdout to be identical to en-US. The IntelliJ plugin
only parses JSON; the last stderr line it displays may be localised, which is what the user wants.

#### Message files and the formatter

1. **UTF-8 `.properties` files, one per locale and module**:
   `br/com/febasi/ingot/<module>/messages/messages_<tag>.properties`, with `en-US` as the source.
   `.properties` is what translation tools (Weblate, Crowdin, the IntelliJ resource bundle editor)
   read. Why not JSON: `.properties` is read by the JDK itself (`Properties.load`), needs no
   parser of Ingot's to maintain for it, gives one key per line so diffs and reviews are line
   based, allows translator comments (JSON has none), and is already how Ingot ships resources
   (`version.properties`). The core does have a JSON reader, so this is not a dependency argument;
   no reason for JSON outweighed these. Error text keys are named by meaning (`lock.stale`), and the code stays in the enum, not
   in the key.
2. **Ingot's own loader, not `java.util.ResourceBundle`.** The files are read with
   `Properties.load(Reader)` in UTF-8. The fallback chain is explicit: the requested locale, then
   en-US, per key. `ResourceBundle` would fall back to the JVM default locale before the root, and
   in a native image it needs each bundle and locale registered separately; one resource glob
   covers Ingot's files. Only the active locale's file (and en-US when a key is missing) is read,
   lazily.
3. **A deliberately small formatter**, in a new core package `br.com.febasi.ingot.text`:
   - named arguments, `{path}`, so translators can reorder them;
   - `{count, plural, one {...} other {...}}`, with exact matches such as `=0`, and `#` for the
     count. Plural rules for the shipped locales are code: en, one for 1; pt, one for 0 and 1, as
     CLDR says for Brazilian Portuguese (translators use `=0` where "0 pacotes" reads better); zh
     and ja, other only;
   - `{kind, select, git {...} maven {...} other {...}}`.

   Nothing else: no `number`, `date` or `bytes` types in patterns. Numbers and byte sizes are
   formatted in code, by helpers that use the locale's `NumberFormat`, and passed as text
   arguments; `#` uses the same helper. No positional `{0}`, and none of
   `java.text.MessageFormat`'s apostrophe quoting, which silently eats the `'` in "doesn't". The
   subset is small enough to parse completely in tests.
4. **Java 21 API only.** The package is in the core because it has two consumers from the start,
   `ingot-cli` and `ingot-build`, which the CLI loads by name and which does not depend on it
   ([ADR-0013](0013-module-boundaries.md)), and because the core's own text goes through it. The
   core is embedded by the bridges and compiles with `--release 21` under ADR-0031, so the
   formatter, the loader and the width table use nothing newer than Java 21; the compile
   enforces it.

#### Choosing the locale

1. **Precedence**: `--lang <tag>` > `INGOT_LANG` > `lang` in the config file > the system locale >
   en-US.
2. **In CI, en-US unless asked.** When CI is detected, the config file and the system locale are
   ignored for the language; only `--lang` and `INGOT_LANG` change it. CI logs are shared, pasted
   into issues and searched; a team that wants Portuguese logs sets `INGOT_LANG`.
   CI is detected for the language by named variables only: `CI`, `CONTINUOUS_INTEGRATION`,
   `GITHUB_ACTIONS`, `GITLAB_CI`, `BUILDKITE`, `CIRCLECI`, `TRAVIS`, `TF_BUILD`, `JENKINS_URL`,
   `TEAMCITY_VERSION`, `BITBUCKET_BUILD_NUMBER`. The generic `RUN_ID` and `BUILD_NUMBER` that the
   update hints also use are not, because other tools set them on developer machines.
   GitHub Codespaces documents `CODESPACES` and `CODESPACE_NAME` and none of these variables, so a
   Codespace terminal is a person's terminal and follows the person's settings; the
   implementation confirms this in a real Codespace with `ingot setup --show`.
3. **Matching**: any `en` is en-US; any `pt` is pt-BR, and pt-PT and other Portuguese variants
   print a one-time note that the text is Brazilian Portuguese (`--lang en-US` for English); `zh-CN`, `zh-SG`,
   `zh-Hans` and plain `zh` are zh-CN, while `zh-TW`, `zh-HK` and `zh-Hant` are en-US, because
   Simplified Chinese is not their script; any `ja` is ja-JP. `C` and `POSIX` are en-US.
4. **An unknown or unshipped tag** given by flag, variable or config prints one English warning
   and uses en-US. One from the system locale falls back silently (and may trigger the first-run
   hint).
5. **The system locale is read once, in `main`.** It is passed to `Main` like `terminal` and
   `clock` are today. The constructors tests use default to en-US, so the existing suites do not
   depend on the developer's machine, and `scripts/native-smoke.sh` sets `INGOT_LANG=en-US`.
6. **The JVM hand-off** forwards `--lang` and the resolved locale to the delegated JVM, so
   `ingot build` speaks the same language native or not.

#### Terminals (with zh-CN and ja-JP)

These matter only for the CJK locales and ship with them:

1. **Width.** Tables (`doctor`, `outdated`, `licenses`, `store status`, the `init` summary) pad
   by display width, not by `String.length()`. `br.com.febasi.ingot.text.Width` counts East Asian
   Wide and Fullwidth characters as two columns and combining marks as zero, from a range table
   taken from Unicode's `EastAsianWidth.txt`. The tree drawing characters are East Asian
   Ambiguous; they stay one column, which is what common terminals use.
2. **Windows code pages.** Before printing in a locale, the CLI checks that the console charset
   chosen by `outputCharset` can encode that locale's sample sentence. If it cannot (Japanese on
   code page 437), the run falls back to en-US with one note: switch the console to UTF-8
   (`chcp 65001`) or use Windows Terminal. pt-BR works in 850 and 1252, so it needs no check.

#### Native image

- The message files are resources: one glob, `br/com/febasi/ingot/**/messages/*.properties`, in
  `reachability-metadata.json`. The smoke tour runs `--help`, a usage error and `doctor` in every
  shipped locale so the tracing agent records them, and asserts a pt-BR string so a missing
  registration fails `nativeSmokeTest`.
- `-H:IncludeLocales` lists the shipped locales, so CLDR number formats and `BreakIterator` rules
  exist in the image. The image reads the system locale at run time; the smoke tour checks it
  with `LANG=pt_BR.UTF-8`.
- **Measured, not assumed.** The phase that adds the loader measures the binary size and
  `ingot --version` and the no-op `ingot lock --locked` against the budgets of
  [ADR-0011](0011-performance-budgets-and-benchmarking.md) (50 ms; 100 ms native), with and
  without `-H:IncludeLocales`, and records the numbers in the pull request and in
  [native-image](../native-image.md). If a budget breaks, the locale list or the loading is
  changed before the phase merges.

#### Translation workflow

1. **en-US is the source.** A change that adds or changes a user-facing string edits en-US in the
   same pull request. pt-BR is updated in the same pull request too while the maintainers write
   Portuguese; zh-CN and ja-JP may lag by a pull request, never by a release.
2. **A glossary comes before extraction**, per language, starting with pt-BR: lock, manifest,
   package, workspace, tag, store, trust, prebuilt, build list, and the terms kept in English on
   purpose (`ingot.lock`, `tag`, `commit`). It lives in `docs/i18n.md`.
3. **A meaning change is a new key.** Fixing a typo keeps the key; changing what a message says
   renames it (`lock.stale` becomes `lock.stale.v2`), so the old translations disappear and the
   completeness check names every locale that needs the new one. No hash files to maintain.
4. **The completeness check is part of `./gradlew check`**, as tests that load every file through
   the real loader: every shipped locale has exactly the en-US keys of the areas extracted so far,
   each message has the same argument names, every pattern parses, plural messages have an
   `other` case.
5. **A pseudo-locale catches concatenation.** `en-XA` (accented, about 40 percent longer, each
   message wrapped in `⟦ ⟧`) is generated from en-US at test time and selectable only by
   `--lang en-XA`. Tests run the CLI fixtures in `en-XA` and require that every human line of an
   extracted area is one wrapped message: text outside the markers is a hard-coded string, and two
   messages glued on one line is a concatenation. Tables, the tree and `{cause}` text are the
   declared exceptions.
6. **Review before a locale ships.** pt-BR is reviewed by a maintainer who is a native speaker.
   zh-CN and ja-JP are drafted (machine-assisted is acceptable), then reviewed by a native speaker
   who works with the JVM; a locale is not selectable, even from the system locale, until its
   review is recorded in the pull request that enables it.
7. **Adding a language** is a pull request with the new file, its glossary, the locale in the
   shipped list, its sample sentence for the code page check, its plural rule if the four do not
   cover it, and a named reviewer. `docs/i18n.md` describes it; CONTRIBUTING links it.
8. **Bug reports ask for English output.** Once a locale other than en-US ships, the bug report
   template asks for the failing command's output with `--lang en-US` and for `ingot setup --show`.
9. **Documentation is not translated** in this decision. Help and topics link to the English
   guides. Translating the docs site is a later decision with its own maintenance cost.

### 6. Phasing

Each phase ships something a user notices, in English first, so the cost of localisation never
delays help, codes or the publishing kit.

| Phase | Issue | Milestone | Work | Estimate |
| :-- | :-- | :-- | :-- | :-- |
| a | ING-90 | v1.1.0 | Command table, `help`, topics, did-you-mean, man page | 4 to 5 days |
| a | ING-97 | v1.1.0 | Shell completions from the table | 2 to 3 days |
| a | ING-92 | v1.1.0 | Library publishing kit, `ingot init --library` (English) | 4 to 5 days |
| b | ING-93 | v1.1.0 | `ErrorCode`, the required constructor on 373 sites and the 3 subclasses, prefixes in the CLI, `outdated` and the bridges, `docs/errors.md`, `ingot help <code>` (English) | 1 to 1.5 weeks |
| c | ING-95 | v1.2.0 | pt-BR glossary; loader and formatter; locale selection; gate checks; `en-XA`; pt-BR for help, topics, usage errors and the 50 most common errors; native image registration and measurement; bug template | 1 week |
| c | ING-91 | v1.2.0 | `ingot setup`, `--show`, config file, `--no-input`, first-run hint | 3 days |
| d | ING-96 | v1.2.0 | Extraction of the remaining areas, one pull request per area, with pt-BR | 1.5 to 2 weeks |
| e | ING-94 | v1.2.0, after review | zh-CN and ja-JP, glossaries, native-speaker review, display width, Windows code pages | 3 to 4 days of engineering per language, plus review time |
| later | none | not scheduled | Language server diagnostics in the client's `initialize` locale; bridge text; docs | Decided later |

**Why the localisation track (ING-95 and ING-96) is 2 to 3 weeks.** Once phase b has given every
error a typed code and phase a has turned help into table entries, a translation is only a
resource file with named placeholders; the cost is extraction, which is mechanical, plus review.

- **Extraction, 1.5 to 2 weeks.** About 600 messages (roughly 7,000 English words) in about ten
  areas (help and topics, usage, manifest and TOML, lock and resolution, git and sources, trust,
  store and cache, reports, build, release and API). An area is about 60 messages: replace each
  concatenation with a key and named arguments, move the English text, fix the tests and the
  `en-XA` findings. About a day per area, one pull request each.
- **pt-BR files, 3 to 4 days in total**, done area by area with the extraction: 7,000 words at
  about 2,500 reviewed words a day with the glossary, by a maintainer who writes Portuguese.
- **Loader, formatter and gate checks, 3 to 4 days**: three constructs, a per-key fallback, the
  completeness and byte-identity tests, the pseudo-locale and the native image legs.

The estimate holds only if phase b lands first: extracting text that still has no code and no
named arguments is where an i18n effort becomes a rewrite. ING-93 is not wasted if localisation
stops there: codes and `docs/errors.md` help English users too. The "50 most common errors" of
ING-95 are chosen from the codes the CLI tests, the first-use guide and recent issues hit most.
`ingot setup` moves to phase c because its main question, the language, means nothing before the
loader exists. zh-CN and ja-JP reuse the extraction; their cost is drafting, the CJK terminal work
and review, which is why they ship when a reviewer signs off, not on a date.

## Consequences

### Positive

- A user who mistypes gets the right command; a user who fails gets a code to search and a page
  that explains it, first in English and then in their language.
- A library author gets tags, an API gate, signing, a consumer trust snippet, a badge and locked
  CI from one command, instead of assembling them from four guides.
- Help, parsing, completions and the man page come from one table, so options documented, options
  completed and options accepted are the same set.
- Errors become a compiled catalogue with stable codes, which also helps the docs and support.
- Machine output gets a test that pins it to bytes, in every locale.

### Negative

- Every user-facing string change touches at least two files, and soon four. Contributors who do
  not write Portuguese, Chinese or Japanese depend on maintainers or reviewers for those.
- After extraction, a throw site no longer shows its exact text.
- `error: <text>` becomes `error: [ING-E0102] <text>`, and the bridges' `ingot: <text>` becomes
  `ingot: [ING-E0102] <text>`: scripts that match whole error lines change once, noted in the
  changelog of the release with ING-93.
- A small formatter and a width table are Ingot's to maintain.
- The workflow templates are GitHub Actions only; other hosts get printed steps.

### Risks

- **Stale or wrong translations** mislead more than English does. Mitigation: a meaning change is
  a new key, the completeness check fails on missing keys, review before a locale ships, and the
  error code in every message lets support fall back to `docs/errors.md`.
- **Support searchability.** Localised text is harder to search and to read in an issue.
  Mitigation: codes in every error, `ingot setup --show`, en-US in CI by default, and the bug
  template asking for `--lang en-US` output.
- **Mixed languages in one line**, from verbatim `{cause}` text. Accepted: the alternative is
  translating text Ingot does not own.
- **Maintenance cost outlives interest.** If zh-CN or ja-JP lose their reviewer, the locale is
  turned off in a release (falls back to en-US) rather than shipped stale.
- **Native image size and startup.** Mitigation: the measurement in phase c, against ADR-0011.
- **Code collisions with task ids.** `ING-E0102` and `ING-93` share a prefix. Mitigation: the `E`
  or `W` after the dash and the fixed four digits; search tools treat them as distinct strings.

## Alternatives Considered

- **No localisation.** The cheapest, and what Gradle and Maven do. Rejected because the intended
  users read pt-BR, zh-CN and ja-JP first and `javac` already speaks two of them; the help, error
  codes and onboarding work is worth doing even for English alone, and is phased first.
- **Translate only the documentation.** More words to keep current than the CLI, and it does not
  help at the moment of failure, in the terminal. Kept as a later phase.
- **Translating at the CLI boundary only**, leaving core errors as concatenated English. Rejected:
  errors are the text a struggling user most needs in their language. The codes make it possible
  to translate them by area without changing the core's contract.
- **Codes inside `getMessage()`.** Every caller would get the code for free, but the language
  server, logs and messages that embed another message would carry codes in the middle of
  sentences. The prefix belongs to whoever prints.
- **One code per throw site.** Simple to assign, but 373 codes for perhaps 140 meanings, and two
  sites detecting the same problem would send users to two pages.
- **A ratchet on uncoded sites** instead of a required constructor. It would need a test that
  reads source text, which this project does not write; the compiler is the better gate.
- **Fluent through a Java library** (as Synapse uses Fluent in Rust). Fluent's model is the right
  one (named arguments, selectors), and this decision copies it. The Java implementations are
  small projects with few maintainers, would be the CLI's first runtime library and need native
  image metadata of their own, and the core could not use them (ADR-0005). Translation tools also
  support `.properties` better than `.ftl`.
- **ICU4J.** Complete CLDR plurals and formats, but a jar of more than 10 MB, which would roughly
  double the native image and risk the startup budget, for four locales whose plural rules fit in
  a few lines.
- **`java.util.ResourceBundle` with `java.text.MessageFormat`.** No dependency, but positional
  arguments, apostrophe quoting, a fallback to the JVM default locale before the root, and
  per-bundle, per-locale native image registration. The files stay `.properties`; only the loader
  and the pattern syntax differ.
- **A richer formatter** with `number`, `date` and `bytes` types in patterns. Translators rarely
  need them, and each type is code to maintain under the Java 21 constraint; formatting in code
  keeps the formatter to three constructs.
- **picocli** for help, did-you-mean, completions and man pages. It has all of them, but the CLI
  would be rewritten around annotations and reflection, gain its first runtime library and native
  image configuration, and `ingot-build`'s hand-off parsing would still be separate.
- **A global default output format or trust mode in `ingot setup`.** Rejected above: both make
  the same command behave differently on two machines.
- **Running `ingot setup` inside the first `ingot init`**, as Synapse does. Rejected above; open
  to revisit if the first-run hint proves too quiet.
- **A generic `ingot new` scaffolder** (app or library; standalone, Gradle or Maven). Rejected:
  Spring Initializr, `gradle init`, Maven archetypes and IDE wizards already create projects, with
  far more options than Ingot would maintain, and `ingot init` sets any of their results up and
  writes a manifest in an empty directory. It would also have made standalone a default, against
  [ADR-0009](0009-usage-modes.md). The publishing kit does what those tools cannot.
- **Signing releases in CI with gitsign.** Keyless and attractive, but Ingot's trust policy
  reports gitsign tags as `UNSUPPORTED` today, so consumers in `require` mode would refuse them.

## Open questions

- **Reviewers.** Who reviews zh-CN and ja-JP? ING-94 does not start without a named native
  speaker for each.

Decided on review (2026-12-05): the code prefix stays `ING-E0102`; pt-PT and other Portuguese
variants fall back to pt-BR with a one-time note.

## References

- [ADR-0005](0005-jdk-only-core-and-system-git.md), [ADR-0006](0006-ingot-model-integration-contract.md),
  [ADR-0009](0009-usage-modes.md), [ADR-0011](0011-performance-budgets-and-benchmarking.md),
  [ADR-0013](0013-module-boundaries.md), [ADR-0022](0022-signed-tags-and-trust-policy.md),
  [ADR-0028](0028-windows-support.md), [ADR-0029](0029-guided-adoption.md), ADR-0031
  ([#182](https://github.com/romulofebasi/ingot/pull/182))
- [commands.md](../commands.md), [first-use.md](../first-use.md), [native-image.md](../native-image.md),
  [release.md](../release.md), [trust.md](../trust.md), [brand.md](../brand.md), [ci.md](../ci.md),
  [freshness.md](../freshness.md), [ide-integration.md](../ide-integration.md)
- Synapse: `i18n.toml`, `i18n/en/synapse.ftl`, `src/i18n/mod.rs`, `docs/ONBOARDING.md`,
  `docs/CONFIGURATION.md`
- GitHub Codespaces default environment variables:
  <https://docs.github.com/en/codespaces/developing-in-a-codespace/default-environment-variables-for-your-codespace>
- [ING-90 (#184)](https://github.com/romulofebasi/ingot/issues/184): help, topics and did-you-mean
- [ING-91 (#185)](https://github.com/romulofebasi/ingot/issues/185): `ingot setup` and the first-run hint
- [ING-92 (#186)](https://github.com/romulofebasi/ingot/issues/186): a library publishing kit in `ingot init`
- [ING-93 (#187)](https://github.com/romulofebasi/ingot/issues/187): stable error codes in English and `docs/errors.md`
- [ING-94 (#188)](https://github.com/romulofebasi/ingot/issues/188): zh-CN and ja-JP
- [ING-95 (#192)](https://github.com/romulofebasi/ingot/issues/192): the loader, pt-BR for help, usage errors and the top errors, `en-XA`
- [ING-96 (#193)](https://github.com/romulofebasi/ingot/issues/193): extraction of the remaining areas
- [ING-97 (#194)](https://github.com/romulofebasi/ingot/issues/194): shell completions
