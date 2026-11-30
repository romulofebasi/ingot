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

## Native binaries and Homebrew

The `v*` tag also ships the native CLI (ING-17, [docs/native-image.md](docs/native-image.md)).
`release.yml` first calls `native.yml` with `all-platforms: true`, which builds the GraalVM
native image on GitHub-hosted runners and runs `scripts/native-smoke.sh` against each binary:

| Archive | Runner |
| :-- | :-- |
| `ingot-<version>-macos-arm64.tar.gz` | `macos-15` |
| `ingot-<version>-macos-x64.tar.gz` | `macos-15-intel` |
| `ingot-<version>-linux-x64.tar.gz` | `ubuntu-22.04` |
| `ingot-<version>-linux-arm64.tar.gz` | `ubuntu-22.04-arm` |

Each archive holds one directory, `ingot-<version>-<os>-<arch>/`, with the `ingot` binary
and the README. The release job then checks that the tag matches `version=` in
`gradle.properties`, writes `SHA256SUMS` for the archives, renders the Homebrew formula with
`scripts/render-homebrew-formula.sh` from `packaging/homebrew/ingot.rb.tmpl`, and publishes the
release with the archives, `SHA256SUMS` and `ingot.rb` attached. If any platform fails to
build or fails its smoke test, nothing is published; fix it with a new patch release, never
by moving the tag.

`native.yml` also runs on every push to `main`, on pull requests that touch the native build
(Linux x64 only) and on manual dispatch (choose `all-platforms` to try every runner), so a
broken native build shows up before a tag. It is not a required check.

Before cutting a release that changes dependencies, resources or reflection, run
`./gradlew :ingot-cli:nativeSmokeTest` locally.

### Homebrew tap

There is no tap yet. Homebrew cannot download assets of a private release without a token,
so the tap (`febasi/homebrew-tap`, formula `Formula/ingot.rb`) is created when the repository
moves to the public Febasi organization (ING-18). Until then `ingot.rb` is only attached to
the release. Once the tap exists, publishing a release means copying the attached `ingot.rb`
into the tap (or automating that with a token scoped to the tap) and checking it with
`brew install febasi/tap/ingot && brew test ingot`.

## Notes

- `release.yml` checks out with `fetch-depth: 0`
  because git-cliff needs the full history and all tags.
- Do not pass `GITHUB_TOKEN` to the git-cliff step; it would call the GitHub PR
  API and fail without `pull-requests: read`. Links come from `link_parsers`.
- The release story is split across two layers on purpose: the workflow
  (`release.yml`) is common, the script (`release.sh`) is per stack. Change both
  in step.
