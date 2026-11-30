# Manifest reference: `ingot.toml`

Every Ingot package has an `ingot.toml` at its repository root. The same file describes
an application that only consumes packages.

```toml
#:schema https://raw.githubusercontent.com/romulofebasi/ingot/main/schemas/ingot.toml.schema.json

[package]
name        = "money-java"
module      = "com.acme.money"
java        = "25"
description = "Money and currency arithmetic."
license     = "Apache-2.0"
provides    = ["maven:com.acme:money"]

[dependencies]
"github.com/acme/decimal-java" = "0.9.0"
"maven:org.slf4j:slf4j-api"    = "2.0.16"

[dev-dependencies]
"maven:org.junit.jupiter:junit-jupiter" = "5.11.4"
```

A package has **no version field**. Its versions are its git tags.

The first line points schema-aware editors at
[`schemas/ingot.toml.schema.json`](../schemas/ingot.toml.schema.json), which gives
completion, hover documentation and validation for every key below. `ingot init`
writes it. See [IDE integration](ide-integration.md#tier-1-editing-ingottoml) for editor
setup.

## `[package]`

| Key | Required | Meaning |
| :-- | :-- | :-- |
| `name` | yes | Short name: lowercase letters, digits and `-`, starting with a letter. Used for display and generated project names. |
| `module` | no | JPMS module name (or `Automatic-Module-Name`), for example `com.acme.money`. |
| `java` | no | Java release the package targets, as `javac --release`. Default `25`. |
| `description` | no | One sentence. |
| `license` | no | SPDX expression. |
| `transport` | no | Where this project may read its locked sources from besides git: `git` (default), `vendor` ([vendoring](vendor.md)) or `import` ([trusted export](trusted-export.md)). An explicit opt-in, so switching a project to vendored sources is a visible manifest change. Read from the root manifest only. |
| `provides` | no | Maven coordinates (`maven:group:artifact`) this package replaces in a consumer's graph. Use it for a fork or for the source of a published artifact. See [Forks and `provides`](#forks-and-provides). |

Unknown keys are errors, so a typo never becomes a silently ignored setting.

## `[dependencies]` and `[dev-dependencies]`

`[dev-dependencies]` are used to compile and run the package's own tests. They are not
inherited by consumers.

A key is either a **package path** or a **Maven coordinate**.

### Package paths

A path is a host followed by at least two segments: `github.com/acme/money-java`,
`gitlab.com/group/sub/lib`, `git.example.com/team/lib`. The default git URL is
`https://<path>.git`.

| Value | Meaning |
| :-- | :-- |
| `"1.4.0"` | Minimum version 1.4.0 within major 1. The build uses the highest minimum anyone in the graph requires. |
| `{ version = "1.4.0" }` | Same as above. |
| `{ tag = "v1.4.0" }` | Same requirement, spelled as the tag. The tag must be a semver tag. |
| `{ rev = "a91f3c0e..." }` | A full 40 or 64 character commit, reachable from a branch or tag of that repository; a commit that only a fork holds is refused, even when the host serves it through this URL. Only allowed in the root manifest, for validating an unreleased change; replace it with a version before release. |
| `{ version = "1.4.0", git = "git@github.com:acme/money-java.git" }` | Override the URL. Any key also accepts `git`. |

Versions are written without the `v`; tags are `vMAJOR.MINOR.PATCH` with an optional
pre-release (`v1.5.0-rc.1`). A pre-release is only selected when a manifest asks for it
explicitly.

To use SSH for every GitHub repository instead of HTTPS, configure git once; Ingot uses
your git configuration unchanged:

```console
$ git config --global url."git@github.com:".insteadOf "https://github.com/"
```

### Maven coordinates

`"maven:group:artifact" = "version"` declares a published artifact. Ingot records it in
the model and hands it to Gradle or Maven, which resolve it with their usual
repositories. The version is passed as written, so a range or a BOM-managed version
follows the host tool's rules.

### Forks and `provides`

When a package selected in the build list lists a coordinate in `provides`, every
`maven:` dependency on that coordinate in the graph, from the root or from any package and
with any version, is satisfied by the package instead. The coordinate is no longer handed
to the host build tool, so the fork and the published artifact never share a class path.
Bridges substitute the coordinate by the package's source project.

Resolution fails with an error that names the packages involved when two packages of the
build list provide the same coordinate, or when a package provides a coordinate that its
own `[dependencies]` also require. `provides` of the root manifest has no effect on the
root's own build; it applies when the package is consumed by another project.

## The TOML subset

The parser implements the part of TOML that manifests need and rejects everything
else with a clear error: tables, arrays of tables, basic and literal strings, integers,
booleans, arrays, inline tables and comments. Dates, floats, multi-line strings and
dotted keys are not accepted. The `#:schema` line is an ordinary comment.

Errors point at the exact place:

```text
ingot.toml:7:31: expected a string, an inline table or a version, found an array
```
