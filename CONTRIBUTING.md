# Contributing

Ingot follows [febasi-standards](https://github.com/romulofebasi/febasi-standards).
This page is the short version for this repository.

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
   ```

4. Open a pull request with the same title format. Fill the Documentation and
   Verification sections of the template.

## Tests

- Derive tests from the requirement and see them fail for the right reason first.
- Git behavior is tested against real repositories built by `GitFixture` in a
  temporary directory. Tests never touch the network or your global git config.
- Do not assert on source text.

## Architecture rules

- `ingot-core` uses the JDK only ([ADR-0005](docs/adr/0005-jdk-only-core-and-system-git.md)).
- Integrations consume `ingot.model/1` or the core API ([ADR-0006](docs/adr/0006-ingot-model-integration-contract.md)).
- A new decision gets an ADR in `docs/adr/` and a row in its index.
