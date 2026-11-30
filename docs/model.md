# `ingot.model/1`: the integration contract

`ingot.model/1` is the JSON document every integration reads: the Gradle plugin, the
Maven extension, `ingot ide sync`, `ingot lsp` and any third-party tool
([ADR-0006](adr/0006-ingot-model-integration-contract.md)).

```console
$ ingot model > model.json
```

`ingot model` resolves, materializes the source of every package, and prints the
document. When `ingot.lock` exists it must be up to date, as with `ingot lock --locked`.
With `--no-fetch`, nothing is materialized, every `directory` is `null`, and `hash` comes
from the lock when the locked commit matches. `ingot resolve --json` prints the same.

```json
{
  "schema": "ingot.model/1",
  "root": {
    "name": "billing",
    "module": "com.acme.billing",
    "java": "25",
    "directory": "/work/billing",
    "dependencies": ["github.com/acme/money-java"],
    "devDependencies": [],
    "maven": [
      { "coordinate": "com.fasterxml.jackson.core:jackson-databind", "version": "2.18.2", "scope": "main", "providedBy": null },
      { "coordinate": "com.acme:money", "version": "1.2.0", "scope": "main", "providedBy": "github.com/acme/money-java" }
    ]
  },
  "packages": [
    {
      "path": "github.com/acme/money-java",
      "name": "money-java",
      "module": "com.acme.money",
      "java": "25",
      "version": "1.4.2",
      "tag": "v1.4.2",
      "commit": "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a",
      "hash": "sha256:41d7...9b3c",
      "source": "https://github.com/acme/money-java.git",
      "directory": "/Users/me/.ingot/src/github.com/acme/money-java@1.4.2-a91f3c0b2d4e",
      "dependencies": ["github.com/acme/decimal-java", "github.com/acme/servlet-api"],
      "dependencyKinds": { "github.com/acme/servlet-api": { "kind": "compile-only" } },
      "maven": [
        { "coordinate": "org.slf4j:slf4j-simple", "version": "2.0.16", "scope": "main", "providedBy": null, "kind": "runtime-only" }
      ],
      "provides": ["maven:com.acme:money"]
    }
  ]
}
```

## Rules

- `schema` is always `ingot.model/1`. A consumer refuses any other value.
- Within `/1`, fields are only added, never removed or changed in meaning. Consumers
  ignore unknown fields.
- `packages` is sorted by `path`. `dependencies` lists are sorted.
- Every `directory` is absolute and normalized.
- Source directories follow the standard layout relative to `directory`:
  `src/main/java`, `src/main/resources`, `src/test/java`, `src/test/resources`.
- `maven[].scope` is `main` or `test`. Only the root's `test` entries come from
  `[dev-dependencies]`; packages expose only `main`.
- `maven[].providedBy` is the path of the package in `packages` that replaces the artifact
  because it lists the coordinate in `provides`, or `null` when the artifact is passed
  through. A consumer never resolves an entry whose `providedBy` is set; it uses that
  package instead, so the fork and the published artifact never share a class path. The
  core guarantees at most one provider per coordinate. Added in 0.3.0: a document from an
  earlier version has no `providedBy`, which means `null`.
- `dependencyKinds` (on `root`, every package and every member) maps a path of `dependencies`
  to its [kind](manifest.md#dependency-kinds) when it is not a plain compile dependency:
  `{ "kind": "compile-only" }`, `{ "kind": "runtime-only" }` or `{ "optional": true }`. A path
  that is absent is compile, and the field is absent when every dependency is compile.
  `maven[]` entries carry the same `kind` and `optional` fields, under the same rule. Both
  describe edges as the manifests declare them; the build list does not depend on them, and a
  consumer computes class paths from them as [ADR-0017](adr/0017-dependency-kinds.md) rule 7
  says (in Java, `br.com.febasi.ingot.resolve.Classpaths`). A consumer that ignores them
  treats every edge as compile, as before. Added in 0.7.0.
- `packages[].subdir` is the repository subdirectory that holds the package, for a package in
  a subdirectory ([manifest](manifest.md#packages-in-subdirectories)); its `directory` holds
  that subdirectory only and its `tag` has the prefix (`lib/v1.2.0`). Absent for a package at
  the root of its repository. Added in 0.7.0.
- `members` lists the members of a [workspace](manifest.md#workspace), in `[workspace]`
  order, when the root manifest has one; absent otherwise. A member is a local project:
  `path` (its package path), `name`, `module`, `java`, `subdir`, `directory` (absolute),
  `dependencies` and `devDependencies` (package paths, which may name other members) and
  `maven`, as for the root. Members are never in `packages`, and `root` describes the root
  manifest as written; resolution starts from the root and every member together. A consumer
  builds a member from its directory and treats a dependency on a member's path as a
  dependency on that local project. Added in 0.7.0.


The JSON Schema is [`schemas/ingot.model-1.schema.json`](../schemas/ingot.model-1.schema.json).
