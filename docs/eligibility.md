# Which libraries Ingot can build

Ingot never runs a library's build. It compiles a git package itself, with one fixed recipe:
the `.java` files of `src/main/java` at one `--release`, the files of `src/main/resources`
copied unchanged, the dependencies and annotation processors its `ingot.toml` lists, and
nothing else ([standalone layout](standalone.md#layout), [binary mode](gradle-plugin.md#binary-mode)).
So whether a library can be an Ingot package depends on its shape, not on whether it builds
with Gradle or Maven. This page says which shapes work, and a corpus of real libraries, built
from git every week, backs each claim.

## What every library needs first

Ingot reads `ingot.toml` from the package's own git tree at the locked commit, and its
versions are tags `vMAJOR.MINOR.PATCH` (or `<subdir>/vMAJOR.MINOR.PATCH`)
([manifest](manifest.md)). No library of the corpus has either upstream: their tags are
`rel/commons-cli-1.9.0`, `gson-parent-2.13.1`, `v_2.0.16` and so on. Before anything below
applies, someone commits an `ingot.toml` and pushes a semver tag: the maintainer upstream, or
you in a fork (with `provides` naming the published coordinate, [forks](manifest.md#forks-and-provides)).
A consumer cannot supply the manifest itself yet ([ING-112](https://github.com/romulofebasi/ingot/issues/217)).

## The matrix

| Outcome | Meaning |
| :-- | :-- |
| **Works** | The upstream tree at the tag compiles and runs once `ingot.toml` is added. No file of the library changes |
| **Works with adaptation** | It also needs a change to the library's files, recorded as a plain diff: a generated source committed, a file moved |
| **Not supported** | Ingot cannot build it without running the library's build |

| Shape | Outcome | What it takes | Corpus entries |
| :-- | :-- | :-- | :-- |
| Single module in `src/main/java`, no dependencies | Works | `ingot.toml` with `java` set to the library's release; `module` for its `Automatic-Module-Name` | [commons-cli](../corpus/commons-cli) |
| Maven dependencies | Works | Each one as `"maven:group:artifact" = "<exact version>"`, with the [kind](manifest.md#dependency-kinds) of its Maven scope: `provided`, or an `<optional>` jar of annotations only, is `compile-only`; another `<optional>` is `optional = true` | [commons-text](../corpus/commons-text), [jimfs](../corpus/jimfs), [slf4j-simple](../corpus/slf4j-simple), [gson](../corpus/gson) |
| One module of a multi-module repository | Works | `ingot.toml` in the module's directory, tags `<dir>/vX.Y.Z`, and `path = "<dir>"` in the consumer ([subdirectories](manifest.md#packages-in-subdirectories)). The module may depend only on published artifacts or other Ingot packages, not on a sibling module that is not one | [jimfs](../corpus/jimfs), [slf4j-simple](../corpus/slf4j-simple), [gson](../corpus/gson) |
| Annotation processors in the library's own build | Works | The processors under `[build] annotation-processors`, and `[allow-processors]` in the consumer's root manifest ([processors](manifest.md#annotation-processors)) | [jimfs](../corpus/jimfs) (AutoService) |
| Resources and service files in `src/main/resources`, or written by a processor | Works | Nothing: resources are copied unchanged, and files a processor writes go into the jar | [slf4j-simple](../corpus/slf4j-simple), [jimfs](../corpus/jimfs) |
| `module-info.java` in `src/main/java` | Works | `java = "9"` or newer: the descriptor and the classes are compiled at one release, so a library that targets Java 8 for its classes targets 9 as a package. The consumer reads the descriptor from the jar: a named, explicit module | [gson](../corpus/gson) |
| `module-info.java` outside `src/main/java`, for a multi-release jar (`src/main/java9`, `src/java9/java`), consumed on the class path | Works (automatic module, upstream descriptor dropped) | Nothing: Ingot ignores the descriptor, and the jar is an automatic module named by `module` | [slf4j-simple](../corpus/slf4j-simple) |
| The same, with the library's own descriptor in the jar | Works with adaptation | Move the descriptor into `src/main/java` and set `java = "9"` | [jspecify](../corpus/jspecify) |
| Sources a build step generates (templates, version classes, code generators) | Works with adaptation | Commit the generated source, as the build would write it | [gson](../corpus/gson) (`GsonBuildConfig`) |
| Kotlin sources | Not supported | Ingot compiles Java only, so the build fails before anything compiles and names the package and its `.kt` files ([below](#a-package-with-nothing-to-build)). Scala and Groovy sources fail the same way, by the same rule (Ingot's tests check them; the corpus checks Kotlin only) | [picnic](../corpus/picnic) |

### A package with nothing to build

Before a package compiles, Ingot checks that it has something its recipe builds: a `.java`
file in `src/main/java`, or resources in `src/main/resources` and no other sources (a package of
resources only is valid). A package whose `src/main/java` holds no Java fails the build when it
has sources Ingot does not compile in a source root `src/<set>/<language>` (`java`, `kotlin`,
`scala` or `groovy`): `.kt`, `.scala` or `.groovy` files, or `.java` files of another set such
as `src/java9/java`; or when it has nothing at all. The error names the package and what it holds
instead:

```console
error: example.com/corpus/picnic/picnic 0.7.0 has no Java sources in src/main/java, the only directory Ingot compiles; it has 6 .kt files in src/commonMain/kotlin. Ingot compiles Java only and never runs a library's build, so its jar would be empty (https://github.com/romulofebasi/ingot/blob/main/docs/eligibility.md)
```

Without the check, such a package compiled into an empty jar and the consumer failed with
`package ... does not exist`. The check runs wherever packages compile: `ingot build`, `run`,
`test` and `package` (for git packages and for your own packages, where tests alone also count),
the Gradle plugin in both modes, and the Maven extension. Only those source roots are read, so
files elsewhere (`examples/`, `buildSrc/`, `scripts/`, `docs/`) never fail a package; test sets
(`src/test`, `src/jvmTest`), hidden directories, `node_modules` and directories of other packages
(with their own `ingot.toml`) are skipped, links are not followed, and a source root is read 64
levels deep at most. A `src/main/java` that is a link fails with a message that says so.

Each claim is checked by the [Compatibility corpus workflow](https://github.com/romulofebasi/ingot/actions/workflows/corpus.yml),
whose job for each library carries the entry's name. An entry passes only when it reaches the
claimed outcome, so a library that stops building, or a "not supported" one that starts to
build, fails the job and this page is updated.

Not covered by the corpus yet, so not claimed either way: Java sources outside
`src/main/java`, multi-release classes other than the module descriptor, resource filtering,
Java with JNI or other native code, and the Maven bridge (which compiles packages with your
Maven plugins instead of Ingot's recipe).

## Known limits

| Limit | Issue |
| :-- | :-- |
| A library without `ingot.toml` and semver tags needs a commit upstream or a fork; a consumer cannot supply the manifest | [ING-112](https://github.com/romulofebasi/ingot/issues/217) |
| In standalone mode, your own package cannot have a `module-info.java` yet: `ingot build` fails with `file should be on source path`. Git packages with one compile | [ING-110](https://github.com/romulofebasi/ingot/issues/215) |

## The corpus

Each library is pinned by its upstream tag and the commit the tag must point to, in
`corpus/<name>/`:

| File | Content |
| :-- | :-- |
| `entry.env` | Upstream repository, tag, commit, subdirectory, version, claimed outcome, the line the smoke must print; for "not supported", the step and the error expected |
| `ingot.toml` | The manifest added at the package root |
| `adapt.patch` | The adaptation, if any: a plain diff |
| `consumer/` | A consumer: `ingot.toml` and one class that compiles against the library and makes one call |

| Entry | Library | Shape | Outcome | Adaptation |
| :-- | :-- | :-- | :-- | :-- |
| [commons-cli](../corpus/commons-cli) | Apache Commons CLI 1.9.0, Apache-2.0 | Single module, no dependencies | Works | None |
| [commons-text](../corpus/commons-text) | Apache Commons Text 1.12.0, Apache-2.0 | Maven dependency (commons-lang3) | Works | None |
| [jimfs](../corpus/jimfs) | Jimfs 1.3.0, Apache-2.0 | Subdirectory `jimfs`, Maven dependencies, AutoService processor writing a service file | Works | None |
| [slf4j-simple](../corpus/slf4j-simple) | SLF4J Simple 2.0.16, MIT | Subdirectory `slf4j-simple`, Maven dependency, service file in resources, descriptor in `src/main/java9` | Works (automatic module, upstream descriptor dropped) | None |
| [gson](../corpus/gson) | Gson 2.13.1, Apache-2.0 | Subdirectory `gson`, `module-info.java`, a source generated from a template | Works with adaptation | `GsonBuildConfig.java` committed, with a change notice; `java = "9"` |
| [jspecify](../corpus/jspecify) | JSpecify 1.0.0, Apache-2.0 | JPMS module with its descriptor in `src/java9/java` | Works with adaptation | Descriptor moved into `src/main/java`; `java = "9"` |
| [picnic](../corpus/picnic) | Picnic 0.7.0, Apache-2.0 | Kotlin sources | Not supported | None possible without the Kotlin compiler |

`scripts/corpus.sh corpus/<name>` runs one entry with the `ingot` of this checkout
(`./gradlew :ingot-cli:installDist` first, or `INGOT=<path>`). For each entry it:

1. **fetch**: checks that the tag still points to the pinned commit and fetches that commit
   alone;
2. **adapt**: commits the upstream tree, then `ingot.toml` and `adapt.patch`, in a throwaway
   local repository, and tags it: the commit a maintainer or a fork would add;
3. **lock**, **build**, **smoke**: `ingot lock`, `ingot build` and `ingot run` in the consumer,
   whose last line must be the expected one.

A failure names the library and the step (`corpus: gson: step build failed: ...`). Each entry
runs in its own process with `set -eu`, so any failing command stops it; a failure of fetch or
adapt never counts as an expected "not supported". `scripts/corpus-selftest.sh` checks these
failure paths offline, and the workflow runs it first.

To add a library, add a directory with the four parts above and its name to the matrix of
`.github/workflows/corpus.yml`, then a row here. Prefer a small, stable library with a
permissive license and clear release tags, and a shape the corpus does not cover yet.
