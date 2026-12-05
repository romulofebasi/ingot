# Prebuilt binaries

Binary mode compiles every git package once per machine ([Gradle plugin](gradle-plugin.md#binary-mode),
[standalone mode](standalone.md)). A package can also publish its jar as an asset of its GitHub
release, and a consumer that trusts the package's signer downloads it instead of compiling
([ADR-0027](adr/0027-prebuilt-binaries-bound-to-signed-tags.md)).

A jar is not the source the lock pins, and nothing in `ingot.lock` can describe a jar without
compiling it. So a prebuilt jar is used only on the word of a key your
[trust policy](trust.md) already trusts for that package: the signed release tag states the
SHA-256 of the jar. Without that, or when anything does not match, the package is compiled from
source exactly as before.

## Using prebuilt jars

Opt in from the root manifest, next to a trust policy:

```toml
[trust]
mode = "require"

[trust-signers]
release = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF release@acme.com" }

[trust-packages]
"github.com/acme" = ["release"]

[prebuilt]
use = "signed"     # "off" (the default) or "signed"
```

Then `ingot lock`. For each package whose tag is verified and states a prebuilt jar, the entry
records the statement:

```toml
[[package]]
path = "github.com/acme/money-java"
version = "1.4.2"
source = "https://github.com/acme/money-java.git"
tag = "v1.4.2"
commit = "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a"
hash = "sha256:41d7...9b3c"
signer = "ssh:SHA256:vSNanEI0G8XoLScrvA0UnSIE/EJtykIcwiZ5gUwYZ78"
prebuilt = "java=25 recipe=1 closure=sha256:0e5b...77c1 jar=sha256:9f2a...41de sources=sha256:c3d0...8a12"
dependencies = []
```

The Gradle plugin in binary mode and `ingot build` use it the first time the package's compiled
output is missing on the machine; every later build reuses the output, as for a compiled one.
Nothing else changes: `[prebuilt]` is only read from the root manifest, and without it no asset
is ever downloaded.

### When an asset is used

All of these must hold, otherwise the package is compiled from source:

1. The lock entry has a `signer` and a `prebuilt` statement. The statement was read from the tag
   object whose signature the trust policy verified, and it names this package path and version:
   a statement made for a sibling package or another version is never recorded. Only a line of
   the signed message counts, cut where git cuts it: a statement appended after the signature is
   never read, and a tag whose signature block could be read two ways (an indented or CRLF armor
   line, text after the `-----END` line) is refused ([trust.md](trust.md#binding-a-signature-to-the-package)).
2. The asset fits this build ([what qualifies](#what-qualifies)).
3. The tag object is read again from the local git cache and its signature verified again, now,
   never from a [signature record](trust.md#verify-once): it still names the locked commit and
   the recorded signer, and it states exactly what the lock records.
4. The two assets are downloaded and have the SHA-256 the statement names.

A failed check is a warning, and the package is compiled from source:

```text
warning: prebuilt: github.com/acme/money-java 1.4.2 is compiled from source: the asset
money-java-1.4.2-ingot.jar has sha256:5b1e...09fa, and the signed tag states sha256:9f2a...41de
(docs/prebuilt.md).
```

Nothing from an asset runs while it is checked: it is hashed and stored, and the jar is put on a
class path where the compiled jar would have been.

### Where a prebuilt output is kept

A prebuilt output is stored apart from compiled ones, under a key of its own: the SHA-256 of the
output's compile key and the statement, in `$INGOT_HOME/build/<key>/`, with a record that says
`origin prebuilt` and the statement. A build reads that entry only while it approves it, without
a process or the network: the root opted in, its lock records that statement and a signer for the
same version and commit, and its trust rule still trusts that signer. So:

- another project on the same machine that did not opt in, or locks no statement for the
  package, never reads it and compiles the package (or uses its own compiled output);
- withdrawing the opt-in, or no longer trusting the signer (the lock then drops the signer and the
  statement), makes the next build compile from source;
- an output compiled from source on the machine is always usable: when one exists, no asset is
  downloaded.

The tag itself is verified again when the asset is downloaded, not on every build: later builds
rely on the lock, whose `signer` is enforced as for sources ([trust.md](trust.md#the-recorded-signer-is-enforced)).

### What qualifies

An asset stands for one compiled output: the package compiled with binary mode's recipe against
the packages of its compile class path. It is used only when:

- `recipe` is the compile recipe of your Ingot;
- `java` is the release the package is compiled for (its `java` key);
- `closure` matches the packages your build compiles it against: the SHA-256 of the sorted lines
  `<path> <version> <commit> release <java>` of its compile class path. If your build selects
  another version of any of them (another requirement raised it), the package is compiled here;
- the package needs no Maven artifact to compile and declares no annotation processor. Such a
  package is the only kind whose output key the lock alone fixes; a package with Maven artifacts
  is keyed by the class path its host resolved
  ([ADR-0032](adr/0032-outputs-keyed-by-the-effective-class-path.md)), which no statement can
  name in advance.

A package without git dependencies always qualifies. When a recorded jar does not fit, `ingot lock`
says so once, as a note, when it writes the lock; builds then compile the package without a
warning:

```text
note: prebuilt: github.com/acme/money-java 1.4.2 is compiled from source in this build: its prebuilt
jar does not fit (it was compiled against other versions of the packages it depends on than this
build selects) (docs/prebuilt.md#what-qualifies)
```

**The JDK is not checked.** The asset was compiled by the maintainer's JDK, which may be another
vendor or version than yours. Ingot accepts that: the signer vouches for the bytes, and
`--release` fixes the class file version and the platform API they compile against. Byte for
byte, the jar can differ from the one your JDK would compile; behavior does not, unless a
compiler bug differs between the two JDKs. If that matters, do not opt in, or wait for
reproduced-build verification ([ING-55](https://github.com/romulofebasi/ingot/issues/100)).

### Where assets come from

Asset names are derived, never taken from the host: `<name>-<version>-ingot.jar` and
`<name>-<version>-ingot-sources.jar`, `<name>` being the last segment of the package path. They
are downloaded from `https://github.com/<owner>/<repo>/releases/download/<tag>/<asset>` when the
locked source is `https://github.com/<owner>/<repo>` (with or without `.git`), with the JDK's
HTTP client:

- anonymously: no credential is read or sent, so a private repository's package is compiled from
  source;
- redirects only to `https`, at most five;
- at most 256 MiB per asset;
- the JVM's proxy settings (`https.proxyHost`, `https.proxyPort`) apply; `HTTPS_PROXY` does not.

A missing asset, a 404 or a host that cannot be reached is a warning, and the package is
compiled.

## Publishing a prebuilt jar

`ingot release` builds the jar and writes the statement into the signed tag it creates:

```console
$ ingot release --package github.com/acme/money-java --prebuilt dist
api-diff v1.4.2 (a91f3c0) -> HEAD (7d2e910): no API change (patch)
next version: v1.4.3 (patch)
package path: github.com/acme/money-java (the prebuilt jar is stated for exactly this path)
dry run: no tag created; run `ingot release --sign --prebuilt <dir> --yes` to create v1.4.3

$ ingot release --yes --sign --package github.com/acme/money-java --prebuilt dist
api-diff v1.4.2 (a91f3c0) -> HEAD (7d2e910): no API change (patch)
built the prebuilt jar of github.com/acme/money-java 1.4.3: sha256:9f2a...41de
created signed tag v1.4.3 at 7d2e910
push it with: git push origin v1.4.3
then attach the prebuilt jars to its GitHub release: gh release create v1.4.3 dist/money-java-1.4.3-ingot.jar dist/money-java-1.4.3-ingot-sources.jar
```

- The jar is compiled from `HEAD` as committed (exported from git, not the working tree), with
  binary mode's recipe, against the versions of the package's committed `ingot.lock`: the
  versions a consumer selects when nothing else raises them.
- Its manifest is binary mode's: it names `[package] module` as `Automatic-Module-Name` when the
  package has no `module-info.java` ([manifest](manifest.md#package)). The attribute is part of
  the jar's bytes, so its `jar=` digest differs from that of a jar built by an earlier Ingot,
  which did not write it: a statement made by such a release still qualifies (same recipe), and
  its jar has no module name until the next release is published with `--prebuilt`.
- The tag message gets one more line, which the signature covers:

  ```text
  ingot-prebuilt: github.com/acme/money-java 1.4.3 java=25 recipe=1 closure=sha256:0e5b...77c1 jar=sha256:9f2a...41de sources=sha256:c3d0...8a12
  ```

- `--prebuilt` needs `--sign` to create the tag: consumers trust a statement only from a signed
  tag. Without `--yes` it is a dry run that prints the package path and builds nothing.
- The package path is declared, never inferred from a remote, as for
  [binding](trust.md#binding-a-signature-to-the-package): `--package <path>`, or
  `[workspace] repository` (with the package's directory appended for a package in a
  subdirectory). Without either, the release is refused. When the `origin` remote is a GitHub
  repository, the path it implies must be the declared one, case included: the statement names
  one exact path, and consumers use it only when they lock that same path, character for
  character. The remote URL is never printed. The tag names the path with an `ingot-package:`
  line as well, so consumers whose rule has `bind = "message"` accept it.
- Uploading is yours: `gh release create <tag> <files>`, or `gh release upload` for an existing
  release, or the web interface. Upload the two files with their names unchanged.

A release made without `--prebuilt` has no statement, and every consumer compiles it. To add a
jar to a release that has none, the tag must be signed anew with the statement: consumers see a
changed `prebuilt` field in their next lock, never silently.

## The lock and the other commands

| Command or integration | With prebuilt jars |
| :-- | :-- |
| `ingot lock` | Reads the statement from each verified tag when the host or the mirror is read; one more `git verify-tag` per tag that has one. The fast path reads nothing and keeps the recorded statement. |
| `ingot lock --locked` | A statement that changed (a tag signed anew) is a changed entry and fails, like any out-of-date lock. |
| `--verify`, `--refresh` | As for every entry; the statement is read again when the host is read. |
| Gradle plugin, binary mode | Uses an asset when an output is missing; never resolves, never writes the lock. `-Pingot.verify=true` checks the stored jars against their record as for compiled outputs. |
| `ingot build`, `test`, `run`, `package` | The same as binary mode. The build of another commit for `ingot release` and `ingot api-diff` never uses assets. |
| Maven extension, Gradle source mode | Compile from source; unchanged. |
| `ingot vendor`, `fetch --export/--import` | Carry sources only. A package whose tag is in no git cache of the machine (a vendored tree or an imported bundle on a clean CI runner) cannot have its tag verified again, so it is compiled from source. |
| `ingot store export` / `import` | An output that came from an asset is marked `origin prebuilt` and, like an imported one, is not exported unless `--include-imported` is given ([cache directories](cache.md#outputs-trusted-only-from-a-trusted-writer)). |

`lock-version` stays `1`. An entry without a statement is written as before, and the opt-in
enters the lock's inputs digest only when it is declared, so existing locks keep their fast path.

## What it protects against and what it does not

- **A host that swaps an asset.** Refused by its SHA-256; compiled from source.
- **An edited lock.** A `prebuilt` field that does not match the signed tag fails `--locked`, and
  is refused when the asset is used, since the tag is verified again then.
- **A statement in an unsigned tag, or signed by a key the rule does not trust.** Never recorded.
- **A compromised signer.** Not covered: a key you trust that signs a jar built on a compromised
  machine publishes a compromised jar, which matches its statement. The same key could sign
  compromised source, but source can be reviewed. Reproducing assets from the locked source is
  [ING-55](https://github.com/romulofebasi/ingot/issues/100).
- **Trust on first use of a jar hash** is deliberately not offered: it would let a compromised
  host swap binaries before the first lock, with nothing in the lock to show it.

## Limits and follow-ups

- Public GitHub repositories only. Private repositories (with the credential git already uses)
  and other hosts are [ING-62](https://github.com/romulofebasi/ingot/issues/130).
- Packages that need Maven artifacts or annotation processors, workspace members, and a
  per-package opt-in are [ING-63](https://github.com/romulofebasi/ingot/issues/131).
- X.509 (gitsign) tags are not verified ([trust.md](trust.md#sigstore-and-gitsign)), so their
  statements are never used.
