# ADR 0035: Consumer-side overlays for libraries without `ingot.toml`

## Status

Proposed (ING-112, [#217](https://github.com/romulofebasi/ingot/issues/217)). Implementation
follows acceptance, in the steps below.

## Date

2026-12-06

## Context

Ingot reads a package's `ingot.toml` from the package's own git tree at the locked commit, and
its versions are the tags `vMAJOR.MINOR.PATCH` (`<subdir>/vMAJOR.MINOR.PATCH` in a subdirectory)
([ADR-0002](./0002-package-identity-and-versions.md),
[ADR-0016](./0016-subdirectory-packages-and-workspaces.md) rule 4). No library of the
compatibility corpus (ING-78, [eligibility.md](../eligibility.md)) has either:

| Corpus entry | Upstream tag | Package directory |
| :-- | :-- | :-- |
| commons-cli | `rel/commons-cli-1.9.0` | root |
| commons-text | `rel/commons-text-1.12.0` | root |
| jimfs | `v1.3.0` (repository-wide, not `jimfs/v1.3.0`) | `jimfs` |
| slf4j-simple | `v_2.0.16` | `slf4j-simple` |
| gson | `gson-parent-2.13.1` | `gson` |
| jspecify | `v1.0.0` | root |
| picnic | `0.7.0` | `picnic` |

So today someone commits an `ingot.toml` and pushes a semver tag, upstream or in a fork, and
the consumer depends on the fork's path with `provides` naming the published coordinate. The
corpus does exactly that, in a throwaway local repository per entry. A consumer cannot supply
the manifest itself. Local patches ([ADR-0025](./0025-local-patches.md), proposed) cannot help:
they change the materialized tree, but resolution reads the manifest and the tags from git
before any tree is materialized.

The pieces an overlay touches, each with a guarantee to keep:

- **MVS** ([ADR-0003](./0003-minimal-version-selection.md)): the build list is a function of
  the root requirements, the manifests read at commits, and the commit each required tag names.
- **The lock** ([ADR-0004](./0004-lockfile-as-integrity-record.md)): the content hash covers
  exactly what is built; `--locked` fails on any difference; the `inputs` digest gives the
  fast path, and settled packages (ING-40) answer from the lock and the mirror.
- **The version-to-tag check** (ING-82, `Lockfile.entry`): reading a lock fails when a tagged
  entry's `version` is not the version `Version.fromTag(tag, subdir)` names, so a lock cannot
  label the commit of `v1.0.0` as `9.9.9` and pass it for an upgrade in the pre-merge export's
  base-lock mode ([ADR-0034](./0034-pre-merge-export.md) rule 2).
- **The output cache key** ([ADR-0032](./0032-outputs-keyed-by-the-effective-class-path.md),
  `OutputCache`): the planned key names the package tree, its closure, its Maven artifacts,
  kinds and processors; the effective key adds the class path the host resolved.
- **Trust** ([ADR-0022](./0022-signed-tags-and-trust-policy.md)): `[trust-packages]` rules,
  `mode = "require"`, and `bind = "message"`, which requires the signed tag message to carry
  `ingot-package: <package path>`.
- **Prebuilt jars** ([ADR-0027](./0027-prebuilt-binaries-bound-to-signed-tags.md)): the signer
  of the tag vouches for an `ingot-prebuilt:` statement compiled with the package's manifest.
- **Root-only tables**: `[allow-processors]` (ADR-0020), `[trust*]`, `[prebuilt]` and
  `[maven-repositories]` count only in the root manifest, because a dependency must not decide
  for its consumer what runs or what is trusted.
- **Manifests are data** ([ADR-0014](./0014-toml-manifests.md)); Ingot never runs a library's
  build ([eligibility.md](../eligibility.md)).

## Decision

An **overlay** is a manifest for one package path, written by the consumer in its root
`ingot.toml`, together with a mapping from the upstream's tags to semver versions. Wherever
Ingot would read `ingot.toml` from the package's tree and list its `v` tags, it uses the
overlay and the mapped tags instead. Everything else (identity, URL, tree, content hash, MVS,
trust) stays as it is, and every place that names what is compiled also names the overlay.

### 1. Syntax

1. Overlays are tables of the consumer's root `ingot.toml`, one per package path:

   ```toml
   [dependencies]
   "github.com/google/gson/gson" = { version = "2.13.1", path = "gson" }
   "github.com/apache/commons-text" = "1.12.0"

   [overlay."github.com/google/gson/gson"]
   subdir  = "gson"
   tags    = ["gson-parent-{version}"]
   java    = "9"
   license = "Apache-2.0"
   provides = ["maven:com.google.code.gson:gson"]

   [overlay."github.com/google/gson/gson".dependencies]
   "maven:com.google.errorprone:error_prone_annotations" = "2.38.0"

   [overlay."github.com/apache/commons-text"]
   tags    = ["rel/commons-text-{version}"]
   java    = "8"
   module  = "org.apache.commons.text"
   license = "Apache-2.0"
   provides = ["maven:org.apache.commons:commons-text"]

   [overlay."github.com/apache/commons-text".dependencies]
   "maven:org.apache.commons:commons-lang3" = "3.14.0"
   ```

2. Keys of `[overlay."<path>"]`:

   | Key | Required | Meaning |
   | :-- | :-- | :-- |
   | `tags` | yes | A non-empty array of tag patterns (section 2), in priority order. |
   | `java` | yes | As `[package] java`. Required, unlike in `[package]`: the default `25` is almost never an upstream library's release, and a wrong release silently changes the class files. |
   | `license` | yes | An SPDX expression, as `[package] license`. Required: the consumer is now the one stating it, and the SBOM and license policy (ADR-0023) would otherwise report nothing. `NOASSERTION` is accepted and reported as unknown. |
   | `subdir` | when the package is in a subdirectory | The directory of the package in its repository. The package path must end with `/<subdir>`, and every requirement's `path` must equal it (ADR-0016 rules 1 and 2); a mismatch is an error naming both. |
   | `name` | no | As `[package] name`; default: the last segment of the package path. |
   | `module` | no | As `[package] module` (the `Automatic-Module-Name` of the jars Ingot compiles). |
   | `provides` | no | As `[package] provides`. |
   | `description` | no | As `[package] description`. |

   Sub-tables:

   | Table | Meaning |
   | :-- | :-- |
   | `[overlay."<path>".dependencies]` | The package's dependencies, with exactly the grammar of `[dependencies]`: Maven coordinates the upstream build declares (with `kind` and `optional`), and package paths (another overlaid package, or a package with its own `ingot.toml`). |
   | `[overlay."<path>".build]` | `annotation-processors` and `processor-options`, as `[build]`. The root's `[allow-processors]` must still allow them (rule 25). |

   Anything else is an error, as everywhere in manifests: no `transport`, `main`, `trust`,
   signers, `prebuilt`, `[dev-dependencies]` (the consumer never builds the library's tests) or
   `[maven-repositories]` (the root's apply to the whole build already).

3. The TOML subset gains dotted table headers (`[overlay."x"]`, `[overlay."x".dependencies]`),
   with quoted segments. The manifest schema accepts them only under `overlay`; every other
   dotted header stays an error. Dotted keys in key-value lines stay unsupported.

4. An overlay for a path that no requirement of the build list reaches is a warning
   (`ingot lock`, the language server), not an error, so removing a dependency does not break
   the build until the overlay is cleaned up.

### 2. Identity and version

5. **Identity does not change.** The package is identified by its path, fetched from the URL
   its requirements give (`git`, or the default `https://<repository>.git`). The overlay
   supplies the manifest and the tag mapping, never the URL, so it cannot redirect a package
   to another repository. When the library later ships its own `ingot.toml` (section 6), the
   identity is the same, and so are the consumer's requirements.

6. **Tag patterns.** A pattern is a string with exactly one `{version}` placeholder and
   literal text around it, from the characters git allows in a tag name minus `{`, `}`, `*`,
   `?`, `[` and `\`. A tag matches a pattern when it starts with the literal prefix, ends with
   the literal suffix, and what remains between them parses as a whole semver version
   `MAJOR.MINOR.PATCH` with an optional pre-release, exactly as Ingot parses a `v` tag without
   its `v`. Build metadata (`+...`) never matches. Matching is anchored at both ends; there is
   no other wildcard.

   Boundary rule: the character before `{version}` in the pattern must not be a digit or `.`,
   and the suffix must not start with a digit or with `.` followed by a digit. So the version
   is always the whole run of digits the tag carries at that place: `gson-parent-2.{version}`
   or `{version}1` is refused when the overlay is parsed, and a pattern cannot read
   `gson-parent-2.13.1` as `13.1.x`. Examples:

   | Upstream tags | Pattern |
   | :-- | :-- |
   | `rel/commons-cli-1.9.0` | `rel/commons-cli-{version}` |
   | `gson-parent-2.13.1` | `gson-parent-{version}` |
   | `v_2.0.16` | `v_{version}` |
   | `v1.3.0` in a monorepo, package in `jimfs` | `v{version}` |
   | `0.7.0` | `{version}` |
   | `netty-4.1.115.Final` | `netty-{version}.Final` |

   Regular expressions were rejected (alternatives). Because a mapped version is always a
   literal substring of the tag, the mapping is invertible enough for the ING-82 check
   (section 3).

   Limits of the boundary rule, stated so nobody relies on more:
   - It bounds the digits, not the pre-release. Semver pre-release identifiers may contain
     `-` and `.`, so `lib-{version}` reads `lib-1.2.3-for-2.0.0` as `1.2.3-for-2.0.0`: a
     pre-release of 1.2.3 that carries a second semver run. It is still text of the tag, and a
     pre-release is selected only when a manifest requires it (rule 9).
   - The pre-release is read greedily, up to the literal suffix. With
     `tags = ["{version}", "{version}-RELEASE"]`, the first pattern maps `1.0.0-RELEASE` to the
     pre-release `1.0.0-RELEASE`, and the second never sees the tag (rule 8). The more specific
     pattern goes first.

   `ingot overlay tags` and the language server warn when one tag matches more than one
   pattern, naming the pattern that wins and the version each would give.

7. **Subdirectories.** For an overlaid package the patterns match the repository's tag names
   as they are; the ADR-0016 prefix rule (`<subdir>/v...`) does not apply. Upstream monorepos
   tag the whole repository (`gson-parent-2.13.1` for `gson/`), and a consumer who wants the
   prefixed form writes `gson/v{version}`.

8. **Which tag maps to which version.** Each tag is mapped by the first pattern of `tags`, in
   array order, that matches it; later patterns never see it. Tags no pattern matches are
   ignored, like a non-semver tag today. When two tags map to one version:
   - if they name the same commit, the version uses the tag of the earliest pattern, and among
     tags of that pattern the smallest by bytes, so the recorded tag is deterministic;
   - if they name different commits, the version is ambiguous: a command that needs it fails,
     naming both tags and commits and asking for a narrower pattern. Versions that are not
     needed are not checked, so an old ambiguous pair does not break a build that never reads
     it.

   These choices apply to a version the lock does not pin yet. A locked version keeps its
   locked tag while that tag still exists, still maps to the locked version and still names the
   locked commit (rule 13a), so an upstream tag added later never rewrites an entry.

9. **Pre-releases and odd tags.** A pre-release is what semver parses after `-`
   (`2.0.0-alpha1`, `2.0.0-RC1`), compared and selected by ADR-0003 rule 5: only when a
   manifest requires one explicitly. Upstream qualifiers that are not semver
   (`2.0.0.Beta1`, `3.0`, `1.2.3.4`, `2.0.0+build`) do not match `{version}` and are not
   versions of the package; `ingot overlay tags` lists them as unmapped (section 9). A root
   `rev` pin of an overlaid package stays allowed, as for any package, and the overlay applies
   to the pinned commit.

10. **One overlay for every version.** MVS reads the manifest of every required version; for
    an overlaid package it reads the overlay for each, so the dependencies the overlay states
    take part in selection for every version reached. The upstream tree's own `ingot.toml`, if
    any, is never read for resolution while the overlay applies (section 6). Per-version
    overlays are not supported in this decision (open question 3): the overlay describes the
    version the consumer selects, and `ingot update` of an overlaid package prints a reminder to
    check it.

### 3. Lock

11. An overlaid package's `[[package]]` entry records:

    ```toml
    [[package]]
    path = "github.com/google/gson/gson"
    version = "2.13.1"
    source = "https://github.com/google/gson.git"
    subdir = "gson"
    tag = "gson-parent-2.13.1"
    tag-pattern = "gson-parent-{version}"
    overlay = "sha256:3b1f...c2d0"
    overlay-compile = "sha256:90ae...41b7"
    commit = "257bee9eff81889893ca02a6925aa1b620378e9e"
    hash = "sha256:..."
    dependencies = []
    ```

    - `tag` is the real upstream tag; `version` is the mapped version.
    - `tag-pattern` is the pattern that mapped it, written only for a tagged entry.
    - `overlay` is the overlay digest and `overlay-compile` the compile digest (rule 11a).
    - `hash` is the content hash of the upstream tree as today (the subdirectory for a
      subdirectory package); an upstream `ingot.toml` in it is hashed like any other file.
      Together, `hash` and `overlay` cover what is built.

    The new fields are optional and written only for overlaid packages, so every other entry
    is byte for byte as before and `lock-version` stays `1`, as for `subdir` and `signer`. That
    is safe because every released reader refuses unknown keys in `[[package]]`
    (`Lockfile.entry`), so a release before the one that implements this fails on such a lock
    instead of building the package without its overlay. Its message today is "unknown key";
    step 3 makes it say that the lock may come from a newer Ingot and to upgrade, for the
    releases that follow.

11a. **The two digests, byte for byte.** Both are SHA-256 over a sequence of tokens computed
    from the parsed overlay, never from the TOML text, so comments, whitespace, quoting and key
    order in the file do not count.

    - A token is the length in bytes of a UTF-8 string in decimal ASCII, then `:`, then the
      string: `4:java` then `1:8`. No separator or escape is needed, and no sequence of tokens
      can be read two ways.
    - A field is the token of its name, the token of its count of values in decimal, then the
      tokens of its values. A scalar field has count `1`; a list may have count `0`.
    - Every field is written with its effective value, defaults made explicit: `name` is the
      last segment of the path when absent; `subdir`, `module` and `description` are the empty
      string when absent; a dependency's `kind` is `compile`, `optional` is `false`, `path` is
      the empty string, and `git` is the URL Ingot would use (the default
      `https://<repository>.git` when absent). Writing a default explicitly does not change a
      digest.
    - Order: fields in the order of the table below; inside a field, values sorted by bytes
      where order has no meaning (`provides`; dependencies, by key) and kept as written where it
      has (`tags`, whose order is priority; `annotation-processors`, whose order is the
      processor path; `processor-options`, passed to `javac` in order). A dependency is one
      value made of six consecutive tokens: key, version requirement, kind, optional, path, git.
    - The sequence starts with the token of the domain string and ends after the last field.

    | Digest | Lock field | Domain | Fields, in order |
    | :-- | :-- | :-- | :-- |
    | Overlay digest | `overlay` | `ingot.overlay/1` | `subdir`, `name`, `module`, `java`, `license`, `description`, `provides`, `tags`, `dependencies`, `annotation-processors`, `processor-options` |
    | Compile digest | `overlay-compile` | `ingot.overlay-compile/1` | `subdir`, `name`, `module`, `java`, `provides`, `dependencies`, `annotation-processors`, `processor-options` |

    The overlay digest covers every field; the lock, `inputs` and `--locked` compare it. The
    compile digest leaves out what cannot change a compiled jar (`license`, `description`, and
    `tags`, whose effect on the commit is already in the tree hash); the output key uses it
    (rule 15), so a license or description fix keeps cache hits. Both domains are versioned: a
    new field means a new domain, never a silent change. The test plan pins golden vectors for
    both.

12. **The ING-82 version-to-tag check stays, generalised.** Reading a lock:
    - an entry without `overlay` is checked as today (`Version.fromTag(tag, subdir)`);
    - an entry with `overlay` and a `tag` must have a valid `tag-pattern` (section 2 grammar,
      boundary rule included), the tag must match it, and `version` must be exactly the
      version the pattern maps the tag to; otherwise the lock is refused with "regenerate the
      file with `ingot lock`";
    - `tag-pattern` without `overlay`, `overlay` without `overlay-compile` or the reverse, and
      a malformed digest are refused.

    Because a mapped version is a literal substring of the tag under the boundary rule, a lock
    still cannot call the commit of `gson-parent-2.10.0` version `9.9.9`: whatever pattern an
    edited lock names, the version it yields is digits the tag itself carries. That the pattern
    is one of the overlay's is checked by `--locked` (rule 13) and, where the manifest is not
    read, by the export policy's base-lock rule (rule 26).

13. **`--locked`.** The `inputs` digest gains, only when the root has overlays, one line per
    overlay: its path and digest. So any change of an overlay makes `inputs` stale, the fast
    path does not apply, and resolution runs; `--locked` then fails when an entry's `overlay`,
    `tag-pattern` or `tag` differs from what resolution gives, with a message naming the
    package and saying the overlay changed. A root without overlays keeps its digest and its
    fast path across the upgrade. Settled packages (ING-40) gain one condition: the lock entry
    has the same overlay digest as the manifest, and the mirror's tag of the locked version,
    mapped by the locked pattern, names the locked commit.

13a. **Locked tags are stable.** Wherever a lock is present (`ingot lock`, `--locked`, settled
    packages, and the comparison `--refresh` makes with the existing lock), the tag of a locked
    version is chosen this way:
    - if the locked `tag` still exists, still matches a pattern of the overlay that maps it to
      the locked version, and still names the locked commit, it is kept, even when upstream
      has since added a same-commit tag that rule 8 would rank first. A new alias never shows
      up as a lock diff and never fails `--locked`;
    - if another tag now maps to the locked version but names a different commit, the locked
      entry stays authoritative: `--locked` passes and `ingot lock` keeps the entry, both with
      a warning naming the new tag and its commit. This is not an ambiguity error (rule 8
      applies to versions the lock does not pin): the lock already records which commit this
      version is, and a new upstream tag must not break a locked build;
    - if the locked tag was moved to another commit or deleted, the moved or deleted tag rule
      of ADR-0004 applies unchanged.

    Raising the requirement to another version, or removing the entry by hand, applies rule 8
    afresh.

14. Adding an overlay to a package already locked from a fork, or removing one, changes the
    entry's path or fields and is an ordinary reviewed lock diff; nothing migrates silently.

### 4. Cache key and prebuilt jars

15. **The compile digest enters the planned output key.** `OutputCache` adds a line
    `overlay <path> sha256:<hex>`, with the compile digest (rule 11a), for the package when it
    is overlaid, and one for each overlaid package of its compile closure (the closure's
    outputs depend on their `java` and `module`). Packages with no overlaid package in their
    closure keep their keys, so existing caches keep their hits, and an edit of an overlay's
    `license`, `description` or `tags` keeps them too. The effective key (ADR-0032) is derived
    from the planned key and so covers the overlay; cache directories (ING-33) recompute keys
    from the lock, which carries `overlay-compile`. Verification records of trees are keyed by the tree and do not change:
    the overlay is not part of the tree.

16. **Overlaid packages are never eligible for prebuilt jars in this decision.** ADR-0027 rests
    on the signer vouching for a jar compiled with the package's own manifest; an overlay is
    the consumer's manifest, which the signer never saw, so an `ingot-prebuilt:` statement in
    an upstream tag (if one ever appears) does not describe the jar the consumer would compile.
    `ingot lock` notes "prebuilt: not used for an overlaid package" once when
    `[prebuilt] use = "signed"`, and builds compile from source. The extension point is
    reserved: a later ADR may accept a statement carrying `overlay=sha256:<hex>` equal to the
    consumer's overlay digest, which is how a signer would publish an overlay. Until then the
    statement parser keeps refusing unknown fields, so nothing relaxes by accident.

16a. **A package compiled against an overlaid package is not eligible either.** A signed
    prebuilt jar of an ordinary package whose compile closure contains an overlaid package is
    ineligible in v1.0.0, and is compiled from source with the same note. The ADR-0027 closure
    line `<path> <version> <commit> release <java>` names the closure member's commit and
    release but not its overlay, so the publisher may have compiled against that member with
    another `module`, other dependencies or other processors than the consumer's overlay gives,
    and the statement would still match. Future work, not decided here: add the member's
    compile digest to its closure line (`... overlay sha256:<hex>`), so such a jar is eligible
    exactly when publisher and consumer used the same overlay. That changes the statement
    format and needs its own decision.

### 5. Transitivity and workspaces

17. **Only the root's overlays apply**, for every occurrence of the path in the build list,
    transitive ones included, as `[allow-processors]` and `[trust-packages]` do. An overlay
    changes what is compiled; a dependency must not decide that for its consumer, any more than
    it may allow a processor or trust a key.

18. **Overlays of dependencies are suggestions, never applied.** A package's manifest may
    contain `[overlay]` tables (it needs them when it is the root of its own build). When
    resolution reaches a package path that has no root overlay and cannot be read as a package,
    because it has no usable tags (no semver tag, so no version) or because the tree at the
    selected version has no `ingot.toml` (jspecify has `v1.0.0` but no manifest), it fails as
    today, and the error now names every package of the build list whose manifest suggests an
    overlay for that path. Adoption is one step:
    - **interactively**, `ingot lock` in a terminal lists the suggestions for each such path
      (the suggesting package and the overlay as a diff) and offers to adopt them, with the
      guided, localised prompts of ADR-0029 and ADR-0033. On yes it writes the overlay into the
      root `ingot.toml`, prints the edit and resolves again; on no it fails as above;
    - **non-interactively** (CI, scripts, no terminal) nothing prompts:
      `ingot overlay adopt --all` adopts every suggestion for every path that needs one, and
      `ingot overlay adopt <path> --from <package>` adopts one; `ingot lock` then runs as usual;
    - when two packages suggest different overlays for one path, nothing chooses between them:
      the prompt shows both, and `--all` fails naming them unless `--from` picks one;
    - `--locked` never prompts and never writes.

    Each adoption is an explicit manifest edit, reviewed like any other. `ingot why` shows
    when the root's overlay differs from a dependency's suggestion; nothing else warns, so
    suggestions do not become noise.

19. **This keeps MVS a function of the root.** With root-only overlays the manifest read for a
    `(path, commit)` is fixed by the root for the whole resolution. Honouring dependencies'
    overlays would make it depend on which manifest reached the path first (breadth-first
    order, `INGOT_JOBS`) or need a precedence among overlays that MVS has no basis for:
    overlays are not versions and have no order. Conflicts therefore cannot arise: there is
    one overlay per path, the root's.

20. **Workspaces share the root's overlays.** In a workspace the root's overlays apply to the
    root and every member. A member may declare overlays (for its `--no-workspace` view, which
    is how its consumers see it), but each must have the same digest as the root's overlay for
    that path; a member overlay the root lacks, or one that differs, is an error naming both
    manifests and lines. This keeps one lock with one overlay per path.

### 6. Precedence over an upstream `ingot.toml`

21. **The overlay wins, with a warning.** When the tree at the selected commit carries its
    own `ingot.toml` (at the package directory), the root's overlay still applies, because it
    is the consumer's explicit, reviewed statement and the lock records it. `ingot lock`,
    `ingot outdated` and the language server warn once per package: "upstream ships
    `ingot.toml` at `<tag>`; the overlay at `ingot.toml:<line>` takes precedence; remove it to
    use the upstream manifest". `--locked` does not fail on the warning, so an upstream release
    never breaks a locked build. `--strict` (opt-in, on `ingot lock`, for CI that wants a
    decision forced) turns this warning, and the warnings of rule 13a, into failures. Switching to the upstream manifest is removing the overlay
    and running `ingot lock`: the entry loses `overlay` and `tag-pattern`, may change `tag`
    (`gson-parent-2.14.0` to `gson/v2.14.0`) and commit, and is reviewed as any lock diff.
    Upstream adopting `v` tags without a manifest needs nothing: add `v{version}` to `tags`.

### 7. Trust

22. **The trust policy applies to an overlaid package exactly as to any other package.** The
    overlay cannot carry trust keys (rule 2), cannot change the mode, and adds no implicit
    rule. In `require` mode, an overlaid package that no rule matches fails, and one whose tag
    is unsigned fails unless a rule says `"unsigned"` for it. Upstream tags that are signed
    (OpenPGP or SSH) verify through `git verify-tag` as today, and the `signer` is recorded.

23. **`bind = "message"` is not weakened.** Upstream tags carry no `ingot-package:` line, so an
    overlaid package under a bound rule fails as unbound, in `require` mode, exactly as an
    unbound tag does today. To consume an upstream-signed tag, the consumer adds a rule for
    that exact package path without `bind` (the most specific rule wins); `ingot lock` prints
    that line in its error. The relaxation is then a visible edit of `[trust-packages]`,
    reviewed as trust, and never a side effect of the overlay. A prefix or `*` rule with `bind`
    keeps protecting every other package.

    The cost of that rule is real, and `trust.md` states it (step 3). Without `bind`, a tag of
    the same name signed by the same key on a sibling repository would also pass for this path
    (the ADR-0022 risk), so the exact rule should name keys used only for this upstream. And
    most upstream projects do not sign tags with a key a consumer can pin, so for most overlaid
    packages the realistic rule is `"unsigned"`: the package is then trusted on its host and
    the lock alone, as every package is in `off` mode, and the lock records no signer.

24. The signature covers the upstream tag and therefore the tree; it never covers the overlay,
    which the consumer wrote. `trust.md` says so, and `ingot why` shows both: who signed the
    tree, and that the manifest is the consumer's overlay.

### 8. Security and review

25. **An overlay is a change of what is compiled, made in `ingot.toml`.** A pull request that
    edits an overlay can point the package at another subdirectory, map another tag to a
    version, change `java`, add a Maven dependency or an annotation processor. Each is visible:
    - in the `ingot.toml` diff, which already holds `[trust*]` and `[allow-processors]` and
      should be owned by CODEOWNERS (the guide says so);
    - in the lock diff: `overlay`, `tag`, `tag-pattern`, `subdir` and `commit` of the entry;
    - in `ingot lock`'s output, which prints one line per changed overlay naming the fields
      that changed (`java 8 -> 9`, `+maven:...`, `tags`);
    - a new processor still needs a new `[allow-processors]` line (rule 2), so a processor
      added through an overlay is two reviewed edits, as for any package.

26. **Pre-merge export (ADR-0034).** The worker reads only the lock, never the pull request's
    `ingot.toml`, so it cannot see the overlay, only its digest and the pattern. The overlay
    cannot change the URL (rule 5), so host and prefix rules keep bounding what the worker
    reads. Two additions:
    - the rule `tag` (host tags name the locked commit and version) maps the host's tags with
      the entry's `tag-pattern` for overlaid entries, instead of `Version.fromTag`;
    - in `packages = "base"` mode, an entry whose `overlay` or `tag-pattern` differs from the
      base lock entry, or that gains or loses an overlay, is refused with the new rule name
      `overlay` unless a maintainer names it with `--allow-new`. A changed overlay is a change
      of what the bundle stands for, so it gets the same gate as a new package. An overlay
      that changes only the compile settings of an unchanged commit still changes nothing the
      worker reads, but the maintainer sees it before export.

    The recipe's first job (no credentials) also prints the diff of the `[overlay.*]` tables of
    the base and head `ingot.toml`, read by SHA as text, so the reviewer approves the overlay
    and not only its digest.

27. Nothing of an overlay is executed. Upstream build files (`pom.xml`, `build.gradle*`,
    `settings.gradle*`) in an overlaid tree are data that no resolution or build step reads;
    the bridges must not pick them up (implementation step 5 checks it with a hostile build
    file). Tooling that suggests an overlay reads some of them as text (section 9) and never
    runs them.

### 9. Tooling

28. **`ingot overlay`**, a new command group, guided and localised like `ingot init`
    ([ADR-0029](./0029-guided-adoption.md), [ADR-0033](./0033-localised-guided-cli.md)); there is
    no `ingot add` today (open question 6):
    - `ingot overlay suggest <path> [--git <url>] [--path <subdir>]` lists the upstream's tags
      (one host read through `GitRunner`), proposes patterns that cover the most tags with
      the fewest patterns (common prefixes and suffixes around a semver run), and reads, at
      the newest mapped tag and as text only: `pom.xml` for `maven.compiler.release` (or
      `source`/`target`), `<licenses>`, `Automatic-Module-Name` and `<dependencies>` with
      literal versions or properties of the same file (scopes mapped to kinds as in
      [eligibility.md](../eligibility.md)); `module-info.java` (then `java` at least `9`); Kotlin
      sources (then a warning, ING-111). Gradle build scripts are code and are not parsed; their
      values are asked for. It prints the table as a diff; `--yes` writes it. What it could not
      determine is left out and named, never guessed.
    - `ingot overlay tags <path>` shows every tag with the version it maps to, the pattern that
      mapped it, the unmapped tags and ambiguous versions, from the mirror (`--refresh` reads
      the host).
    - `ingot overlay adopt <path> --from <package>` copies a dependency's suggested overlay, and
      `ingot overlay adopt --all` every suggestion a path of the build list needs (rule 18).
    - The resolution error for a package without `ingot.toml` or semver tags points at
      `ingot overlay suggest`.
29. **Language server**: schema completion and hover for `[overlay."..."]` keys; completion of
    the header with dependency paths; diagnostics for a malformed pattern, a pattern that maps
    no tag of the mirror, an ambiguous version, a `subdir` mismatch, an unused overlay, a member
    overlay that differs from the root's, and the upstream `ingot.toml` warning; hover on
    `tags` shows the mapped versions; code actions "Suggest an overlay" and "Adopt the overlay
    of <package>". The server reads mirrors only, never a host, on a keystroke.
30. **`ingot why` and `why-not`** state that the manifest is the root's overlay (file and
    line), the upstream tag and the pattern that mapped it; `why-not` explains a version that
    no pattern maps or that is ambiguous.
31. **`ingot outdated` and `ingot update`** list and raise versions through the patterns;
    freshness records keep the raw tags of repositories that hold an overlaid package.
32. **SBOM and licenses** (ADR-0023): the component of an overlaid package carries the
    overlay's license as concluded by the consumer, not declared by the package (CycloneDX
    `acknowledgement: "concluded"`; SPDX `licenseConcluded`, with `licenseDeclared` as
    `NOASSERTION`), the upstream tag, and a property `ingot:overlay` with the digest.
    `ingot licenses` marks such licenses as stated by the consumer.
33. **`ingot.model/1`** gains, additively, `packages[].overlay` (the digest; absent otherwise).
    `name`, `module`, `java`, `dependencies`, `maven` and kinds of an overlaid package come from
    the overlay, so the bridges and `ingot ide sync` need no overlay logic (ADR-0006).
34. **The corpus** (ING-78) switches the entries that need no adaptation (commons-cli,
    commons-text, jimfs, slf4j-simple, and picnic, whose outcome stays "not supported") from a
    throwaway repository to an overlay in the consumer, requiring the real upstream path and
    URL. The fetch step keeps checking that the upstream tag names the pinned commit, and the
    lock step checks that `ingot.lock` records that commit and tag. gson and jspecify need a
    change to the library's files, which an overlay does not carry; they keep their throwaway
    repository until local patches (ADR-0025) or an overlay file mechanism exist (open
    question 4).

### 10. Out of scope

- Running an upstream build (Maven, Gradle, Ant, scripts) in any step, including suggestion.
- Code generation and adaptations: templates, version classes, moved files. Overlays carry no
  files; ADR-0025 patches are the planned path, and when they land, a patch applies to the
  tree after the overlay selects it, with the patch hash in the lock and in the key.
- Kotlin, Scala and Groovy sources (ING-111).
- Organisation-wide overlay files and an overlay registry (open question 5).
- Per-version overlays (open question 3) and two-part versions (open question 1).

## Migration and compatibility

- **No change for packages with `ingot.toml`.** A project without overlays has the same
  manifests, the same `inputs` digest, the same lock bytes, the same output keys, the same
  model, and the same behavior of every command. Tests pin this (test plan, item 1).
- A project that adds its first overlay needs every machine and CI job on the release that
  implements this ADR: older releases refuse the manifest (`[overlay]` is an unknown table) and
  the lock (unknown keys), and do not build the package wrongly.
- A published library whose manifest contains `[overlay]` tables (rule 18) needs its consumers
  on that release too, as `[build]` needed 0.7.
- Consumers of a fork with `provides` move to an overlay by replacing the dependency on the
  fork's path with the upstream path, adding the overlay (with the same `provides`), and
  running `ingot lock`. Package path, source, tag and commit change in the lock; it is a
  reviewed diff, and the signer may change (`--accept-signer`).

## Test plan

Behavior only; no test reads source or documentation text. Git tests build real repositories
with `GitFixture`, with tags such as `rel/lib-1.2.0`, `lib-parent-1.2.0`, `v_1.2.0` and no
`ingot.toml`.

1. **Compatibility**: for existing fixtures without overlays, the lock bytes, `inputs`, model
   and output keys are unchanged (golden comparisons from the current release's behavior).
2. **Parsing**: every key of the overlay, the required ones missing, unknown keys and tables,
   dotted headers accepted under `overlay` only, the `subdir` and path rules, an overlay in a
   non-root package parsed but not applied.
3. **Patterns**: the grammar and the boundary rule (refused patterns listed above); mapping of
   the corpus tag shapes; pre-release, build metadata and four-part tags; first-pattern
   priority; same-commit duplicates choose a deterministic tag; different-commit duplicates
   fail only when needed. A property test over generated tags and patterns: a mapped version is
   always a substring of the tag and always parses back to itself.
4. **Digests**: golden byte vectors for both digests; insensitive to comments, key order,
   whitespace and explicitly written defaults; the overlay digest sensitive to every field, the
   compile digest to every field it lists and not to `license`, `description` or `tags` (one
   mutation per field); values containing `:` and digits that would collide under naive
   concatenation give different digests.
5. **Resolution**: an overlaid package without `ingot.toml` and with prefixed or odd tags
   resolves by MVS; overlay dependencies (Maven and git) are traversed for every required
   version; `provides` substitution through an overlay; a dependency's overlay is not applied
   and appears in the error with the adopt command; workspace member overlays equal to,
   missing from, or differing from the root's; an upstream `ingot.toml` is ignored with the
   warning; a root `rev` with an overlay.
6. **Lock**: the new fields written only for overlaid packages; the parser refuses a version
   that is not the mapped version, a pattern that does not match its tag, a pattern breaking
   the boundary rule, a pattern without an overlay; `--locked` fails after each kind of overlay
   edit and passes after a comment edit; settled packages and the fast path with overlays;
   a moved upstream tag is still an error. Locked tag stability: an added same-commit alias
   that sorts first changes nothing and passes `--locked`, also on the settled path and with
   `--refresh`; a new tag on another commit for a locked version warns and passes `--locked`,
   and fails with `--strict`. The released parser refuses a lock with the new keys (a fixture
   lock), and the new parser's message for an unknown key suggests an upgrade.
7. **Cache**: the key changes with `java`, `module`, dependencies and processors of the overlay
   and of an overlaid closure member; unchanged keys for packages outside any overlaid closure;
   cache directory export and import recompute the key.
8. **Prebuilt**: an overlaid package with `[prebuilt] use = "signed"` is compiled from source
   and noted, even with a statement in its tag; so is a signed ordinary package whose compile
   closure contains an overlaid package (rule 16a).
9. **Trust**: an upstream tag signed with an SSH key (fixture) verifies under an exact rule and
   records the signer; under a bound prefix rule it fails as unbound in `require` mode and is
   reported in `report` mode; an unmatched overlaid package fails in `require`; nothing in the
   overlay changes the outcome. Mutation check: dropping the unbound refusal for overlaid
   packages makes a test fail.
10. **Export policy**: base-lock mode refuses a changed, added or removed overlay (rule
    `overlay`) unless `--allow-new`; the `tag` rule maps host tags with the entry's pattern and
    refuses a pattern that maps the host tag to another version or commit.
11. **Bridges**: the Gradle plugin (TestKit, and the floor JDK job) and the Maven extension
    build a consumer of an overlaid package in source and binary modes; a tree carrying a
    `build.gradle`, `settings.gradle` and `pom.xml` that fail when evaluated does not affect
    the build.
12. **Tooling**: `ingot overlay suggest` on fixture repositories with a `pom.xml` (literal and
    property versions, scopes, licenses, compiler release) and with only Gradle files; `tags`
    and `adopt` output (`--all`, `--from`, conflicting suggestions); the interactive offer of
   `ingot lock` with a scripted terminal, and its absence without one; the resolution error of
   a package with `v` tags and no `ingot.toml`, naming the suggestions; `why`, `why-not`, `outdated`, `update`; SBOM in CycloneDX and SPDX;
    language server diagnostics, completion and code actions; the native smoke test when a
    resource or reflective call is added.
13. **Corpus**: the switched entries reach their claimed outcomes in the weekly workflow, and
    `corpus-selftest.sh` covers an overlay whose tag no longer names the pinned commit.

## Implementation breakdown

Each step is one pull request against `main`, with its documentation, under ING-112 or a
follow-up id, in this order; steps 5 and 6 may each split into several pull requests. Every
step keeps `./gradlew check` and the floor JDK job green. Steps marked **before freeze**
change a contract (the manifest and its schema, the lock format, `ingot.model/1`, or a JSON
output under `schemas/`) and must merge before the v1.0.0 contract freeze; every such change
is additive.

1. **Core model and parse** (before freeze). Dotted table headers in the TOML parser (JDK only); `Overlay`
   and `TagPattern` in `ingot-core` (`manifest`); both digests (rule 11a); the JSON schema of
   `ingot.toml` (`schemas/ingot.toml.schema.json`); `docs/manifest.md#overlays`.
   *Acceptance*: test plan items 2 to 4; manifests without `[overlay]` parse to equal objects;
   no behavior change yet.
2. **Resolution and tag mapping** (before freeze). Raw tag listing for repositories with an overlaid package
   (mirror, `ls-remote`, freshness records); mapping and ambiguity; the overlay as the
   manifest of every version; root-only application, dependency suggestions and the adopt hint
   in the error (missing tags and missing `ingot.toml`); `ingot overlay adopt`, with `--all`,
   and the interactive offer of `ingot lock`; workspace rules; the upstream `ingot.toml` warning; `ingot.model/1`
   `packages[].overlay` and its schema; `outdated` and `update` through patterns.
   *Acceptance*: item 5 and the resolution part of item 12; `ingot resolve` and
   `ingot model` work on an overlaid fixture; item 1 holds.
3. **Lock** (before freeze). `overlay`, `overlay-compile` and `tag-pattern` fields; the
   generalised ING-82 check; the unknown-key error of `[[package]]` saying the lock may come
   from a newer Ingot and to upgrade; `inputs` lines; settled-package and fast-path
   conditions; locked tag stability (rule 13a) and `--strict`; `--locked` messages; the
   `ingot lock` summary of changed overlays; the export policy's `tag` and `overlay` rules and the recipe's
   overlay diff; `docs/lockfile.md` (there is no lock JSON schema under `schemas/` today; if
   the freeze adds one, it carries these fields), `docs/trusted-export.md`, `docs/trust.md`
   (sections 7 and 8, including the cost of an exact rule without `bind`); the overlay marker
   in the `ingot trust` output and `schemas/ingot.trust-1.schema.json`, additively.
   *Acceptance*: items 6, 9 and 10; mutation of the version-to-tag guard shown failing a test.
4. **Cache key and prebuilt.** `overlay` lines (compile digest) in the planned key; prebuilt
   ineligibility of overlaid packages and of packages compiled against one (rule 16a), and
   the note; cache directory transport; `docs/store.md`, `docs/prebuilt.md`, `docs/cache.md`.
   *Acceptance*: items 7 and 8; existing cache tests unchanged.
5. **Bridges and IDEs.** Gradle plugin and Maven extension consume overlaid packages through
   the model, in source and binary modes, never reading upstream build files; `ingot ide
   sync`; the IntelliJ plugin (`ingot-intellij`, a separate build): overlay keys in its
   `ingot.toml` support, and overlaid packages shown from the model. May split per bridge.
   *Acceptance*: item 11, including the floor JDK job, and
   `./gradlew -p ingot-intellij check verifyPlugin`.
6. **Tooling** (before freeze for the JSON outputs). `ingot overlay suggest|tags` (localised
   messages); `why`/`why-not`; `outdated`; SBOM and `licenses`; language server; the additive
   fields of `schemas/ingot.why-1`, `ingot.why-not-1`, `ingot.outdated-1` and
   `ingot.licenses-1` (overlay digest, upstream tag and pattern, concluded license); native
   image metadata; `docs/commands.md`, `docs/why.md`, `docs/sbom.md`,
   `docs/ide-integration.md`. May split per command.
   *Acceptance*: item 12; `nativeSmokeTest` green when it applies.
7. **Corpus and docs.** Switch commons-cli, commons-text, jimfs, slf4j-simple and picnic to
   overlays; `scripts/corpus.sh` and its self-test; `docs/eligibility.md` (the "what every
   library needs first" section and the known limit); a README change proposed in the pull
   request body for the maintainer; this ADR moved to Accepted with the implemented state.
   *Acceptance*: item 13; the Compatibility corpus workflow green on the branch.

## Consequences

### Positive

- A consumer uses an upstream library at its real path and tags, with no fork, no commit
  upstream and no publishing step; the corpus drops five throwaway repositories.
- What is compiled stays fully recorded: tree hash, overlay digest and the real tag, in the
  lock and in the output key.
- MVS, the lock's guarantees, the ING-82 check, the trust policy and the export policy keep
  their meaning; nothing about an overlay is implicit for anyone but the root.
- When the library adopts Ingot, removing the overlay is the whole migration.

### Negative

- The consumer now maintains a manifest for someone else's library: its `java`, `license`
  and dependencies can drift from upstream across versions, and one overlay serves every
  version.
- Libraries that depend on an overlaid library cannot pass the overlay on: each consumer adopts
  it, one explicit edit per consumer.
- Upstream pre-release labels compare by semver rules (`RC10` before `RC2`), which may differ
  from upstream's intent; they are selected only when required explicitly.
- More surface in `ingot.toml` and the lock, a new command group, and one more export policy
  rule.

### Risks

- A wrong overlay (a wrong `java`, a missing dependency) compiles a different library than
  upstream publishes. Mitigation: `ingot overlay suggest` reads the upstream build data, and
  the overlay is reviewed with the lock diff summary; `provides` keeps the published jar off
  the class path, so the difference is the consumer's to see in its own tests.
- A pattern maps a tag the consumer did not mean (an upstream tag of another product in a
  monorepo with a similar prefix). Mitigation: anchored patterns, the boundary rule, ambiguity
  errors, `ingot overlay tags`, and the real tag in the lock.
- An overlay change slipped through review changes compiled code. Mitigation: section 8, and
  base-lock export refusing a changed overlay without a maintainer.
- Upstream tags that move or are deleted: handled as any tag (ADR-0004 rule 3).

## Alternatives Considered

- **A separate file** (`ingot.overlays.toml`, or one file per package under `overlays/`):
  rejected. It is one more file to discover, pin into `inputs`, give a schema and language
  server support, and review; the root manifest already holds the other root-only decisions
  that change what is compiled or trusted. An organisation file pinned by hash, like the trust
  policy file, stays possible on top (open question 5).
- **`[[overlay]]` with a `package` key**: avoids the parser change, but dependencies would be
  one-line inline tables (the TOML subset has no multi-line inline tables) or a second array
  keyed by package, both harder to read and review.
- **Regular expressions for tags**: rejected. Hard to read in review, a denial-of-service
  surface on long tag lists, ambiguous captures, and a version that need not be a substring of
  the tag, which would defeat the ING-82 check without the manifest.
- **One overlay digest for the lock and the cache key**: simpler, but a license or
  description fix would recompile every package whose closure holds the overlaid package;
  rejected for the two digests of rule 11a.
- **Always re-choosing the tag of a locked version by rule 8**: an upstream alias added later
  would rewrite the lock or fail `--locked`; rejected for rule 13a.
- **A plain `tag-prefix`**: too weak for suffixes (`.Final`) and covered by the pattern.
- **`rev` only**: no versions, so no MVS, `outdated` or `update`, and allowed only in the root.
- **A distinct identity for overlaid packages** (an `overlay:` prefix): rejected; switching to
  the upstream manifest would change identity and every requirement in the graph.
- **Honouring dependencies' overlays, root first**: rejected (rule 19): a dependency would
  choose what its consumer compiles, the manifest of a commit would depend on traversal order,
  and two dependencies' overlays have no MVS answer.
- **The upstream `ingot.toml` wins, or the two are merged**: rejected. An upstream release
  would silently change what is compiled and the tag mapping, and a merge has no clear meaning
  for `java` or dependencies.
- **Deriving the manifest from `pom.xml` at resolution time**: rejected. Parent POMs,
  properties, profiles and imported BOMs need Maven's model builder and remote parents, which
  makes resolution depend on Maven repositories and is not deterministic from git alone; and
  Gradle builds are code. It is kept as a suggestion tool only.
- **Overlays implying `[allow-processors]`**: rejected for now: one consent mechanism for every
  processor keeps policy review in one table (open question 2).
- **A tag binding for upstream tags (`bind = "tag"`)**: rejected for now; it would accept a
  tag name chosen by the upstream as a binding to a path chosen by the consumer, which is not
  what `bind = "message"` proves. The exact-path rule is the explicit alternative.
- **Prebuilt jars for overlaid packages on the upstream signer's word**: rejected (rule 16).

## Open questions for the maintainer

1. Two-part upstream versions (`3.0`, `1.9`): add a `{version}` variant that pads to `.0`, at
   the cost of two tags (`1.9`, `1.9.0`) mapping to one version? Proposed: not in v1.0.0.
2. Should an overlay's `[overlay.X.build]` processors still need `[allow-processors]`?
   Proposed: yes, one consent table.
3. Per-version overlays (dependencies that change across upstream versions)? Proposed: no;
   one overlay per path, with the reminder on `ingot update`.
4. gson and jspecify need files changed: wait for ADR-0025 patches, or let an overlay carry
   added files? Proposed: wait; overlays stay manifests only.
5. Organisation-wide overlays: a policy file pinned by hash, like `[trust] policy`? Proposed:
   later, after usage data.
6. Add an `ingot add <path>` command (which would call `ingot overlay suggest` when needed), or
   keep `ingot overlay suggest` and the language server action? Proposed: the latter for v1.0.0.
7. Is `license` mandatory, or may it be omitted and reported unknown? Proposed: mandatory,
   `NOASSERTION` allowed.
8. Answered in review: an upstream `ingot.toml` under an overlay is a warning, with an opt-in
   `--strict` for CI (rule 21).
9. Pre-merge export: a changed overlay refused in base-lock mode without `--allow-new`, as
   proposed, or allowed because the worker reads nothing new?

## References

- Tracking: ING-112 ([#217](https://github.com/romulofebasi/ingot/issues/217)); found by
  ING-78 ([#157](https://github.com/romulofebasi/ingot/issues/157)); ING-82
  ([#161](https://github.com/romulofebasi/ingot/issues/161)); ING-111
  ([#216](https://github.com/romulofebasi/ingot/issues/216)); ADR-0025 local patches (ING-53)
- [ADR-0002](./0002-package-identity-and-versions.md), [ADR-0003](./0003-minimal-version-selection.md),
  [ADR-0004](./0004-lockfile-as-integrity-record.md), [ADR-0006](./0006-ingot-model-integration-contract.md),
  [ADR-0014](./0014-toml-manifests.md), [ADR-0016](./0016-subdirectory-packages-and-workspaces.md),
  [ADR-0020](./0020-annotation-processors.md), [ADR-0022](./0022-signed-tags-and-trust-policy.md),
  [ADR-0023](./0023-sbom-and-license-policy.md), [ADR-0025](./0025-local-patches.md),
  [ADR-0027](./0027-prebuilt-binaries-bound-to-signed-tags.md), [ADR-0029](./0029-guided-adoption.md),
  [ADR-0032](./0032-outputs-keyed-by-the-effective-class-path.md), [ADR-0033](./0033-localised-guided-cli.md),
  [ADR-0034](./0034-pre-merge-export.md)
- [eligibility.md](../eligibility.md), [manifest.md](../manifest.md), [lockfile.md](../lockfile.md),
  [trust.md](../trust.md), [trusted-export.md](../trusted-export.md), `corpus/`
- Code: `ingot-core` `lock/Lockfile.java` (`entry`, the version-to-tag check),
  `output/OutputCache.java` (planned key), `toml/TomlParser.java` (`header`),
  `manifest/ManifestParser.java`, `Workspace.checkHostTags`
