# ADR 0029: Guided adoption with `ingot init` and `ingot doctor`

## Status

Proposed

## Date

2026-12-04

## Context

Today `ingot init` writes a bare `ingot.toml` with commented examples
([commands.md](../commands.md#declare-and-lock)). Adopting Ingot in an existing Gradle or Maven project
then takes several manual steps:

1. Choose a mode ([first-use guide](../first-use.md)).
2. Add the settings plugin (and `mavenCentral()` in `pluginManagement`, while the Plugin Portal review
   is pending) or `.mvn/extensions.xml`.
3. Copy the package name, the module and the Java release from the build.
4. Check that git, the JDK and the build tool meet the requirements.
5. Run the first lock.

Each step is simple, but together they are where people give up. The facts the steps need are
already in the build files: `settings.gradle(.kts)` and `build.gradle(.kts)`, `pom.xml` and
`.mvn/`, the toolchain or `maven.compiler.release`.

Two existing patterns guide the design:

- **Manifests are data, not scripts** ([ADR-0014](0014-toml-manifests.md)). Ingot must never run
  the project's build to learn about it.
- **Integrations never re-resolve** ([ADR-0006](0006-ingot-model-integration-contract.md)). Adoption may edit
  build files, but it never re-implements Gradle or Maven.

## Decision

1. **`ingot init` detects the build and proposes the whole setup.** Detection is by files only,
   never by running the build:

   | Found | Mode | Files written or edited |
   | :-- | :-- | :-- |
   | `settings.gradle.kts` or `build.gradle.kts` | Gradle, hybrid | `ingot.toml`; `settings.gradle.kts` gets the plugin, and `pluginManagement` gets `mavenCentral()` while needed |
   | `settings.gradle` or `build.gradle` (Groovy) | Gradle, hybrid | The same, in Groovy syntax |
   | `pom.xml` | Maven, bridge | `ingot.toml`; `.mvn/extensions.xml` created or merged |
   | Neither, with `src/main/java` | Standalone | `ingot.toml` with `[build]` defaults |
   | Neither | Library or empty | `ingot.toml` |

   - The package name, module and Java release come from the build files when they are stated
     literally. Examples: `rootProject.name`, a `java { toolchain { languageVersion = ... } }`
     literal, `<artifactId>`, `<maven.compiler.release>`.
   - Anything computed is left for the user, marked in the output and never guessed.
   - Multi-project builds (Gradle `include`, Maven `<modules>`) become an Ingot workspace. Its
     members are listed, and the user confirms them.
2. **Dry run by default.**
   - `ingot init` prints a unified diff of every file it would write or edit, and a one-line
     summary per file.
   - `ingot init --yes` applies it.
   - `--mode gradle|maven|standalone` overrides the detection.
   - Re-running is idempotent: a project already set up reports "nothing to change".
3. **Edits are minimal and refuse what they cannot parse.**
   - Build files are edited textually, at known anchors: the `plugins {}` block of the settings
     file, the `<extensions>` element.
   - When a file does not have the expected shape (generated code, a computed plugins block, an
     unusual layout), `init` does not edit it. It prints the exact snippet to add and where.
   - It never removes or reorders existing lines, and never touches dependencies in
     `build.gradle(.kts)` or `pom.xml`.
4. **Migration hints, not migrations.**
   - `init` recognises dependencies that are already git-shaped: JitPack coordinates
     (`com.github.<owner>:<repo>:<tag>`) and Gradle `sourceControl { gitRepository(...) }`.
   - For each one it prints the equivalent `ingot.toml` line and the build file change, without
     applying it.
   - An automatic `--migrate` is a follow-up, once the hints have been seen on real projects.
5. **`ingot doctor` checks the machine and the project.**
   - It is read-only and offline by default. Each check reports `ok`, `warn` or `fail` with the
     reason and the fix:
     - git version and which git runs (the macOS shim, `INGOT_GIT`);
     - a JDK 25 for the mode, and the Gradle or Maven version;
     - `INGOT_HOME`: writable, its file system and link mode, free space, and on Windows long paths;
     - the lock against the manifest;
     - the trust policy: tools present for the signature kinds in use (`ssh-keygen`, `gpg`).
   - `--online` adds one `git ls-remote` per distinct host in the manifest. That shows whether
     the existing credentials reach each host, and never prints a URL with credentials.
   - `init` ends by running the offline doctor, so first-time users learn about a missing JDK 25
     before their first build fails.
6. **Nothing is installed.** Neither command downloads or installs git, a JDK, Gradle or Maven.
   They say what is missing and link to the install guide.

## Consequences

### Positive

- Adoption becomes "install, `ingot init`, read the diff, `ingot init --yes`, build", in every mode.
- Support questions get a common first answer: the `ingot doctor` output.

### Negative

- Textual edits of build files have to be maintained against new Gradle and Maven conventions.
- Not every project can be set up automatically. Projects with computed settings get printed
  snippets instead.

### Risks

- **Corrupting a build file.** Mitigation:
  - dry run by default and refusal on any unexpected shape;
  - edits applied through a temporary file and an atomic move;
  - tests on a corpus of real `settings.gradle.kts`, `settings.gradle` and `pom.xml` layouts;
  - `ingot init --yes` refuses to edit a tracked file with uncommitted changes, unless `--force`.

## Alternatives Considered

- **A Gradle init script or a Maven plugin goal that sets Ingot up.** Rejected as the main path.
  It needs the build to run first, which fails on a project that does not build yet. It also has
  no answer for standalone projects. It may still be offered later as a convenience.
- **Running the build to read the model (Gradle tooling API, Maven model builder).** Rejected. It
  is slow and needs the right JDK before setup, and it runs build logic, against ADR-0014.
- **Templates only (`ingot new`).** Not enough. Most adopters already have a project.

## References

- [ADR-0006](0006-ingot-model-integration-contract.md), [ADR-0009](0009-usage-modes.md),
  [ADR-0014](0014-toml-manifests.md), [ADR-0028](0028-windows-support.md)
- [first-use.md](../first-use.md), [commands.md](../commands.md)
- ING-67 (`ingot init` detects and configures), ING-68 (`ingot doctor`), ING-69 (migration from JitPack and Gradle source dependencies)
