# SBOM and licenses

`ingot sbom` writes a software bill of materials of `ingot.lock`, and `ingot licenses` reports
the license of every locked component and checks it against a policy in CI
([ADR-0023](adr/0023-sbom-and-license-policy.md)). Both come from the record that already secures
the build: the lock's commits, content hashes and SHA-256s, not a separate scan.

```console
$ ingot sbom > sbom.cdx.json                       # CycloneDX 1.6 JSON
$ ingot sbom --format spdx --output sbom.spdx.json # SPDX 2.3 JSON
$ ingot licenses                                   # a table
$ ingot licenses --policy license-policy.toml      # exits with 3 on a violation
$ ingot licenses --json                            # ingot.licenses/1
```

## What is read, and what is not

| Input | Where | Verified by the lock |
| :-- | :-- | :-- |
| The build list | `ingot.lock`: `[[package]]`, `[[maven]]`, `[[processor]]` | Yes |
| Dependency kinds and git licenses | Each package's `ingot.toml` at its locked commit; the root's `ingot.toml` | Yes: the tree matches its content hash |
| Maven licenses | POMs in local caches: `$INGOT_HOME/maven/repository`, then `INGOT_MAVEN_REPO` (default `~/.m2/repository`), then Gradle's module cache (`GRADLE_USER_HOME`, default `~/.gradle`) | **No**: the lock pins the jar, not the POM |

Neither command contacts a git host or a Maven repository by default. The lock must be up to
date with `ingot.toml` and the cache must hold every locked commit, as on the
[fast path](lockfile.md#the-fast-path); otherwise the command fails and says to run `ingot lock`
or `ingot fetch`. `--refresh` reads the git hosts instead (as `ingot lock --locked --refresh`, and
writes nothing).

`--refresh` never downloads POMs: the Maven repository client is ingot-maven-resolver, which the
native CLI does not include ([native image](native-image.md)). A POM is in a local cache after
any standalone build (`ingot build`), Maven or Gradle build of the project. A component whose POM
is missing is reported with no license and says so.

## Components

| Component | CycloneDX | SPDX |
| :-- | :-- | :-- |
| The project | `metadata.component`, `bom-ref` `ingot:root`, with the root manifest's `license` | `SPDXRef-Package-root`, described by the document |
| A git package | `library` with its purl, the content hash as a `SHA-256` hash, the source as a `vcs` reference, properties `ingot:commit`, `ingot:content-hash`, `ingot:tag`, `ingot:subdir` | `downloadLocation` `git+<source>@<commit>[#subdir]`, the content hash as a `SHA256` checksum, `sourceInfo` with commit, tag and hash, the purl as an external reference |
| A Maven artifact of `[[maven]]` | `library` with its purl and the file's `SHA-256`, property `ingot:maven-scope` | The purl and a `SHA256` checksum |
| A processor jar of `[[processor]]` | As a Maven artifact, scope `excluded`, property `ingot:processor-of` (a package path, or `.` for the root) | `BUILD_TOOL_OF` the package |
| A `maven:` dependency the lock does not pin | `library` with the declared version, no hash, property `ingot:kind` `maven-declared` | The same, with a comment saying it is not pinned |

Every component also has `ingot:kind` (`git`, `maven`, `maven-declared`), `ingot:license-source`
and `ingot:license-status`. The document records the lock's `inputs` and `maven-inputs` digests
as metadata properties.

The content hash is Ingot's hash of the package tree ([the content hash](lockfile.md#the-content-hash)),
not of an archive: anyone can recompute it from the commit with the documented algorithm, but a
tool that hashes a downloaded tarball gets another value.

### Package URLs

| Package | purl |
| :-- | :-- |
| `github.com/acme/money-java` 1.4.2 | `pkg:github/acme/money-java@1.4.2` |
| `gitlab.com/acme/money` 2.0.0 | `pkg:generic/gitlab.com/acme/money@2.0.0?vcs_url=git%2Bhttps:%2F%2Fgitlab.com%2Facme%2Fmoney.git%40<commit>` |
| `github.com/acme/mono/lib` 1.2.0 (subdirectory `lib`) | `pkg:github/acme/mono@1.2.0#lib` |
| A root `rev` requirement | The commit is the version |
| `com.fasterxml.jackson.core:jackson-databind` 2.18.2 | `pkg:maven/com.fasterxml.jackson.core/jackson-databind@2.18.2` |
| `org.example:native:zip:linux-x86_64` 1.0 | `pkg:maven/org.example/native@1.0?classifier=linux-x86_64&type=zip` |

- `pkg:github` is the type vulnerability databases key GitHub repositories on. Its version is
  the package's version, as in `ingot.lock`; the tag is `v` and the version (`lib/v1.2.0` in a
  subdirectory) and is in `ingot:tag`.
