# ADR 0033: A localised, guided CLI

## Status

Proposed

## Date

2026-12-05

## Context

The `ingot` command grew one command at a time, and its user interface shows it:

- **Help is one block.** `Main.HELP` is a single text of about 120 lines. `ingot --help`, `ingot help` and
  `ingot <command> --help` all print it, and `-h` anywhere before `--` does too. Options are
  listed once for every command, with the commands they apply to in parentheses. There are no
  examples, and the only link is the README.
- **Errors give no next step.** An unknown command prints `ingot: unknown command "lokc"` and
  `Run ingot --help for usage.` (exit 2). There is no suggestion, and no way to search for an error
  other than pasting its text, which names the user's paths and packages.
- **Adoption is guided, creation is not.** [ADR-0029](0029-guided-adoption.md) gave existing
  projects `ingot init` (detection, a diff, `--yes`) and `ingot doctor`. A person who wants to
  start a project still writes `ingot.toml`, the layout and the build files by hand
  ([first use](../first-use.md#try-it-locally)).
- **There is no machine-level setting.** `INGOT_HOME` is a cache (CI jobs point it at a cache
  directory, `store prune` cleans it). Behaviour is set per project in `ingot.toml` or per shell
  with `INGOT_*` variables ([commands](../commands.md#environment-variables)).
- **Everything is English**, written as concatenated strings: about 230 print or usage sites in
  `ingot-cli`, 90 in `ingot-build` and 250 `IngotException` sites in `ingot-core`, whose
  messages the CLI prints as `error: <message>`.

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
   locale, so Chinese and Japanese text breaks between characters and not only at spaces.
7. **A man page from the same table.** A Gradle task renders `ingot.1` (en-US) and Markdown from
   the table; the release archive, Homebrew and Scoop ship the man page. Neither is committed, so
   no test compares generated text with a file. Localised man pages wait for demand.

### 2. Onboarding: `ingot setup`, a first-run hint and `ingot new`

#### `ingot setup`

1. **Once per machine, optional, re-runnable.** It writes a small TOML file:
   `INGOT_CONFIG` when set, else `$XDG_CONFIG_HOME/ingot/config.toml`, else
   `~/.config/ingot/config.toml` on Linux and macOS and `%APPDATA%\ingot\config.toml` on Windows.
   Not in `INGOT_HOME`, which is a cache. The core's TOML reader parses it; an unknown key is a
   warning, not a failure, because several Ingot versions may share one file.
2. **What it asks, and nothing more.**
   - **Language**: the four shipped locales, with the system locale preselected.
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
   variable is set (the list `UpdateHints` already uses), and neither `--no-input` nor
   `INGOT_NO_INPUT=1` is given. Otherwise `ingot setup` takes its answers from flags
   (`ingot setup --lang pt-BR --update-hints off`) and, with none, writes nothing, says so, and
   exits 0. `ingot setup --show` prints each setting with where it came from (flag, environment,
   config file, system, default), the first thing to paste into a support question.
5. **`ingot init` does not run `ingot setup` inline.** Synapse does, because its setup captures an
   identity that `syn init` seeds. Ingot's setup holds only preferences, and the system locale is
   already a good default, so an extra prompt before the diff a person came for is a cost
   without a benefit.

#### The first-run hint

When no config file exists, a person is at a terminal and not in CI, and the locale came from the
system, the first command prints one line to stderr after its output: the language in use, where
it came from, and `ingot setup` to change it. It is shown once per `INGOT_HOME`, recorded next to
the update-hint state, and never with `--json` or on commands that print machine output.

#### `ingot new`

1. **`ingot new <dir> [--kind app|lib] [--build standalone|gradle|maven] [--name <path>]
   [--java <release>] [--no-git]`** creates a project; `ingot init` remains the command for
   existing ones. `<dir>` must not exist or be empty; `new` never merges into existing files.
2. **What it writes.**
   - `ingot.toml` (with the `#:schema` line `init` writes), the package name from `--name` or the
     directory name, and `java` from `--java` or the running JDK's feature release when it is at
     least the supported baseline.
   - `src/main/java/<package>/` with one class: a `main` for `app`, a small public API for `lib`,
     and one JUnit Jupiter test under `src/test/java`.
   - `standalone`: `[build]` with a `main` for `app` and the JUnit artifacts pinned the way
     [standalone](../standalone.md) pins Maven artifacts. `gradle`: `settings.gradle.kts` with
     the Ingot plugin and `build.gradle.kts` (`application` or `java-library`). `maven`: `pom.xml`
     and `.mvn/extensions.xml`.
   - `.gitignore`, and `git init` through `GitRunner` unless `--no-git`. No commit, no remote.
3. **Nothing is downloaded or installed** (ADR-0029). No Gradle or Maven wrapper is written:
   generating one needs the tool. When `gradle` or `mvn` is on `PATH`, `new` prints the command
   that adds the wrapper; otherwise it links to the install guide.
4. **Defaults: `--build standalone --kind app`.** Standalone needs only Ingot and a JDK, so
   `ingot new hello && cd hello && ingot run` succeeds on a fresh machine. Gradle and Maven are
   one flag away. At a terminal without those flags, `new` asks for kind, build and name; it never
   asks otherwise.
5. **`new` and `init` agree by construction.** The files `new` writes for each build are the
   files `init --yes` would converge to: running `ingot init` in a new project reports "nothing to
   change". That is the main test of `new`, and it keeps the two from drifting. `new` ends with
   the offline doctor, like `init`.
6. **No template engine and no remote templates.** The six combinations are code in `ingot-cli`.
   Organisation templates (a git repository as a template) are a possible follow-up, not part of
   this decision.

### 3. Localisation

#### What is localised and what never is

| Localised | Never localised |
| :-- | :-- |
| Help, topics, prompts, `setup` and `new` dialogue | `ingot.model/1` and every `--json` or `--format json` report |
| Human reports: `tree`, `why`, `outdated`, `licenses`, `doctor`, `store status`, `init` summaries | SBOMs, `ingot.lock`, `vendor/ingot` provenance, files `init` and `new` write |
| Error, warning and note text | The `error:`, `warning:` and `note:` prefixes and the error code |
| Number grouping and byte sizes in human text | Versions, commits, hashes, paths, package names, dates (ISO 8601 everywhere) |
| | JSON field values such as `ingot.doctor/1` `summary` and `fix` (English, with stable `id`s) |
| | Unified diffs printed by `init` |
| | The Gradle plugin and Maven extension output (build logs), for now |
| | The language server's diagnostics and the IntelliJ plugin's UI, for now (phase 3) |

A test runs every command that has machine output under each shipped locale and under the
pseudo-locale, and requires the bytes on stdout to be identical to en-US. The IntelliJ plugin
only parses JSON; the last stderr line it displays may be localised, which is what the user wants.

#### Message format and loading

1. **UTF-8 `.properties` files, one per locale and module**:
   `br/com/febasi/ingot/<module>/messages/messages_<tag>.properties` with `en-US` as the source.
   `.properties` is what translation tools (Weblate, Crowdin, the IntelliJ resource bundle editor)
   read.
2. **A minimal ICU MessageFormat subset, implemented in the core.** A new package
   `br.com.febasi.ingot.text` (JDK-only, no reflection) holds the parser and formatter:
   - named arguments `{path}`, so translators can reorder them;
   - `{count, plural, one {...} other {...}}` with `=0`-style exact matches, and the CLDR plural
     rules of the shipped locales written as code (en: one for 1; pt: one for 0 and 1, as CLDR
     says for Brazilian Portuguese, so translators use `=0` when "0 pacotes" reads better;
     zh and ja: other only);
   - `{name, select, ...}` for the few messages that vary by kind;
   - `{size, bytes}` and `{n, number}` formatted with the locale's `NumberFormat`.
   No positional `{0}`, and none of `java.text.MessageFormat`'s apostrophe quoting, which silently
   eats the `'` in "doesn't". The subset is small enough to parse completely in tests.
   It lives in the core, not in `ingot-cli`, because it has two consumers from the start:
   `ingot-cli` and `ingot-build`, which the CLI loads by name and which does not depend on it
   ([ADR-0013](0013-module-boundaries.md)). The core also needs it for its own en-US error text.
3. **Loaded by Ingot, not by `java.util.ResourceBundle`.** The files are read with
   `Properties.load(Reader)` in UTF-8. The fallback chain is explicit: the requested locale, then
   en-US, per key. `ResourceBundle` would fall back to the JVM default locale before the root, and
   in a native image it needs each bundle and locale registered separately. One resource glob in
   the reachability metadata covers every file. Only the files for the active locale (and en-US
   when a key is missing) are read, lazily, so `ingot --version` and the no-op `lock` budgets
   ([ADR-0011](0011-performance-budgets-and-benchmarking.md)) are not affected.

#### Errors: codes in the core, words at the boundary

1. **`IngotException` gains a code and named arguments.** A code is `ING-E` plus four digits,
   grouped by area: `00xx` usage, `01xx` manifest, `02xx` lock, `03xx` resolution, `04xx` git and
   sources, `05xx` trust, `06xx` store and cache, `07xx` build, `08xx` release and API, `09xx`
   adoption and doctor. Warnings get `ING-W` codes the same way. A code, once released, is never
   reused for another meaning.
2. **The English text moves to the core's en-US file.** `getMessage()` renders it, so the Gradle
   plugin, the Maven extension, logs and existing tests keep an English message. The core ships
   only en-US; the translations of core messages live with the CLI's, because the CLI is where
   they are shown.
3. **The CLI renders at the boundary**: `error: [ING-E0102] <text in the active locale>`. The
   English `error:` prefix stays so scripts that look for it keep working, and the bracketed code
   is the same in every language, so a Japanese and a Portuguese user find the same page.
   `docs/errors.md` lists every code with the English text, the cause and the fix, and
   `ingot help ING-E0102` (or `ingot help E0102`) prints that entry in the active locale. The
   bridges print the code in front of their English message too.
4. **Migration is complete, not gradual.** All `IngotException` sites get a code in the
   infrastructure change, and the constructor that takes only a string is removed, so the compiler
   enforces it. A ratchet ("uncoded sites must not grow") would need a test that reads source
   text, which this project does not write. The same applies to usage errors in `ingot-cli` and
   `ingot-build`.

Translating only at the CLI boundary, leaving core errors as concatenated English, was considered
and rejected: errors are the text a struggling user most needs in their language, and a CLI that
localises its help but not its failures reads as half done.

#### Choosing the locale

1. **Precedence**: `--lang <tag>` > `INGOT_LANG` > `lang` in the config file > the system locale >
   en-US.
2. **In CI the system locale and the config file are ignored.** When a CI variable is set, the
   locale is en-US unless `--lang` or `INGOT_LANG` says otherwise. CI logs are shared, pasted into
   issues and searched; a team that wants Portuguese logs sets `INGOT_LANG`.
3. **Matching**: any `en` is en-US; any `pt` is pt-BR (pt-PT readers read it, and a second
   Portuguese is not planned); `zh-CN`, `zh-SG`, `zh-Hans` and plain `zh` are zh-CN, while
   `zh-TW`, `zh-HK` and `zh-Hant` are en-US, because Simplified Chinese is not their script; any
   `ja` is ja-JP. `C` and `POSIX` are en-US.
4. **An unknown or unshipped tag** given by flag, variable or config prints one English warning
   and uses en-US. One from the system locale falls back silently.
5. **The system locale is read once, in `main`.** It is passed to `Main` like `terminal` and
   `clock` are today. The constructors tests use default to en-US, so the existing suites do not
   depend on the developer's machine, and `scripts/native-smoke.sh` sets `INGOT_LANG=en-US`.
6. **The JVM hand-off** forwards `--lang` and the resolved locale to the delegated JVM, so
   `ingot build` speaks the same language native or not.

#### Terminals

1. **Width.** Tables (`doctor`, `outdated`, `licenses`, `store status`, the `init` summary) pad
   by display width, not by `String.length()`. `br.com.febasi.ingot.text.Width` counts East Asian
   Wide and Fullwidth characters as two columns and combining marks as zero, from a range table
   taken from Unicode's `EastAsianWidth.txt` and tested with known strings. The tree drawing
   characters are East Asian Ambiguous; they stay one column, which is what common terminals use.
2. **Windows code pages.** Before printing in a locale, the CLI checks that the console charset
   chosen by `outputCharset` can encode that locale's sample sentence. If it cannot (Japanese on
   code page 437), the run falls back to en-US with one note: switch the console to UTF-8
   (`chcp 65001`) or use Windows Terminal. pt-BR works in 850 and 1252; ja-JP in 932; zh-CN in
   936. Pipes and files are UTF-8 as today.

#### Native image

- The message files are resources: one glob, `br/com/febasi/ingot/**/messages/*.properties`, in
  `reachability-metadata.json`. The smoke tour runs `--help`, a usage error and `doctor` in every
  shipped locale so the tracing agent records them, and asserts a pt-BR string so a missing
  registration fails `nativeSmokeTest`.
- `-H:IncludeLocales` lists the shipped locales, so CLDR number formats and `BreakIterator` rules
  exist in the image. The image reads the system locale at run time; the smoke tour checks it
  with `LANG=pt_BR.UTF-8`.

#### Translation workflow

1. **en-US is the source.** A change that adds or changes a user-facing string edits en-US in the
   same pull request. pt-BR is updated in the same pull request too while the maintainers write
   Portuguese; zh-CN and ja-JP may lag by a pull request, never by a release.
2. **A meaning change is a new key.** Fixing a typo keeps the key; changing what a message says
   renames it (`lock.stale` becomes `lock.stale.v2`), so the old translations disappear and the
   completeness check names every locale that needs the new one. No hash files to maintain.
3. **The completeness check is part of `./gradlew check`**, as tests that load every file through
   the real loader: every shipped locale has exactly the en-US keys, each message has the same
   argument names, every pattern parses, plural messages have an `other` case, and every error
   code used by the code has an en-US message and a `docs/errors.md` entry (checked by rendering
   `ingot help <code>` for every code the core's code registry lists).
4. **A pseudo-locale catches concatenation.** `en-XA` (accented, about 40 percent longer, each
   message wrapped in `⟦ ⟧`) is generated from en-US at test time and selectable only by
   `--lang en-XA`. Tests run the CLI fixtures in `en-XA` and require that every line of human
   output is one wrapped message: text outside the markers is a hard-coded string, and two
   messages glued on one line is a concatenation. Tables and the tree are the declared
   exceptions. It also shows where longer text breaks alignment.
5. **Review before a locale ships.** pt-BR is reviewed by a maintainer who is a native speaker.
   zh-CN and ja-JP are drafted (machine-assisted is acceptable), then reviewed by a native speaker
   who works with the JVM; a locale is not selectable, even from the system locale, until its
   review is recorded in the pull request that enables it. A short glossary (lock, manifest,
   package, workspace, tag, store, trust, prebuilt) is agreed per language first; some terms stay
   in English on purpose (`ingot.lock`, `tag`, `commit`).
6. **Adding a language** is a pull request with the new file, its glossary, the locale in the
   shipped list, its sample sentence for the code-page check, its plural rule if the four do not
   cover it, and a named reviewer. `docs/i18n.md` describes it; CONTRIBUTING links it.
7. **Documentation is not translated** in this decision. Help and topics link to the English
   guides. Translating the docs site is a later decision with its own maintenance cost.

### 4. Phasing

| Phase | Milestone | Work | Estimate |
| :-- | :-- | :-- | :-- |
| 1 | v1.1.0 | ING-90: command table, `help`, topics, did-you-mean, man page | 4 to 5 days |
| 1 | v1.1.0 | ING-91: `ingot setup`, config file, `--no-input`, first-run hint | 3 days |
| 1 | v1.1.0 | ING-92: `ingot new` | 3 to 4 days |
| 1 | v1.1.0 | ING-93: `text` package, error codes across the core, CLI and build, `docs/errors.md`, en-US extraction, pt-BR, pseudo-locale, width, code pages, native image | 3 weeks |
| 2 | v1.2.0 | ING-94: zh-CN and ja-JP, glossaries, native-speaker review, CJK checks | 1 week of engineering per language, plus review time |
| 3 | not scheduled | Language server diagnostics in the client's `initialize` locale; bridges; docs | Decided later |

ING-90 comes first: the command table is where help text, options and examples become messages,
so ING-93 extracts from it rather than from `Main.HELP`. ING-91 and ING-92 can land in English and
be extracted by ING-93 like the rest. Phase 1 adds about 600 messages (roughly 7,000 English
words), which sizes each translation.

## Consequences

### Positive

- A user who mistypes gets the right command; a user who fails gets a code to search and a page
  that explains it, in their language.
- A new project is one command, and `new` and `init` cannot disagree about what a set-up project
  looks like.
- Help, parsing and the man page come from one table, so options documented and options accepted
  are the same set.
- Errors become a catalogue with stable codes, which also helps English-only users and the docs.
- Machine output gets a test that pins it to bytes, in every locale.

### Negative

- Every user-facing string change touches at least two files, and soon four. Contributors who do
  not write Portuguese, Chinese or Japanese depend on maintainers or reviewers for those.
- The core's error messages move out of the code into en-US files, so reading a throw site no
  longer shows the exact text.
- `error: <text>` becomes `error: [ING-E0102] <text>`: scripts that match whole error lines change
  once, at v1.1.0, noted in the changelog.
- A small formatter and a width table are Ingot's to maintain.

### Risks

- **Stale or wrong translations** mislead more than English does. Mitigation: a meaning change is
  a new key, the completeness check fails on missing keys, review before a locale ships, and the
  error code in every message lets support fall back to `docs/errors.md`.
- **Support searchability.** Localised text is harder to search and to read in an issue.
  Mitigation: codes in every error, `ingot setup --show`, en-US in CI by default, and
  `--lang en-US` named in the issue template.
- **Maintenance cost outlives interest.** If zh-CN or ja-JP lose their reviewer, the locale is
  turned off in a release (falls back to en-US) rather than shipped stale.
- **Native image drift.** A message file or locale missing from the image only shows at run time.
  Mitigation: the locale legs of `nativeSmokeTest`.
- **Code collisions with task ids.** `ING-E0102` and `ING-93` share a prefix. Mitigation: the `E`
  or `W` after the dash and the fixed four digits; search tools treat them as distinct strings.

## Alternatives Considered

- **No localisation.** The cheapest, and what Gradle and Maven do. Rejected because the intended
  users read pt-BR, zh-CN and ja-JP first and `javac` already speaks two of them; the help, error
  codes and onboarding work is worth doing even for English alone, and is phased first.
- **Translate only the documentation.** More words to keep current than the CLI, and it does not
  help at the moment of failure, in the terminal. Kept as a later phase.
- **Fluent through a Java library** (as Synapse uses Fluent in Rust). Fluent's model is the right
  one (named arguments, selectors), and this decision copies it. The Java implementations are
  small projects with few maintainers, would be the CLI's first runtime library and need native
  image metadata of their own, and the core could not use them (ADR-0005) for its error messages.
  Translation tools also support `.properties` better than `.ftl`.
- **ICU4J.** Complete CLDR plurals and formats, but a jar of more than 10 MB, which would roughly
  double the native image and risk the startup budget, for four locales whose plural rules fit in
  a few lines.
- **`java.util.ResourceBundle` with `java.text.MessageFormat`.** No dependency, but positional
  arguments, apostrophe quoting, a fallback to the JVM default locale before the root, and
  per-bundle, per-locale native image registration. The files stay `.properties`; only the loader
  and the pattern syntax differ.
- **picocli** for help, did-you-mean and man pages. It has all three, but the CLI would be
  rewritten around annotations and reflection, gain its first runtime library and native image
  configuration, and `ingot-build`'s hand-off parsing would still be separate.
- **A global default output format or trust mode in `ingot setup`.** Rejected above: both make
  the same command behave differently on two machines.
- **Running `ingot setup` inside the first `ingot init`**, as Synapse does. Rejected above; open
  to revisit if the first-run hint proves too quiet.
- **Error codes without the `ING-` prefix (`E0102`).** Shorter, but not unique enough to search
  the web for. `ingot help E0102` accepts the short form.

## References

- [ADR-0005](0005-jdk-only-core-and-system-git.md), [ADR-0006](0006-ingot-model-integration-contract.md),
  [ADR-0011](0011-performance-budgets-and-benchmarking.md), [ADR-0013](0013-module-boundaries.md),
  [ADR-0022](0022-signed-tags-and-trust-policy.md), [ADR-0028](0028-windows-support.md),
  [ADR-0029](0029-guided-adoption.md)
- [commands.md](../commands.md), [first-use.md](../first-use.md), [native-image.md](../native-image.md),
  [freshness.md](../freshness.md), [ide-integration.md](../ide-integration.md)
- Synapse: `i18n.toml`, `i18n/en/synapse.ftl`, `src/i18n/mod.rs`, `docs/ONBOARDING.md`,
  `docs/CONFIGURATION.md`
- [ING-90 (#184)](https://github.com/romulofebasi/ingot/issues/184): help, topics and did-you-mean
- [ING-91 (#185)](https://github.com/romulofebasi/ingot/issues/185): `ingot setup` and the first-run hint
- [ING-92 (#186)](https://github.com/romulofebasi/ingot/issues/186): `ingot new`
- [ING-93 (#187)](https://github.com/romulofebasi/ingot/issues/187): localisation infrastructure, error codes, en-US and pt-BR
- [ING-94 (#188)](https://github.com/romulofebasi/ingot/issues/188): zh-CN and ja-JP
