# ADR 0021: Verified semantic versioning at release

## Status

Accepted (2026-12-03, ING-51), with the adjustments below.

## Date

2026-11-30

## Context

Minimal version selection (ADR-0003) assumes that a minor or patch release is compatible. On the JVM that assumption fails often: libraries remove or change public members in minor releases, and consumers find out at link time. The lockfile guarantees the same code, not compatible code. Tools such as japicmp and cargo-semver-checks show that a binary API comparison catches most breaks mechanically.

## Decision

1. Ingot extracts the public API of a package from its compiled classes: public and protected types and members, signatures, modifiers, inheritance and module exports. The extraction uses only the JDK (class files read through the JDK's class-file API), keeping ADR-0005.
2. `ingot release` compares the API of the working tree with the latest release tag of the package and classifies the change: removal or incompatible change is major, addition is minor, no API change is patch.
3. A tag whose version does not match the classification is refused. An override exists for documented exceptions; its reason is recorded in the tag message, so consumers can see it.
4. `ingot api-diff <from> <to>` exposes the same comparison for reviews, update pull requests (ING-41) and agents (ADR-0024).
5. Behavioral compatibility is out of scope: only what the compiler and linker can see.

### Adjustments (2026-12-03, ING-51)

The implementation ([docs/release.md](../release.md)) settles what the decision left open:

6. Both sides are built, never taken from a build directory: the files of each commit's
   package or workspace are written as the commit holds them (`git ls-tree` and
   `git cat-file --batch` through `GitRunner`, no `.gitattributes` applied, unlike `git archive`)
   and built by the standalone build (ING-16) with its one recipe, git packages from the output
   cache (ING-32) and Maven artifacts from `ingot-maven-resolver`. Another commit is built with the
   lock it holds (`--locked`, never resolved again), and runs only the annotation processors the
   working tree allows or declares (ADR-0020), never those its own manifest adds; its processor
   jars must be pinned by the working tree's lock, and its `[maven-repositories]` must be the
   working tree's, so it can neither fetch from elsewhere nor redirect a repository id and its
   credentials. `ingot release`
   compares the last release tag with `HEAD`, not with the working tree: it refuses a tree with
   uncommitted or untracked changes, so `HEAD` is the working tree and exactly what the tag
   names. A project that only builds with Gradle or Maven compares jars it built itself with
   `ingot api-diff <old.jar> <new.jar>`.
7. The classification is a table of 34 rules ([rules](../release.md#rules)), each citing the
   Java Language Specification, chapter 13 (and 11.2, 8.4.1). Removals and incompatible changes
   are major, additions are minor. Changes that break only recompilation (generic signatures, a
   new abstract method, removed varargs, record components, checked exceptions in `throws`) are
   major too: consumers recompile. A new permitted subtype of a sealed type is minor, like a new
   enum constant. Annotations and method bodies are not part of the API model.
8. The last release is the highest `<prefix>vX.Y.Z` tag reachable from `HEAD`, pre-releases
   ignored, with the prefix of ADR-0016 for packages in subdirectories and workspace members.
   Without one, the first release is `0.1.0` (or the level given, from `0.0.0`) and nothing is
   compared.
9. Versions below 1.0.0 follow the same rule: MVS treats `0.x` as one major (ADR-0003), so a
   breaking change in `0.x` needs `1.0.0` or an override.
10. A level higher than required is accepted; a lower one is refused unless
   `--override "<reason>"` is given, and the reason, the required level and the diff are
   written into the annotated tag's message. An override that is not needed is a usage error,
   so no tag carries a reason for nothing.
11. `ingot release` is a dry run unless `--yes` (or `--tag`) is given, and never pushes: it
   prints `git push origin <tag>`. `--sign` creates the tag with `git tag -s` and the signing
   key the user's git configures; verifying signatures and the trust policy are ADR-0022
   (ING-50).
12. `ingot api-diff --json` prints `ingot.api-diff/1` (`schemas/ingot.api-diff-1.schema.json`).
13. Both commands compile, so the native CLI hands them to a JVM like `ingot build`
   ([native image](../native-image.md#what-runs-native-what-runs-on-a-jvm)). The API model
   itself (`br.com.febasi.ingot.api` in the core) needs only `java.lang.classfile`.

## Consequences

### Positive

- MVS rests on a checked contract instead of trust.
- Update pull requests show exactly what changed in the API.

### Negative

- Releasing requires compiled classes, so a release builds the package first.

### Risks

- False positives on unusual bytecode. Mitigation: the override with a recorded reason, and tests over real libraries before enforcement becomes the default.

## Alternatives Considered

- Trust maintainers: the status quo that breaks consumers.
- Source-level comparison: misses binary breaks and needs a parser for every language on the JVM.

## References

- Tracking: [ING-51](https://github.com/romulofebasi/ingot/issues/96), [ING-41](https://github.com/romulofebasi/ingot/issues/65)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