- Other hosts have no purl type that names a git repository, so they are `pkg:generic` with
  `vcs_url`, which carries the source and the commit: the purl alone locates the exact code.
- The purl is derived from the package path, its identity ([ADR-0002](adr/0002-package-identity-and-versions.md)),
  not from a `git` override; the URL actually used is the `vcs` reference.

### Scopes

CycloneDX `scope` says whether the project needs the component at run time. It follows the root's
class paths ([ADR-0017](adr/0017-dependency-kinds.md) rule 7), not a single edge:

| Scope | Components |
| :-- | :-- |
| `required` | On the root's runtime class path: `compile` and `runtime-only` edges and what they inherit; the root's own `optional = true` dependencies (the root runs with them); Maven artifacts with scope `compile` or `runtime` |
| `optional` | Not on it, but reached by an `optional = true` edge of a dependency: a consumer opts in |
| `excluded` | Only to compile (`compile-only`, Maven `provided`), to test (`[dev-dependencies]`, Maven `test`), or to build (processor jars) |

### Relationships

Each edge keeps its kind. CycloneDX `dependencies` lists every component (and the root) with the
components it depends on, processor jars included; SPDX uses one relationship type per kind:

| Edge from A to B | SPDX |
| :-- | :-- |
| `compile` | A `DEPENDS_ON` B |
| `compile-only` | B `PROVIDED_DEPENDENCY_OF` A |
| `runtime-only` | B `RUNTIME_DEPENDENCY_OF` A |
| `optional = true` | B `OPTIONAL_DEPENDENCY_OF` A |
| A root `[dev-dependencies]` entry | B `TEST_DEPENDENCY_OF` A |
| A processor jar of A | B `BUILD_TOOL_OF` A |
| Inside the resolved Maven graph | A `DEPENDS_ON` B |

A workspace ([ADR-0016](adr/0016-subdirectory-packages-and-workspaces.md)) is described as one
project: its members' dependencies are the root's, as in resolution, and their processor jars are
the root's.

### Bridge and hybrid modes

In bridge and hybrid modes Gradle or Maven resolve `maven:` dependencies, and the lock has no
`[[maven]]` section. Ingot lists the coordinates the manifests declare, with the declared version
(a range is kept as written) and no hash, marked `maven-declared`, so the direct dependencies and
their licenses are visible. Their transitive dependencies and file hashes are the build tool's:
generate its SBOM too (the CycloneDX Gradle or Maven plugin) and merge the two, or use standalone
mode, where `[[maven]]` pins everything.

### Reproducible output

The same lock, manifests, POMs, Ingot version and timestamp always give the same bytes:

- Components, dependencies and relationships are sorted, and object keys have a fixed order.
- The CycloneDX `serialNumber` and the SPDX `documentNamespace` are version 5 UUIDs of the rest of
  the document, so they change exactly when the content does.
- The lock records no time. The timestamp is `--timestamp` (seconds since 1970 or a UTC time such
  as `2026-12-01T00:00:00Z`), else `SOURCE_DATE_EPOCH`, else the current time. For reproducible
  documents in CI, set it from the commit:

  ```console
  $ SOURCE_DATE_EPOCH=$(git log -1 --format=%ct -- ingot.lock) ingot sbom --output sbom.cdx.json
  ```

### Signers

When the lock records the signer of a package ([ADR-0022](adr/0022-signed-tags-and-trust-policy.md)),
it will be the `ingot:signer` property in CycloneDX and part of `sourceInfo` in SPDX. Nothing is
written until then.

## Licenses

A git package's license is the `license` of its `ingot.toml` at the locked commit, an SPDX
expression ([manifest](manifest.md)). A Maven artifact's comes from the `<licenses>` of its POM,
or of its parent POMs when it has none, as Maven inherits them.

Licenses are normalized against the SPDX License List that Ingot ships (3.29.0; identifiers and
names only, CC-BY-3.0, see `NOTICE`):

- An identifier or expression is matched without case and written in its canonical spelling
  (`apache-2.0` is `Apache-2.0`). `LicenseRef-` identifiers are kept as written.
