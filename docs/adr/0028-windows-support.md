# ADR 0028: Windows support

## Status

Accepted (2026-12-05). Implemented by ING-65 (core and bridges, #136) and ING-66 (Windows CLI,
shipped in v0.11.1). Amended by ING-88 (2026-12-05): the DOS read-only mark on Windows
([amendment](#amendment-ing-88-2026-12-05)).

## Date

2026-12-04, accepted 2026-12-05

## Context

Release archives are built for macOS (arm64, x64) and Linux (x64, arm64) only
([native-image.md](../native-image.md#platforms)), and every CI job runs on Ubuntu. Windows was never
excluded by a decision; it was simply not built or tested.

Leaving it out has become a real gap:

- **The bridges already reach Windows.** Since v0.9.0 the Gradle plugin and the Maven extension are on
  Maven Central. Each one carries `ingot-core` inside it, so a Windows developer who adds the plugin
  runs resolution, locking, the store and the output cache on Windows today, in code that no test
  has exercised there.
- **Windows is a large share of Java developers**, and most of them use Gradle or Maven from
  IntelliJ. A 1.0 that silently works only on POSIX systems would break the "drop-in" promise.
- **The core has Windows branches nobody runs.** The core already has code for Windows:
  - a git executable must be a `.exe` ([security.md](../security.md#the-git-binary));
  - names that fold into one are refused;
  - permission checks are skipped where the `posix` attribute view is absent.

  None of it runs in CI.

What a user needs depends on the mode ([ADR-0009](0009-usage-modes.md)):

| Mode | Needs on the machine | Needs the `ingot` CLI |
| :-- | :-- | :-- |
| Gradle (hybrid) | git 2.30+, a JDK 25 for the Gradle daemon | No: the plugin locks during the build |
| Maven (bridge) | git 2.30+, Maven 3.9+ on JDK 25 | No: the extension locks during the build |
| Standalone | git 2.30+, a JDK 25 to compile | Yes |

The CLI adds everything outside a build: `init`, `outdated`, `update`, `why`, `sbom`, `licenses`,
`release`, `api-diff`, `vendor`, `store`, `lsp` and `ide sync`.

So Windows support has two layers:
1. the core and the bridges must be correct on Windows, which matters most and is needed first;
2. a Windows CLI distribution, which is convenient and comes second.

Windows-specific hazards for this codebase:

| Area | Hazard |
| :-- | :-- |
| Permissions | No POSIX modes. Owner-only temporary directories (verify-tag isolation, exports) need an ACL that grants only the current user. |
| Names | `CON`, `NUL`, `AUX`, `COM1`-`COM9`, `LPT1`-`LPT9` with any extension, trailing dots and spaces, `:` (alternate data streams), 8.3 short names, and case folding all make a tree path ambiguous or unwritable. |
| Path length | Store and cache paths under `%USERPROFILE%\.ingot` can pass 260 characters. |
| Links | Hard links work on NTFS, not on FAT or exFAT; symbolic links need a privilege; ReFS supports block cloning. |
| Locks | Antivirus scanners and open jars (the Gradle daemon, the IDE) make deletes and renames fail transiently, which affects atomic moves and `store prune`. |
| Line endings | `core.autocrlf` must never change hashed content. Trees come from git objects, so this has to be shown by a test, not assumed. |
| Processes | Git for Windows, its bundled `gpg` and the Windows OpenSSH `ssh-keygen`; killing a process tree on timeout; finding `java.exe` for the JVM hand-off. |
| Native image | GraalVM needs the MSVC toolchain; Windows arm64 is not a GraalVM native image target. |

## Decision

1. **Windows x64 is a supported platform for 1.0.** Support means three things:
   - the core, the Gradle plugin and the Maven extension pass their tests on Windows;
   - a native `ingot.exe` ships with every release;
   - the docs state what is supported and what is not.
2. **Test first, then ship.** A Windows CI job runs the core, `ingot-build`, the Gradle plugin and
   the Maven extension tests on `windows-latest`. It runs on every pull request that touches those
   modules, and nightly. It becomes a required check once it is green.
3. **Make tree paths safe on Windows.** `SafeTree` refuses, on every operating system, any name that
   Windows cannot represent faithfully. The refusal is the same everywhere: a package must not
   resolve on one system and fail on another, and a lock must mean the same thing on all of them.
   Those names are reserved device names, trailing dots or spaces, `:`, the characters NTFS
   forbids, and names in the form of an 8.3 short name (`GIT~1`), which Windows may resolve to
   another file. **This is a breaking change:** a package whose tree holds such a name (`aux.c`,
   `con.go`, a file name with `:`) resolves before the release that ships it and fails after the
   upgrade, also when `ingot.lock` already pins it. It is intended, and there is no override: the
   error names the rule and this ADR, and the release notes list it.
4. **Make private directories private on Windows.** Where the `posix` view is absent, owner-only
   directories get an ACL that grants only the current user. The checks that today skip a
   non-POSIX file system verify the owner through `AclFileAttributeView` instead.
5. **Long paths.** The store keeps its relative paths short. On Windows git runs with
   `core.longpaths=true` through `GitRunner`. Ingot documents `HKLM\...\LongPathsEnabled` and
   checks for it.
6. **Transient file locks.** Deletes and renames under `INGOT_HOME` retry with a short backoff and
   then fail with a message that names the file and the likely holder. Ingot never fails silently,
   and never leaves a half-written entry visible.
7. **Store link mode on Windows.** The default is `hardlink` on NTFS and `copy` elsewhere, with
   `INGOT_STORE_LINK` honoured. Block cloning on ReFS is a later optimization.
8. **Distribution.**
   - Every release attaches `ingot-<version>-windows-x64.zip` (`ingot.exe` and `lib/`), listed in
     `SHA256SUMS`.
   - `scripts/install.ps1` mirrors `install.sh`: it verifies the checksum and installs to
     `%LOCALAPPDATA%\Programs\ingot`.
   - A Scoop manifest is rendered with each release, like the Homebrew formula.
   - winget follows once the repository is public.
   - Windows arm64 uses the x64 binary under emulation until GraalVM supports it.
9. **No new prerequisites.** Ingot needs git and a JDK, as on other systems. It never installs
   them itself. `ingot doctor` ([ADR-0029](0029-guided-adoption.md)) reports what is missing.

## Amendment (ING-88, 2026-12-05)

**Context.** Since ING-65 entries, tree files and compiled outputs were writable on Windows, which
has no POSIX modes, and `auto` hard-links on NTFS, so a tool writing to a tree file changed the
store entry and every tree linked to it ([#171](https://github.com/romulofebasi/ingot/issues/171)).
The DOS read-only attribute stops such writes, but on NTFS it belongs to the file record and so is
shared by every hard link, and Windows also refuses to delete a marked file or rename over one.

**Decision.** Rômulo decided on 2026-12-05 to mark them read-only on Windows and accept the cost
(option 3 of #171):

1. Where the `dos` view exists and the `posix` view does not, Ingot sets the DOS read-only mark on
   every store entry, every tree file and every file of a compiled output, right after writing it
   and before it is renamed into view. Where POSIX modes exist nothing changes. Marking is best
   effort: a volume that refuses the attribute (some NAS, SMB or WebDAV drives) keeps working as
   before, with one warning per process.
2. Every delete or replace path that may meet a marked file clears the mark on that file only, and
   only when Ingot owns it: inside `INGOT_HOME` or a project directory Ingot writes, not itself a
   link, and with its directory still inside once links and junctions are resolved. Before
   clearing, Ingot finds the store entry of a tree file's content; after the delete, whether it
   succeeded or not, it marks that entry again, which marks every other link of the record. A
   failed delete puts the mark back on the file. Java cannot read a link count on Windows without
   native code, so the entry is marked again in every case. The exact algorithm is in
   [store.md](../store.md#the-read-only-mark-on-windows).
3. Hard links on NTFS stay the default (decision 7). Copy mode keeps a mark per file.
4. `--verify` and the verification records are unchanged. The mark stops accidental writes; it does
   not stop a user, a process or an administrator that clears it on purpose.
5. A file Ingot copies out of `INGOT_HOME` into a user's directory (the `lib/` of a standalone
   distribution) has the mark removed, since `Files.copy` carries DOS attributes on Windows.

**Consequences.** Trees behave as on POSIX systems and as the docs say. Deleting
`%USERPROFILE%\.ingot` in Explorer asks about each file; `Remove-Item -Recurse -Force` or
`ingot store prune` do not. For the duration of one delete the other links of a record are
writable, and a tree linked to an old copy of an entry Ingot has since written again loses its mark
when it is removed; `--verify` reports such a tree. Tests run the rule against a fake disk on every
system and against NTFS in the Windows job.

## Consequences

### Positive

- The bridges already published to Central become safe to recommend on Windows.
- Tree-name rules become portable, so a lock written on Linux behaves the same on Windows and macOS.

### Negative

- CI time grows: Windows runners are slower and the Gradle TestKit tests are heavy there.
- Some packages that resolve today will be refused, if their trees contain names Windows cannot
  hold (`aux.c`, `con.go`, `:` in a file name, `GIT~1`). This is a deliberate breaking change
  before 1.0, the error names the rule and this ADR, and the release notes say so.

### Risks

- **Flaky tests from file locking on Windows runners.** Mitigation: retries live in production code
  and are covered by tests, and the job stays non-blocking until it has been green for a week.
- **The GraalVM Windows build is fragile** because of MSVC setup. Mitigation: it runs in the same
  native workflow as the other platforms, and the release fails as a whole if any archive is
  missing, as today.

## Alternatives Considered

- **Bridges only, no Windows CLI.** Rejected. Standalone mode and the everyday CLI commands
  (`outdated`, `why`, `sbom`, `release`) would be POSIX-only, and Windows users would get a
  second-class product.
- **The JVM distribution only, without a native binary.** Kept as a fallback: `installDist`
  already writes `bin/ingot.bat`. A native binary matches the other platforms and starts in
  milliseconds.
- **WSL as the answer.** Rejected. IDEs and builds run on the Windows side, so the bridges have to
  work natively anyway.

## References

- [ADR-0009](0009-usage-modes.md), [ADR-0029](0029-guided-adoption.md),
  [native-image.md](../native-image.md), [security.md](../security.md), [store.md](../store.md)
- ING-65 (Windows CI and core fixes), ING-66 (Windows CLI distribution)
