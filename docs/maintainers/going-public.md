# Going public

The checklist for making Ingot public
([ADR-0019](../adr/0019-license-ownership-and-open-source-governance.md)).

> [!NOTE]
> **Status, 2026-12-05.** The repository went public on 2026-12-04 under
> `romulofebasi/ingot`, and `scripts/repo-settings.sh romulofebasi/ingot` was applied (every
> line `ok`). The maintainer decided to keep it under `romulofebasi` for now: the transfer to
> `febasi-labs` (step 1 below, with step 2) is deferred, not cancelled, and runs as written
> when it happens. Steps 3 and 4 are done; the items still open are unchecked below.

## Before the day

- [ ] **Trademark search** for "Ingot" in classes 9 and 42: INPI, and USPTO or EUIPO if the
      launch targets those markets. A conflict changes the name before anything is public.
- [ ] **Software registration (optional)** at INPI (e-Software): evidence of authorship and
      date for Febasi. Copyright exists without it (Lei 9.609/98).
- [x] **Secret scan of the whole history** (gitleaks over all 195 commits on 2026-12-04: no leaks) with a dedicated tool, for example
      `gitleaks detect --log-opts="--all"`. A secret in history stays public after a later
      commit removes it.
- [x] **Open pull requests** merged or closed; nothing private in their descriptions (checked 2026-12-04).
- [x] **Publication accounts** for the first published release
      ([ING-46](https://github.com/romulofebasi/ingot/issues/81)): the Maven Central namespace
      `br.com.febasi` verified by a DNS TXT record on `febasi.com.br`, the Febasi Releases
      signing key (in [KEYS](../../KEYS)), a Gradle Plugin Portal account for
      `br.com.febasi.ingot`, and their secrets in the `release` environment
      ([RELEASING.md](../../RELEASING.md#secrets)).
- [x] **First publication** (v0.9.0 on Central, v0.9.1 submitted to the Plugin Portal on
      2026-12-04, `INGOT_PUBLISH=true`): the Plugin Portal approves a new plugin once, which
      can take a few days, so publish before the day and run the Publish smoke workflow
      ([RELEASING.md](../../RELEASING.md#after-the-release)). Artifacts published before the
      transfer keep the old repository in their POM SCM; GitHub redirects it.

## On the day

1. **Transfer** (keeps issues, pull requests, releases, stars and redirects):

   ```console
   $ gh api -X POST repos/romulofebasi/ingot/transfer -f new_owner=febasi-labs
   ```

2. **Update every reference** and open a pull request with the result:

   ```console
   $ git remote set-url origin https://github.com/febasi-labs/ingot.git
   $ sh scripts/move-references.sh romulofebasi/ingot febasi-labs/ingot
   ```

   Then edit by hand the lines that describe the repository as private
   (`git grep -n -i "is private" -- '*.md'` lists them): the README status and Install
   sections (`gh release download` is no longer required, Homebrew becomes available),
   `RELEASING.md` (the Homebrew tap), `docs/ide-integration.md` (the schema URL no longer
   needs credentials), `docs/security.md` (reports go through private vulnerability
   reporting) and `docs/ci.md` ("Installing Ingot"). Change the "Ask a question" link in
   `.github/ISSUE_TEMPLATE/config.yml` to `https://github.com/febasi-labs/ingot/discussions`.
   The script also moves the POM SCM and issue URLs (`buildSrc/src/main/kotlin/ingot.publish.gradle.kts`)
   and the Plugin Portal `vcsUrl` (`ingot-gradle-plugin/build.gradle.kts`); the next release
   publishes them.

3. **Make it public**:

   ```console
   $ gh repo edit febasi-labs/ingot --visibility public --accept-visibility-change-consequences
   ```

4. **Apply the settings** (rulesets with code owner approval, required Gate, Bench gate and
   DCO, tag protection, secret scanning with push protection, private vulnerability
   reporting, Dependabot, first-time contributor approval for workflows, Discussions):

   ```console
   $ sh scripts/repo-settings.sh febasi-labs/ingot
   ```

   Every line should say `ok`. Publishing to Maven Central and the Gradle Plugin Portal is
   already on (`INGOT_PUBLISH=true` since 2026-12-04); check that the variable moved with the
   repository, and set it again if not (RELEASING.md):

   ```console
   $ gh variable set INGOT_PUBLISH --body true -R febasi-labs/ingot
   ```

   To publish a version that was released on GitHub before the repository went public,
   re-run the `publish` job of its tag. Add the maintainers as required reviewers of the `release`
   environment (Settings, Environments), which a private repository on this plan cannot do,
   so a `v*` tag waits for approval before anything is published. In the web UI, create the
   Discussions categories **Q&A** (answerable) and **Ideas** (with upvotes), and pin a
   welcome post that links the roadmap, CONTRIBUTING.md and GOVERNANCE.md. CodeQL starts on the next push to `main`.

5. **Label the first issues** `good first issue` and `help wanted` where the scope is small
   and clear.

6. **Outside the repository**:
   - febasi-standards: the `ING` prefix row points to `febasi-labs/ingot`.
   - febasi-web-lp: the Ingot page links the public repository; the badges keep working.
   - The Homebrew tap and the Scoop bucket, wherever they are decided to live, with the
     formula and the manifest of the latest release (`ingot.rb`, `ingot.json`,
     [RELEASING.md](../../RELEASING.md#homebrew-tap)).
   - Announcement with the positioning, verbatim: **Git-native dependencies for the JVM.
     Drop-in for Gradle and Maven.**

## After the day

- Watch the first external pull requests: the DCO check and the first-time contributor
  approval are the two places newcomers get stuck; answer within a day.
- Keep `GOVERNANCE.md` current as maintainers join.