- A POM license name becomes an identifier when it is unambiguous: an identifier itself, the
  SPDX full name ("Apache License 2.0"), a common alias ("The Apache Software License, Version
  2.0", "Eclipse Public License - v 2.0", "GPL2 w/ CPE") or a well-known URL
  (`https://www.apache.org/licenses/LICENSE-2.0`). "BSD" or "GPL" alone are not.
- Several POM licenses are a choice (the POM reference: the user can select any of them), so they
  are joined with `OR`.
- Anything else is **unknown**, kept as written and flagged. In CycloneDX it is a license `name`;
  in SPDX a `LicenseRef-` with the declared name in `hasExtractedLicensingInfos` (the license text
  is not included). A component with nothing declared has no license (`NOASSERTION` in SPDX).
- CycloneDX documents use `expression` for every SPDX license, which is valid for identifiers
  newer than the schema's own list.

**POM licenses are information, not verified facts.** The lock verifies a git package's tree,
manifest included, but only the jar of a Maven artifact. A POM read from a local cache could
have been edited; `ingot licenses --json` says so with `"verified": false`, and `source` is
`pom`. Licenses from manifests are `"verified": true`.

### `ingot licenses`

```console
$ ingot licenses
PACKAGE                     VERSION  SCOPE     LICENSE                         SOURCE
example.com/acme/decimal    0.9.1    required  MIT                             manifest
github.com/acme/money-java  1.4.2    required  Apache-2.0                      manifest
maven:com.example:odd       1.0      required  unknown: "Some Custom License"  pom
3 packages: 2 with an SPDX license, 1 unknown, 0 without a license
```

`--json` prints `ingot.licenses/1` ([schema](../schemas/ingot.licenses-1.schema.json)). Without
`--policy` the command reports and exits with 0.

## License policy

```toml
# license-policy.toml
allow = ["Apache-2.0", "MIT", "BSD-3-Clause", "EPL-2.0", "GPL-2.0-only WITH Classpath-exception-2.0"]
deny = ["GPL-3.0-only", "AGPL-3.0-only"]
unknown = "deny"
skip-scopes = ["excluded"]

[[exception]]
package = "maven:com.example:legacy"
version = "1.2.0"
reason = "Custom license reviewed by legal in LEGAL-42"
```

| Key | Meaning |
| :-- | :-- |
| `allow` | Identifiers that may be used. Absent or empty: every identifier that is not denied |
| `deny` | Identifiers never used, whatever `allow` says |
| `unknown` | `deny` (the default): an unknown or missing license is a violation. `allow`: it passes |
| `skip-scopes` | Scopes the policy does not check, such as `["excluded"]` for tests, compile-only artifacts and build tools. Default: none |
| `[[exception]]` | A package that passes whatever its license: `package` (a package path, or `maven:group:artifact`), optional `version`, and a required `reason` |

- Each entry of `allow` and `deny` is one identifier of the list, a `LicenseRef-`, or an
  identifier `WITH` an exception. A typo, an identifier in both lists or an unknown key is an
  error, never a pass.
- An expression passes when the licensee can comply: some choice of an `OR`, every part of an
  `AND`. `X WITH Y` and `X+` pass when `X WITH Y` or `X` is allowed and neither is denied.
- With `--policy`, every violation is printed with the package, its version and the license, and
  the command exits with **3**. An exception that matches no package is a warning.
- Exit codes: 0 no violation, 3 a violation, 1 an error (a broken policy, an out-of-date lock), 2 a
  usage error.

In CI:

```yaml
- run: ingot licenses --policy license-policy.toml
- run: SOURCE_DATE_EPOCH=$(git log -1 --format=%ct -- ingot.lock) ingot sbom --output sbom.cdx.json
```

## Validation

The tests validate both documents of a sample project (git packages of every kind, a package in a
subdirectory, Maven artifacts and a processor with POM licenses, and a bridge-mode project)
against the official CycloneDX 1.6 and SPDX 2.3 JSON schemas, vendored in
`ingot-cli/src/test/resources/sbom-schemas` with their source and license. Updating a format
version means updating those schemas and this page together.

The SPDX License List is `ingot-core/src/main/resources/br/com/febasi/ingot/sbom/spdx-licenses.tsv`,
generated from `licenses.json` and `exceptions.json` of a
[license-list-data](https://github.com/spdx/license-list-data) release; regenerate it when the
list changes.

Vulnerability scanning is not part of these commands.
