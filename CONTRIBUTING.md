# Contributing

Ingot follows [febasi-standards](https://github.com/romulofebasi/febasi-standards).
This page is the short version for this repository. By taking part you agree to the
[code of conduct](CODE_OF_CONDUCT.md). Report vulnerabilities as described in
[SECURITY.md](SECURITY.md), never in a public issue.

## Reporting bugs and ideas

Open an issue with one of the forms (bug report, feature request, documentation). You do
not need a task id: a maintainer assigns one during triage. For anything larger than a
small fix, open an issue before a pull request so the scope is agreed first.

## Setup

```console
$ git config core.hooksPath .githooks   # commit message rule and pre-push gate
$ ./gradlew check                       # JDK 25+ and git 2.30+ required
```

## Workflow

1. Pick or open an issue. Its title starts with the task id (`ING-12: ...`).
2. Branch as `type/ING-12/short-description` from `main`.
3. Commit with Conventional Commits scoped by the task id:

   ```text
   feat(ING-12): complete versions from git tags

   Refs: ING-12 (#12)
   Signed-off-by: Your Name <you@example.com>
   ```

   `git commit -s` adds the `Signed-off-by` line ([DCO](#developer-certificate-of-origin)).

4. Open a pull request with the same title format. Fill the Documentation and
   Verification sections of the template.

## Developer Certificate of Origin

Ingot is licensed under the [Apache License 2.0](LICENSE) and copyrighted by Febasi
([ADR-0019](docs/adr/0019-license-ownership-and-open-source-governance.md)). Contributions are
accepted under the same license (section 5) with the
[Developer Certificate of Origin 1.1](https://developercertificate.org): by signing off a
commit you certify that you wrote it, or otherwise have the right to submit it under that
license. There is no CLA to sign.

Sign off every commit with `git commit -s`; the `DCO` check fails a pull request with a
commit that is not signed off by its author. To fix existing commits:

```console
$ git rebase --signoff origin/main
$ git push --force-with-lease
```

How decisions are made and who reviews what: [GOVERNANCE.md](GOVERNANCE.md). The name and
logos follow [TRADEMARKS.md](TRADEMARKS.md).

## Tests

- Derive tests from the requirement and see them fail for the right reason first.
- Git behavior is tested against real repositories built by `GitFixture` in a
  temporary directory. Tests never touch the network or your global git config.
- Do not assert on source text.
- A change that adds a resource or reflection to the CLI also runs
  `./gradlew :ingot-cli:nativeSmokeTest` (GraalVM, see [docs/native-image.md](docs/native-image.md)).
  It is not part of `check`; the Native workflow runs it on every push to `main` and on pull
  requests that touch the native build.
- The Windows workflow runs the tests of `ingot-core`, `ingot-build`, the Gradle plugin and the
  Maven extension on `windows-latest`, on pull requests that touch them, nightly and by hand
  ([ADR-0028](docs/adr/0028-windows-support.md)). Tests run on every system: skip one on Windows
  only with an assumption that says why the feature does not apply there (no POSIX modes, no
  `sh`), never to hide a failure. A tree name a test commits without a file goes through
  `git update-index --cacheinfo`, so Windows does not need to create it.
- `ingot-core`, `ingot-maven-resolver`, the Gradle plugin and the Maven extension compile for
  Java 17 (`ingot.bridgeRelease`) and the required `Bridges on the floor JDK` check runs their
  tests on JDK 17 ([ADR-0031](docs/adr/0031-bridge-runtime-baseline.md)). Run it locally with
  `./gradlew -Pingot.bridgeTestJava=17 :ingot-core:test :ingot-maven-resolver:test
  :ingot-maven-extension:check :ingot-gradle-plugin:test` (Gradle finds or provisions the JDK). A
  test that compiles a package in process gives it `java = "17"` (`GitFixture.compiledManifest`),
  since a JDK 17 `javac` cannot target a newer release. The `Pinning` workflow runs the core's
  tests nightly on JDK 21 with virtual threads forced and fails on a pinned stack.

A change to `ingot init` (`ingot-cli/.../cli/adopt`), the Gradle plugin or the Maven extension
also runs the `Adopt e2e` workflow: `sh scripts/adopt-e2e.sh` sets up a Gradle and a Maven
project with `ingot init --yes` and builds them with this checkout's plugin and extension. It
needs Maven 3.9 on `PATH` and is not part of `check`.

The `Touchstone e2e` workflow checks the public path weekly: `sh scripts/touchstone-e2e.sh
[version]` locks and builds a consumer of the reference package
[touchstone](https://github.com/romulofebasi/ingot-touchstone) anonymously, with a released
CLI, plugin and extension ([ADR-0030](docs/adr/0030-public-reference-package.md)). When
touchstone releases, the versions in that script and in the docs move with it.

## Using a local build

To try a change of the Gradle plugin or the Maven extension in another project before it is
released, consume it from your checkout instead of the published version.

Gradle, with a composite build that builds the plugin from source:

```kotlin
// settings.gradle.kts of the other project
pluginManagement {
    includeBuild("../ingot")   // path to your checkout
}

plugins {
    id("br.com.febasi.ingot")   // no version: the included build provides it
}
```

Maven, with the extension installed into your local Maven repository:

```console
$ ./gradlew :ingot-maven-extension:publishToMavenLocal
```

Then use the version in `gradle.properties` of the checkout in `.mvn/extensions.xml`.

A change to the build files, `buildSrc` or the publishing scripts also runs the publication
locally, without credentials, as the Publish dry run workflow does
([RELEASING.md](RELEASING.md#maven-central-and-the-gradle-plugin-portal)):

```console
$ sh scripts/publish-stage.sh --ephemeral-key   # stage, sign, check, rebuild and compare
$ sh scripts/publish-smoke.sh "$(sed -n 's/^version=//p' gradle.properties)" --repository build/staging/repository
```

## Benchmarks

`sh scripts/bench.sh` runs the JMH microbenchmarks and the git graph scenarios and writes
JSON to `build/bench/` ([docs/benchmarks.md](docs/benchmarks.md)). It is never part of
`./gradlew check`. Use `--quick` while iterating; record numbers only from a full run.
`sh scripts/compare.sh` runs the comparison with Maven and Gradle, speed and setup cost
([docs/benchmarks.md](docs/benchmarks.md#comparison-with-maven-and-gradle)). A change to a
setup step lives in `scripts/compare/setup/`; its counts come from the script, never from
an edit to the tables by hand.

Pull requests that touch runtime code, the build or the benchmark tooling also run the
`Bench gate` check: it measures the `no-op` and `warm` scenarios of the base and of the pull
request on the same runner and fails when the pull request is more than 10% and more than
25 ms slower ([docs/benchmarks.md](docs/benchmarks.md#pull-request-gate)). Reproduce it
locally with `sh scripts/bench-gate.sh`. If it fails, look at the report in the job summary
before assuming noise; the gate already repeats a failing comparison before it fails. The
scheduled history lives on the `bench-results` branch; never commit to it by hand.

## Architecture rules

- `ingot-core` uses the JDK only ([ADR-0005](docs/adr/0005-jdk-only-core-and-system-git.md)).
- `ingot-core` compiles for Java 17, because the Gradle plugin and the Maven extension load it
  into the build's own JVM ([ADR-0031](docs/adr/0031-bridge-runtime-baseline.md)): no pattern
  switch, record pattern, unnamed variable, `SequencedCollection` method or `ScopedValue`.
  Every thread it starts comes from `parallel.Threads`; no other code there creates a thread or
  an executor.
- No blocking call under `synchronized`: never run git or another process, wait for I/O, `join`,
  `get` a future or sleep while holding a monitor. Use a `ReentrantLock` instead. Before Java 24
  a virtual thread that blocks under a monitor pins its carrier, and enough pinned carriers
  stop the threads that drain git's pipes, so git never ends.
- Integrations consume `ingot.model/1` or the core API ([ADR-0006](docs/adr/0006-ingot-model-integration-contract.md)).
- A new decision gets an ADR in `docs/adr/` and a row in its index.

## Triage (maintainers)

1. New reports arrive with the `triage` label.
2. Reproduce or confirm. If a reproduction is missing, ask for it and add `needs-repro`;
   an issue without a reply for 14 days is closed and can be reopened at any time.
3. Accept: rename the title to `ING-N: ...` with the next free task id, fill in the
   Traceability table (type, target version, scoping ADR), set the type label and the
   milestone, and remove `triage`.
4. Decline: close with a short reason and `duplicate`, `invalid` or `wontfix`.

Maintainers open their own work with the "Work item (maintainers)" template.
