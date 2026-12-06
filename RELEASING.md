# Releasing

Releases are derived from Conventional Commits; version and changelog are
computed, never hand-written. Tooling: [git-cliff](https://git-cliff.org)
(`cliff.toml`). This repository uses the Gradle variant of the release script. Tag rules are in [febasi-standards ADR-0002](https://github.com/romulofebasi/febasi-standards/blob/main/docs/adr/0002-version-tags-and-releases.md), not in this repository's ADRs.

## Version bump rules

| Commit | Bump |
| :-- | :-- |
| `fix:` | patch |
| `feat:` | minor |
| any `!` / `BREAKING CHANGE` | major |

`chore(release)` and merge commits are skipped, so they never affect the bump or
appear in the changelog.

## Cut a release

```bash
./scripts/release.sh               # auto version
./scripts/release.sh minor         # force a level: major | minor | patch
./scripts/release.sh 1.2.0-rc.1    # explicit version: start or promote a pre-release
git push --follow-tags          # publishes; the v* tag triggers the Release workflow
```

`scripts/release.sh` computes the next version, syncs it into `gradle.properties`,
runs the quality gate (`./gradlew check`), regenerates `CHANGELOG.md` from the baseline tag,
commits `chore(release): vX.Y.Z`, and creates an annotated tag. Run it on the
default branch (or a `release/vMAJOR` maintenance branch) after every pull request in
the release is merged. Push the release commit with the administrator bypass that
branch protection keeps for this purpose. Requires git-cliff (`brew install git-cliff`).

## Tag rules

- `vX.Y.Z`, or `vX.Y.Z-alpha.N`, `-beta.N`, `-rc.N` for a pre-release (published as
  a pre-release). Commit analysis only advances a pre-release counter; pass the
  version explicitly to start one or to promote it to final.
- The script refuses a dirty tree, a branch other than the default or
  `release/vMAJOR`, a HEAD that differs from the pushed tip, a tag that exists
  locally or on origin, and a version not above the highest reachable tag. If the
  gate, commit or tag step fails it resets the repository to the starting commit and
  deletes any tag it created.
- Never move, delete or recreate a pushed tag. Fix a bad release with a new patch.
- Close the version milestone once its tag is published.
- Consumers pin released versions, not revisions.

## Regenerate the changelog only

```bash
git-cliff --ignore-tags 'v[0-9]+\.[0-9]+\.[0-9]+-.*' <baseline>..HEAD --output CHANGELOG.md
```

`--ignore-tags` folds pre-release sections into their final version, as
`release.sh` does for a final release.

## Native binaries, Homebrew and Scoop

The `v*` tag also ships the native CLI (ING-17, [docs/native-image.md](docs/native-image.md)).
`release.yml` first calls `native.yml` with `all-platforms: true`, which builds the GraalVM
native image on GitHub-hosted runners and runs `scripts/native-smoke.sh` against each binary
(`scripts/native-smoke.ps1` on Windows):

| Archive | Runner |
| :-- | :-- |
| `ingot-<version>-macos-arm64.tar.gz` | `macos-15` |
| `ingot-<version>-macos-x64.tar.gz` | `macos-15-intel` |
| `ingot-<version>-linux-x64.tar.gz` | `ubuntu-22.04` |
| `ingot-<version>-linux-arm64.tar.gz` | `ubuntu-22.04-arm` |
| `ingot-<version>-windows-x64.zip` | `windows-latest` (GraalVM with MSVC, ING-66) |

Each archive holds one directory, `ingot-<version>-<os>-<arch>/`, with the `ingot` binary
(`ingot.exe` on Windows), the `lib/` jars of the JVM hand-off and the README. The Windows job
also installs its zip with `scripts/install.ps1` (as `irm | iex` in Windows PowerShell 5.1,
from a local mirror) and runs the smoke test again on the installed binary. The release job
then checks that the tag matches `version=` in `gradle.properties`, writes `SHA256SUMS` for the
archives, renders the Homebrew formula with `scripts/render-homebrew-formula.sh` from
`packaging/homebrew/ingot.rb.tmpl` and the Scoop manifest with `scripts/render-scoop-manifest.sh`
from `packaging/scoop/ingot.json.tmpl`, and publishes the release with the archives,
`SHA256SUMS`, `ingot.rb` and `ingot.json` attached. If any platform fails to build or fails its
smoke test, or an archive is missing, nothing is published; fix it with a new patch release,
never by moving the tag.

`native.yml` also runs on every push to `main`, on pull requests that touch the native build
(Linux x64 and Windows x64) and on manual dispatch (choose `all-platforms` to try every
runner), so a broken native build shows up before a tag. It is not a required check.

Before cutting a release that changes dependencies, resources or reflection, run
`./gradlew :ingot-cli:nativeSmokeTest` locally.

### Homebrew tap

There is no tap yet. Homebrew cannot download assets of a private release without a token,
so the tap (formula `Formula/ingot.rb`) is created when the repository is public (ING-18);
where it lives is decided then. Until then `ingot.rb` is only attached to the release. Once
the tap exists, publishing a release means copying the attached `ingot.rb` into the tap (or
automating that with a token scoped to the tap) and checking it with `brew install` from the
tap and `brew test ingot`.

### Scoop bucket

There is no bucket yet, for the same reason: Scoop downloads release assets anonymously.
The bucket (manifest `bucket/ingot.json`) is created when the repository is public, like the
tap, and where it lives is decided then. Until then `ingot.json` is only attached to the
release. Once the bucket exists, it receives the attached `ingot.json` with each release; its
`checkver` and `autoupdate` entries also let Scoop's own tooling pick up a new release from
GitHub. Check it with `scoop bucket add`, `scoop install ingot` and `ingot --version`. winget
also waits for the public repository ([ADR-0028](docs/adr/0028-windows-support.md)).

## Maven Central and the Gradle Plugin Portal

From v0.7.0 the `v*` tag also publishes the JVM bridges (ING-46), once the repository variable
`INGOT_PUBLISH` is `true` (set on 2026-12-04, first published with v0.9.0; without it the job
validates and publishes nothing, see [the publish job](#the-publish-job)), so users add Ingot with one
line: `id("br.com.febasi.ingot") version "X.Y.Z"` in `settings.gradle.kts`, or
`br.com.febasi.ingot:ingot-maven-extension:X.Y.Z` in `.mvn/extensions.xml`.

### What is published, and why

| Artifact | Where | Why |
| :-- | :-- | :-- |
| `br.com.febasi.ingot:ingot-maven-extension` | Maven Central | The Maven bridge; `.mvn/extensions.xml` names it |
| `br.com.febasi.ingot:ingot-gradle-plugin` | Gradle Plugin Portal and Maven Central | The Gradle settings plugin |
| `br.com.febasi.ingot:br.com.febasi.ingot.gradle.plugin` (marker) | Gradle Plugin Portal and Maven Central | Maps the plugin id to the jar, so the plugin resolves from either repository |

Both bridge jars embed `ingot-core` (its classes in the jar, its sources in the sources jar,
`buildSrc/src/main/kotlin/ingot.embedded-core.gradle.kts`), and their POMs declare no
dependency. Each is one artifact that works alone: Maven loads the extension into its own
class realm, and the Plugin Portal and Central each hold everything Gradle needs.

Not published:

- `ingot-core`: no published artifact depends on it, since both bridges embed it. Publishing
  it alone would make its Java API a compatibility promise on an immutable repository while
  integrations are meant to read `ingot.model/1` ([ADR-0006](docs/adr/0006-ingot-model-integration-contract.md)).
  It is published when a third-party integration needs the core API as a library.
- `ingot-maven-resolver` and `ingot-build`: they run inside the CLI distribution (the
  standalone build, ING-16), which ships as release archives, not as Maven artifacts.
- `ingot-cli`, `ingot-lsp`: shipped as the native binary and the JVM distribution.
- `ingot-bench`: never; benchmarks are not a product.

`scripts/check-bundle.sh` fails a bundle that holds any other component, so a module that
starts applying `ingot.publish` by mistake is caught before an upload.

### How it is built

`buildSrc/src/main/kotlin/ingot.publish.gradle.kts` gives every published module sources and
javadoc jars, the POM metadata Central requires (name, description,
`https://febasi.com.br/products/ingot`, Apache-2.0, Febasi as developer and organization, SCM
and issues on GitHub), the `LICENSE` and `NOTICE` files in every jar, OpenPGP signatures from
an in-memory key (`SIGNING_KEY`, `SIGNING_PASSWORD`), and a `staging` repository in
`build/staging/repository`. The plugin's Plugin Portal metadata (website, VCS URL, display
name, description, tags) is in `ingot-gradle-plugin/build.gradle.kts`, published by
`com.gradle.plugin-publish`.

Upload to Central uses the [Central Portal Publisher API](https://central.sonatype.org/publish/publish-portal-api/)
directly (`scripts/publish-central.sh`): the staged repository is zipped and posted as one
bundle. No third-party publishing plugin is involved, and the bundle uploaded is exactly the
directory that was checked and compared.

### The publish job

`release.yml` runs the `publish` job after `native` and `release`, so nothing reaches Central
unless every native binary built and the GitHub Release exists. It is the only job in the
`release` environment (restricted to `v*` tags; required reviewers once the repository is
public), and its secrets are set only on the steps that use them. Pull requests never run it.

1. The tag must match `version=` in `gradle.properties`.
2. `scripts/publish-stage.sh` stages and signs every publication, runs
   `scripts/check-bundle.sh` against [KEYS](KEYS) (so the secret key in the environment must
   be the published one), and rebuilds the tag in a second git worktree without the build
   cache: every jar, POM and module file must be byte-identical. Gradle 9 archives are
   reproducible by default (no file timestamps, a fixed entry order), and javadoc carries no
   timestamp. The bundle is kept as the `maven-bundle` workflow artifact for 30 days.
3. `./gradlew :ingot-gradle-plugin:publishPlugins` publishes the plugin to the Plugin Portal
   from the same build directory. It takes seconds, so it runs before Central.
4. `scripts/publish-central.sh` uploads the bundle with `publishingType=AUTOMATIC`, waits for
   Central's validation, and returns once the deployment is `PUBLISHING`: from then on the
   publication is Central's own work, cannot be undone, and has taken from ten minutes to over
   an hour (ING-84). The separate `confirm-central` job, which nothing depends on and which
   needs no secrets, waits for the POMs on `repo1.maven.org` and reports when they are there.
   `PUBLISH_CENTRAL_WAIT=published` makes the script wait for `PUBLISHED` itself.

Steps 3 and 4 skip a version that is already published, so "Re-run failed jobs" after a
failure in step 4 is safe. A re-run while Central is still publishing a version would upload
it again and be refused by Central; wait for `confirm-central` instead. Central releases are immutable: a bad release is fixed with a new
patch version, never by deleting or moving the tag.

Pre-release tags (`-alpha.N`, `-beta.N`, `-rc.N`) publish nothing: Maven's `RELEASE` metadata
and version ranges would pick a pre-release up, and it could never be removed. They still run
steps 1 and 2, upload the bundle with `publishingType=USER_MANAGED` so Central validates it
(signatures against the keyservers, POM rules, checksums) and then drop the deployment, and
run `publishPlugins --validate-only`. A release candidate therefore proves the credentials
and the bundle before the final tag.

A final tag publishes only when the repository variable `INGOT_PUBLISH` is `true`
(Settings, Secrets and variables, Actions, Variables). Without it, a final tag behaves like a
pre-release in steps 3 and 4: Central validates the bundle and drops it, the Plugin Portal
validates the plugin, and the release stays on GitHub. Publishing is irreversible and makes
the sources public. The maintainer set it on 2026-12-04, before the repository goes public
([going public](docs/maintainers/going-public.md)). A version released on GitHub before that
day is published by re-running the tag's `publish` job once the variable is set.

The first version of a new plugin waits for a one-time approval by the Plugin Portal
maintainers, which can take a few days; later versions are available at once.

### Dry run

The Publish dry run workflow (`publish-dry-run.yml`) runs on pull requests that change the
build files, `buildSrc`, `KEYS` or the publishing scripts and workflows, on push to `main` and
on manual dispatch. It has no secrets and no environment: it generates a throwaway signing
key, runs `scripts/publish-stage.sh --ephemeral-key` (stage, check, rebuild and compare), and
then `scripts/publish-smoke.sh` builds a clean Gradle project and a clean Maven project that
consume Ingot from the staged repository alone. Locally:

```console
$ sh scripts/publish-stage.sh --ephemeral-key
$ sh scripts/publish-smoke.sh 0.7.0 --repository build/staging/repository   # needs mvn on PATH
```

The rebuild is skipped when the working tree has uncommitted changes, since it builds HEAD.

### After the release

Add the new release's Linux x64 archive hash, the `ingot-X.Y.Z-linux-x64.tar.gz` line of its
`SHA256SUMS`, to `IngotArchives.LINUX_X64` in `ingot-cli` (one pull request). The workflows
that `ingot init --library` writes pin a release by that hash, and an archive cannot hold its
own, so the next release carries it ([publishing a library](docs/release.md#publishing-a-library)).

Once Central shows the version (usually within an hour) and the Plugin Portal shows the
plugin, run the Publish smoke workflow (`publish-smoke.yml`, manual dispatch) with the
version, or locally `sh scripts/publish-smoke.sh X.Y.Z`. It builds a clean Gradle project with
the plugin from the Plugin Portal, another with Maven Central as its only plugin repository,
and a clean Maven project with the extension from Central, each consuming a local git
package.

### Verifying artifacts

Every published file has an `.asc` signature by the Febasi Releases key:

| Key | Value |
| :-- | :-- |
| User id | `Febasi Releases <seguranca@febasi.com.br>` |
| Fingerprint | `EA88 6FC9 A2E9 4030 F43B 22E0 B7F2 5797 003F 852C` |
| Type | RSA 4096, created 2026-11-30, expires 2028-11-29 22:34 UTC |
| Published | [KEYS](KEYS), keys.openpgp.org, keyserver.ubuntu.com |

```console
$ gpg --import KEYS
$ v=0.7.0; base=https://repo1.maven.org/maven2/br/com/febasi/ingot/ingot-maven-extension/$v
$ curl -fsS -O "$base/ingot-maven-extension-$v.jar" -O "$base/ingot-maven-extension-$v.jar.asc"
$ gpg --verify ingot-maven-extension-$v.jar.asc ingot-maven-extension-$v.jar
```

`gpg` must print `Good signature from "Febasi Releases <seguranca@febasi.com.br>"` and the
fingerprint above. To check that a published jar is the tag's source, build the tag and
compare: `git checkout vX.Y.Z && ./gradlew publishAllPublicationsToStagingRepository`, then
`cmp` the jar in `build/staging/repository` with the downloaded one.

### Signing key renewal

**Renew the signing key before 2028-11-01** (it expires 2028-11-29 22:34 UTC; an expired key
makes Central reject every upload). Extend the expiry of the same key, so the fingerprint and
existing signatures stay valid:

```console
$ gpg --quick-set-expire EA886FC9A2E94030F43B22E0B7F25797003F852C 2y
$ gpg --keyserver hkps://keys.openpgp.org --send-keys EA886FC9A2E94030F43B22E0B7F25797003F852C
$ gpg --keyserver hkps://keyserver.ubuntu.com --send-keys EA886FC9A2E94030F43B22E0B7F25797003F852C
$ gpg --armor --export EA886FC9A2E94030F43B22E0B7F25797003F852C   # replace the key block in KEYS
```

Then update `SIGNING_KEY` in the `release` environment (an export of the secret key carries the
new expiry too), and the expiry dates in KEYS and in this section.

### Secrets

Environment `release`, set once by a maintainer:

| Secret | What |
| :-- | :-- |
| `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD` | Central Portal user token for the verified namespace `br.com.febasi` |
| `SIGNING_KEY`, `SIGNING_PASSWORD` | The ASCII-armored secret key above and its passphrase |
| `GRADLE_PUBLISH_KEY`, `GRADLE_PUBLISH_SECRET` | Gradle Plugin Portal API key of the Febasi account |

## IntelliJ plugin

The IntelliJ plugin ([docs/intellij-plugin.md](docs/intellij-plugin.md)) takes its version from
`gradle.properties`, so `release.sh` versions it with the rest. It is not published yet: the
IntelliJ plugin workflow (`intellij.yml`) builds the zip and runs the Plugin Verifier on every
change to `ingot-intellij/`, and users install the zip from disk.

Publication to the JetBrains Marketplace is
[ING-64](https://github.com/romulofebasi/ingot/issues/135). It needs the maintainer's JetBrains
account and these steps, none of which exist yet:

1. Create the Febasi vendor profile and upload the first version by hand; the Marketplace
   requires the first upload through its web page.
2. Add release secrets: a plugin signing certificate chain and key (`CERTIFICATE_CHAIN`,
   `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`) and a Marketplace token (`PUBLISH_TOKEN`).
3. In `release.yml`, after the gate: `./gradlew -p ingot-intellij verifyPlugin signPlugin
   publishPlugin`, configured with `intellijPlatform { signing { ... } publishing { ... } }` from
   those secrets, the `default` channel for a final version and a pre-release channel for
   `-rc.N`.

## Notes

- `release.yml` checks out with `fetch-depth: 0`
  because git-cliff needs the full history and all tags.
- Do not pass `GITHUB_TOKEN` to the git-cliff step; it would call the GitHub PR
  API and fail without `pull-requests: read`. Links come from `link_parsers`.
- The release story is split across two layers on purpose: the workflow
  (`release.yml`) is common, the script (`release.sh`) is per stack. Change both
  in step.
