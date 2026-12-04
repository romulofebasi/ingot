# ADR 0027: Prebuilt binaries, bound to signed tags

## Status

Accepted (ING-19). Private repositories and other hosts are [ING-62](https://github.com/romulofebasi/ingot/issues/130); packages with Maven artifacts or processors, workspace members and a per-package opt-in are [ING-63](https://github.com/romulofebasi/ingot/issues/131); a reproduced-build voucher is ING-55.

## Date

2026-12-04

## Context

Binary mode compiles every git package once per machine ([ADR-0009](./0009-usage-modes.md),
ING-32), and cache directories carry those outputs between machines that trust each other
(ING-33, [cache.md](../cache.md)). The first machine still compiles everything. ING-19 asks for
the next step: a package publishes its jar as an asset of its git host's release, and consumers
download it instead of compiling.

A binary is not the source the lock pins. The lock proves the content of the source tree
([ADR-0004](./0004-lockfile-as-integrity-record.md)); nothing in it describes a jar, and a jar
cannot be checked against the source without compiling the source, which is the work the asset
is meant to save. So the question is who vouches that an asset corresponds to the locked commit,
and how a consumer that does not trust that voucher keeps building from source.

Constraints: the core depends on the JDK only and runs git through `GitRunner`
([ADR-0005](./0005-jdk-only-core-and-system-git.md)); integrations never resolve
([ADR-0006](./0006-ingot-model-integration-contract.md)); signed tags and the trust policy of
[ADR-0022](./0022-signed-tags-and-trust-policy.md) already verify, per package, that a trusted key
signed a tag object naming the locked commit; decision 5 of ADR-0022 (rebuilding to compare,
ING-55) is still proposed.

## Decision

1. **The signer of the tag vouches for the asset.** A package declares its prebuilt jar in the
   message of its signed release tag, one line:

   ```text
   ingot-prebuilt: <package path> <version> java=<release> recipe=<n> closure=sha256:<hex> jar=sha256:<hex> sources=sha256:<hex>
   ```

   git signs the tag object, message included, so the line is covered by the signature that the
   trust policy verifies. A consumer uses an asset only when every one of these holds:

   - it opted in (rule 4) and the trust mode is not `off`;
   - the lock records a `signer` for the package, so the tag was verified against a rule of the
     consumer's own policy, and the statement was read from that verified tag object;
   - the statement names the package path and version of the lock entry (a statement made for a
     sibling package or another version is never accepted, whatever ING-60 decides for tags);
   - the asset is eligible (rule 3);
   - when it is used, the tag object is read from the mirror and verified again (never from a
     signature record), it still names the locked commit and the recorded signer, and its
     statement is the one the lock records;
   - the downloaded bytes have the SHA-256 the statement and the lock name.

   Otherwise the package is compiled from source, as before, with a warning when an asset was
   expected and failed a check. Nothing from an asset is executed while resolving or while
   checking it: it is hashed, stored and put on a class path, exactly where a jar compiled from
   source would be.

   Amended 2026-12-04 after the security review: the signed message is read with the one parser
   that splits a tag object as git does (`TagVerifier.parse`, ING-60): a statement after the
   signature is never part of it, and an ambiguous signature block is refused.

2. **Trust on first use of an asset hash is rejected.** Recording whatever digest the host serves
   the first time would let a compromised host or account swap binaries before the first lock,
   with nothing in the lock to show it. A reproducible-build check (ING-55) is the other voucher
   that would be acceptable: the hook is the statement's `recipe` and `closure`, which name what a
   rebuild must reproduce, and a future `use = "reproduced"` mode. It is not implemented here.

3. **Equivalence.** An asset stands for one output of binary mode: the package compiled with
   Ingot's recipe against a given compile class path. It is eligible only when:

   - `recipe` is the recipe version of the consumer's Ingot (`OutputCache.RECIPE`);
   - `java` is the release the consumer compiles the package for (the package's `java` key);
   - `closure` is the SHA-256 of the sorted lines `<path> <version> <commit> release <java>` of
     every package the consumer compiles it against (its compile class path, ADR-0017): a
     consumer that selects another version of any of them compiles from source;
   - the package needs no Maven artifact to compile and declares no annotation processor
     (ADR-0020). Both are follow-ups.

   The JDK that compiled the asset is not part of the check (maintainer decision): the signer
   vouches for the bytes, and `--release` fixes the class file target. An asset that does not fit
   is reported once, as a note, when `ingot lock` writes the lock; builds compile it silently.

   Amended 2026-12-04 after the security review: a prebuilt output is stored under a key of its
   own, the SHA-256 of the compile key and the statement, never under the compile key. A build
   reads it only while it approves it without a process: it opted in, its lock records that
   statement and a signer, and its trust rule still trusts the signer. Another project of the
   machine that did not opt in, a withdrawn opt-in or a revoked signer compile from source. The
   record says `origin prebuilt` and the statement.

4. **Opt-in on the consumer side.** The root manifest declares

   ```toml
   [prebuilt]
   use = "signed"     # "off" (the default) or "signed"
   ```

   It is part of the lock's inputs digest only when present, so earlier locks keep their fast
   path. A dependency cannot opt in for its consumer.

5. **The lock records the statement.** A `[[package]]` entry gains an optional
   `prebuilt = "java=25 recipe=1 closure=sha256:... jar=sha256:... sources=sha256:..."`, written
   only when rule 1 holds at lock time. `lock-version` stays `1`; older locks read unchanged and
   entries without assets are byte for byte as before. A change of the statement (a tag signed
   anew with another asset) is a lock diff and fails `--locked`, like any changed entry. The
   statement is read when the tag is read: on a full resolution, never on the fast path, which
   keeps its zero-process warm path; the check at use time (rule 1) covers the fast path.

6. **Discovery: GitHub releases first, behind an interface.** Asset names are derived, never
   taken from the host: `<name>-<version>-ingot.jar` and `<name>-<version>-ingot-sources.jar`,
   `<name>` being the last segment of the package path. They are fetched from
   `https://github.com/<owner>/<repo>/releases/download/<tag>/<asset>` when the locked source is
   exactly `https://github.com/<owner>/<repo>[.git]`, with `java.net.http` (JDK), anonymously.
   Redirects are followed only to `https` URLs, at most five, never with credentials; a
   response larger than the limit is dropped. Private repositories and other hosts (GitHub
   Enterprise, GitLab, Gitea) are follow-ups: they need credentials, which must come from the
   user's git credential helper through `GitRunner` and never appear in an argument, a URL or a
   log.

7. **Where it applies.** The Gradle plugin's binary mode and standalone mode consult assets when
   an output is missing, through the core (`Workspace.prebuilts`), so neither resolves. The Maven
   extension compiles from source and is unchanged. `ingot fetch --export/--import`, vendoring
   and cache directories carry sources; outputs that came from assets are marked
   `origin prebuilt` and, like imported outputs, are left out of `ingot store export` unless
   `--include-imported` is given. A package whose tag is in no git cache of the machine (a
   vendored tree or an imported bundle on a clean runner) cannot have its tag verified again, so
   it is compiled from source.

8. **Publishing.** `ingot release <level> --yes --sign --prebuilt <dir>` compiles the package at
   `HEAD` with binary mode's recipe, against the packages of its own `ingot.lock`, writes the two
   jars into `<dir>`, and adds the statement to the message of the signed tag it creates. The
   maintainer uploads the two files to the release of that tag (`gh release upload`). The
   package path is declared with `--package` or `[workspace] repository`, never inferred from a
   remote, as for `bind = "message"` (ING-60); when the `origin` remote is a GitHub repository,
   the path it implies must be the declared one, case included, or the release is refused
   (maintainer decision: no guessing which path consumers lock). The dry run prints the path.

## Consequences

### Positive

- A consumer that trusts a package's signer skips compiling it, with the same trust root as for
  its sources and no new key material.
- A consumer that does not opt in, or whose policy does not trust the signer, sees nothing
  change.
- The lock shows which binaries a build may use, and a re-tag with another binary is a lock diff.

### Negative

- A binary trusted this way is trusted on the signer's word: a signer who builds on a
  compromised machine publishes a compromised jar that matches its statement. Source builds have
  the same exposure to a compromised signer, but a reviewer can read source.
- An asset is eligible only when the consumer selects exactly the versions the publisher compiled
  against. Leaf packages always qualify; others qualify when consumers do not raise their
  dependencies.
- One more process (`git verify-tag`) per asset used, on a cold output only.

### Risks

- A host that serves the right statement but a wrong asset: refused by the digest, compiled from
  source with a warning.
- An edited lock that names another digest: refused, the statement of the verified tag must be
  the lock's.
- A compromised signing key: the same as for tags (ADR-0022); `--accept-signer` and key rotation
  apply. Consumers who want a second voucher wait for ING-55.

## Alternatives Considered

- A signed manifest file attached to the release: a second signature format to verify, with no
  advantage over the tag message that is already verified.
- Trust on first use of the asset hash: rejected (rule 2).
- Keying the asset by the publisher's JDK, as the output cache keys outputs: no two machines
  would share an asset; the signature, not byte identity, is what is trusted.
- Credentials through `gh` or a token environment variable: a second credential path beside git's;
  deferred to the follow-up that adds private repositories, through git's credential helper.

## References

- Tracking: [ING-19](https://github.com/romulofebasi/ingot/issues/19); follow-ups [ING-62](https://github.com/romulofebasi/ingot/issues/130) and [ING-63](https://github.com/romulofebasi/ingot/issues/131); ING-55
  ([#100](https://github.com/romulofebasi/ingot/issues/100)); ING-60
  ([#125](https://github.com/romulofebasi/ingot/issues/125))
- [Prebuilt binaries](../prebuilt.md), [Signed tags](../trust.md), [Gradle binary mode](../gradle-plugin.md#binary-mode)
