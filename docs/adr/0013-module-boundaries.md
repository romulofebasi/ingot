# ADR 0013: Split modules when a second consumer needs the boundary

## Status

Accepted

## Date

2026-11-29

## Context

Ingot will grow a store, a build engine, a Maven artifact resolver, bridges, an LSP and editor clients. Splitting everything up front creates ceremony; never splitting lets heavy dependencies leak into the JDK-only core.

## Decision

Planned modules, created when the issue that needs them lands:

| Module | Responsibility | Created by |
| :-- | :-- | :-- |
| `ingot-core` | Manifest, versions, MVS, lock, model; JDK only | exists |
| `ingot-git` | Git source and mirrors, split from the core when a second source (vendor, bundle) exists | ING-14 |
| `ingot-store` | Content-addressed store, links, output cache | ING-31 |
| `ingot-build` | javac worker, compile avoidance, test launcher | ING-32, ING-16 |
| `ingot-maven-resolver` | Maven artifacts for standalone mode, via Maven Resolver | ING-34 |
| `ingot-cli` | The command and its native image | exists |
| `ingot-gradle-plugin`, `ingot-maven-extension` | Bridges | ING-8, ING-13 |
| `ingot-lsp`, editor clients | Editing support | ING-12, ING-20 |
| `ingot-bench` | Benchmarks and comparison harness | ING-24 |

Amended 2026-11-29 (ING-14): the bundle source of ING-14 needs only the JDK and the content hash, so it lives in `ingot-core` (`br.com.febasi.ingot.bundle`). Moving `GitSource` into `ingot-git` is left to its own change, so a file move is not mixed with new behavior.

Amended 2026-11-30 (ING-31): the store needs only `java.nio.file` and the content digest, and its one consumer is the git source, which is in the core. A separate `ingot-store` module would be a dependency of the core with no boundary to protect: it adds no third-party library, and the bridges would load one more jar. It lives in `ingot-core` (`br.com.febasi.ingot.store`). It moves to `ingot-store` when a consumer outside the core needs it on its own, such as the output cache of ING-32 if that lands in `ingot-build`.

Amended 2026-11-30 (ING-32): neither `ingot-build` nor `ingot-store` is created yet. The compile recipe and the output cache of binary mode need only the JDK (`javax.tools` is the `java.compiler` module), and `ingot store prune`, in the core, must know the output cache's entries, so a separate module would be a dependency of the core with no boundary to protect. They live in `ingot-core` (`br.com.febasi.ingot.output`); the store has no consumer outside the core, since the output cache does not use its entries. `ingot-build` is created when its javac worker or test launcher (ING-16) needs code that is not JDK-only or a process of its own.

Amended 2026-11-30 (ING-33): cache directories (`br.com.febasi.ingot.CacheTransport`, `br.com.febasi.ingot.output.OutputTransport`) live in `ingot-core`. They need the bundle verifier, the output cache and the git source's store, all in the core, and only the JDK. No compression module is created: the measurements in [cache.md](../cache.md#compression) left zstd 3% ahead of deflate on a realistic set, and the CI cache compresses anyway, so no third-party library is needed (ADR-0012, amended).

Amended 2026-11-30 (ING-34): `ingot-maven-resolver` is created as planned ([ADR-0018](./0018-maven-artifacts-in-standalone-mode.md)). It is the only module with Maven Resolver on its class path and depends on `ingot-core` (`api`); the core gained only data: the `[maven-repositories]` table of the manifest and the `[[maven]]` section of the lock, which it parses, validates and keeps without resolving. The CLI does not depend on the module yet, so neither the JVM distribution nor the native image (ING-17) carries Maven Resolver; the standalone build (ING-16) decides how the command loads it.

Amended 2026-11-30 (ING-16): `ingot-build` is created. It depends on `ingot-maven-resolver`, so
it cannot live in the core, and the CLI loads it by name from the JVM distribution only, so the
native image carries neither module and hands the standalone commands to a JVM
([native-image.md](../native-image.md#what-runs-native-what-runs-on-a-jvm)). The compile recipe
and output cache of binary mode stay in the core: `ingot-build` consumes them through
`OutputCache`, and `ingot store prune` still needs them.

Rules: the core keeps no runtime dependency outside the JDK (ADR-0005); a module with third-party dependencies is never required by the core; bridges depend on the core API or on `ingot.model/1`.

## Consequences

### Positive

- Boundaries follow real needs.
- Third-party dependencies stay out of host class loaders.

### Negative

- Some moves between modules happen later, with their churn.

### Risks

- A convenient import crosses a boundary. Mitigation: Gradle module dependencies make each boundary explicit.

## Alternatives Considered

- All modules up front: ceremony without consumers.
- One module: Maven Resolver would leak into the core.

## References

- Tracking: [ING-23](https://github.com/romulofebasi/ingot/issues/25), [ING-31](https://github.com/romulofebasi/ingot/issues/33), [ING-34](https://github.com/romulofebasi/ingot/issues/36)
- [Architecture](../architecture.md)
