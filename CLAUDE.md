# Ingot: agent instructions

Ingot is a git-native dependency layer for the JVM (see README.md and docs/architecture.md).
Task prefix: `ING`. Standards: <https://github.com/romulofebasi/febasi-standards>.

## Rules

- Follow the [writing rule](https://github.com/romulofebasi/febasi-standards/blob/main/CONVENTIONS.md#0-writing-rule-applies-everywhere):
  documentation, comments, issues and PRs in English, no emojis, no em dashes.
- Branches `type/ING-N/description`; commits `type(ING-N): subject` with a `Refs: ING-N (#N)` footer,
  signed off with `git commit -s` (DCO, checked on every pull request).
  No co-authorship trailers or tool attribution.
- `ingot-core` depends on the JDK only (ADR-0005). Test dependencies are fine. Do not add a
  runtime library to the core.
- Git runs through `GitRunner` only, never with credentials in arguments or URLs.
- Integrations read `ingot.model/1` or the core API; they never re-implement resolution (ADR-0006).
- Tests execute behavior. Never assert on source text. Git tests build real repositories
  in a temporary directory with `GitFixture`.
- Every pull request answers the documentation question in its template.

## Commands

```console
./gradlew check                    # the gate: compile with -Werror and run all tests
sh scripts/check-versions.sh       # Java pin consistency
./gradlew :ingot-cli:installDist   # build/install/ingot/bin/ingot
sh scripts/bench.sh --quick        # benchmarks, never part of check (docs/benchmarks.md)
sh scripts/compare.sh              # comparison with Maven and Gradle, speed and setup cost
./gradlew :ingot-cli:nativeSmokeTest  # native image + smoke test (GraalVM, not part of check)
./gradlew -p ingot-intellij check verifyPlugin  # IntelliJ plugin, a separate build (docs/intellij-plugin.md)
```

A new resource, reflective call or proxy reachable from the CLI needs an entry in
`ingot-cli/src/main/resources/META-INF/native-image/.../reachability-metadata.json`
(docs/native-image.md).
