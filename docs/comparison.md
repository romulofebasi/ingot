# Comparison with existing tools

Researched in November 2026. Corrections are welcome as issues.

| Tool | Git dependencies | Private repositories | Lock and integrity | IDE import | Notes |
| :-- | :-- | :-- | :-- | :-- | :-- |
| **Maven** | No | Token in `settings.xml`, even for reading GitHub Packages | Checksums per artifact, no lockfile | Excellent | The reference for published artifacts |
| **Gradle** | Experimental source dependencies (`sourceControl { gitRepository(...) }`) since 4.10 | Through git, for source dependencies | Dependency locking does not cover source dependencies | Source dependencies break most IDE imports | Still present in the 9.x API |
| **JitPack** | Yes, by building the repository on its servers | Paid plan, and the build runs on a third party | Server side | Through Maven or Gradle | Builds fail when the repository's build needs anything unusual |
| **sbt** | `RootProject(uri("git://..."))` | Through git | No | Through BSP | Scala builds only |
| **Clojure tools.deps** | Yes, `:git/url` and `:git/sha` | Through git | The SHA is the pin | Through Clojure tooling | The closest precedent on the JVM, limited to Clojure |
| **Bazel** | `git_repository` | Through git | Yes | Plugins, heavy setup | A full build system for monorepos |
| **Amper** | No (asked by users, not on the roadmap as of 0.10) | Maven repositories | No | IntelliJ | JetBrains' declarative build tool |
| **SwiftPM** | Yes, the default | Through git | `Package.resolved` | Xcode, any SourceKit LSP editor | The inspiration |
| **Go modules** | Yes, the default | `GOPRIVATE` and git | `go.sum` and the checksum database | gopls | The model for identity and MVS |
| **Cargo** | Yes, alongside crates.io | Through git | `Cargo.lock` | rust-analyzer | The model for manifest ergonomics |

## Where Ingot fits

Ingot takes three ideas and applies them to the JVM without replacing its build tools:

- From **Go modules**: identity is the repository path, versions are tags, and
  minimal version selection makes the selected versions reproducible without a lockfile.
- From **SwiftPM**: git is the distribution channel and git credentials are the only
  credentials.
- From **Cargo**: a small declarative TOML manifest with readable errors.

It differs from JitPack by building on your machine with your credentials, and from
Gradle source dependencies by recording integrity and by producing ordinary projects
that every IDE imports. Unlike both, it never runs the repository's build: a repository needs
an `ingot.toml` and `v` tags, and its sources must fit Ingot's one compile recipe
([which libraries Ingot can build](eligibility.md)).

## Sources

- Gradle `SourceControl` API: <https://docs.gradle.org/9.9.0/javadoc/org/gradle/vcs/SourceControl.html>
- Introducing source dependencies: <https://blog.gradle.org/introducing-source-dependencies>
- Amper 0.10: <https://blog.jetbrains.com/amper/2026/03/amper-0-10/>
- Go minimal version selection: <https://research.swtch.com/vgo-mvs>
