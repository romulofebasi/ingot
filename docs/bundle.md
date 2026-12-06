# Bundles and `ingot.provenance`

A **bundle** is a directory of locked package trees with a provenance record at its root.
`ingot vendor` writes one into `vendor/ingot/` ([vendoring](vendor.md)); a trusted worker
writes one with `ingot fetch --export <dir>`, and a job without the libraries' git credentials checks it and copies
it into `.ingot/import/` with `ingot fetch --import <dir>` ([trusted export](trusted-export.md)).
Both transports of
[ADR-0008](adr/0008-private-libraries-vendor-and-export.md) use this one format, so the
same code writes it and the same rules verify it. So do the source entries of a
[cache directory](cache.md) (ING-33): each is a bundle of one package, `kind = "cache"`, whose
`lock` is the digest of a lock of that package alone.

A bundle is never trusted. The trust anchor is `ingot.lock`, which is reviewed in pull
requests: every package of a bundle is checked against its lock entry (commit and SHA-256
content hash) before a command builds from it, and anything else in the directory is an
error.

## Layout

```
vendor/ingot/
├── ingot.provenance                           the record (below)
├── .gitattributes                             "* -text", fixed content
└── example.com/acme/
    ├── decimal@0.9.1/                         <package path>@<version>
    │   ├── ingot.toml
    │   └── src/main/java/...
    └── money@1.4.0/
        └── ...
```

- One directory per locked package, named `<package path>@<version>` (`@rev` for a root
  `rev` requirement). It holds the files of the locked commit, byte for byte, and nothing
  else. For a package in a repository subdirectory it holds that subdirectory only, and its
  package path includes the subdirectory, so `example.com/acme/mono@1.0.0/` and
  `example.com/acme/mono/lib@1.2.0/` never collide.

- `.gitattributes` turns off line-ending conversion, so a checkout on Windows with
  `core.autocrlf` keeps the bytes the record lists. Ingot writes it with fixed content;
  a changed one is an error.
- Nothing else may exist: no other file or directory at any level.

## `ingot.provenance`

TOML, written deterministically: packages sorted by path, files sorted by the UTF-8 bytes
of their paths (the order of the content hash).

```toml
# ingot.provenance: written by `ingot vendor`. Do not edit.
provenance-version = 1
kind = "vendor"
ingot = "ingot 0.6.0"
created = "2026-11-29T12:00:00Z"
lock = "sha256:5e0c...41aa"

[[package]]
path = "example.com/acme/decimal"
version = "0.9.1"
source = "https://github.com/acme/decimal-java.git"
tag = "v0.9.1"
commit = "5be27d4f0c1e9a7d2b3c4e5f60718293a4b5c6d7"
hash = "sha256:9f2c...0d1e"
files = [
  "0b6f...8c21 ingot.toml",
  "77a1...e940 src/main/java/com/acme/Decimal.java",
]
```

| Field | Meaning |
| :-- | :-- |
| `provenance-version` | Format version. This Ingot reads `1` and refuses anything else |
| `kind` | `vendor`, `export` or `cache`: the command that wrote the bundle (`cache` is one package of a [cache directory](cache.md)) |
| `ingot` | The Ingot version that wrote it |
| `created` | When it was written, an ISO-8601 instant in UTC |
| `lock` | Digest of the `[[package]]` entries of the `ingot.lock` it was written for |
| `path`, `version`, `source`, `tag`, `commit`, `hash` | The package's `ingot.lock` entry: what was fetched, from which URL, tag and commit, and its content hash |
| `files` | Every file of the tree as `"<hex sha256> <path>"`, the per-file record febasi-standards ADR-0004 asks for |

The `lock` digest is `sha256("ingot.lock packages 1\n" + the [[package]] tables as
ingot.lock renders them)`. It does not cover the manifest digest (`inputs`), so a bundle
stays valid for a lock that only gained that digest.

`ingot vendor` does not rewrite a bundle that still verifies, so `created` changes only
when the vendored packages change, and review diffs stay small.

## Verification

Every command that reads a bundle runs the same checks, and stops at the first failure
with a message that names the file:

1. The bundle directory, every package directory and every directory above it are real
   directories, not symbolic links.
2. The record parses, and every value is well formed: a valid package path, a version,
   a full commit id, `sha256:` digests, and file paths that are relative, have no `.` or
   `..` segment, no backslash and no control character. No package or file is listed twice.
3. The listed file digests add up to the package's `hash` (the content hash of
   [ADR-0004](adr/0004-lockfile-as-integrity-record.md) is built from them), so the record
   cannot list files that differ from the hash it states.
4. The record copies the lock: the same packages, each with the same version, source, tag,
   commit and hash, and `lock` equals the lock's digest. A bundle for a different lock is
   refused, and the message lists each difference.
5. Each package directory holds exactly the listed files, as regular files with the listed
   SHA-256, and no directory that is not the parent of a listed file. An unlisted file or
   directory, a missing file, a modified file, a symbolic link or a special file is an
   error. Files are opened without following links.
6. Outside the package directories only `ingot.provenance` and `.gitattributes` exist.

On macOS, a bundle on a FAT or exFAT volume is refused before step 1, and so is a target
that `ingot vendor`, `ingot fetch --export` or `--import` would write there: macOS adds an
AppleDouble file `._<name>` beside every file and directory on such a volume, and step 5 or 6
could only refuse them one by one or learn to skip them. Skipping them was rejected: the
content after an AppleDouble header is free, and builds read what lies in the package
directories ([store.md](store.md#volumes-without-extended-attributes)).

Steps 1 to 4 read only the record and the lock; step 5 reads every file. A command that
builds from a bundle runs all of them each time it starts: a bundle has no verification
record, unlike the trees in `~/.ingot` ([verify once](lockfile.md#verify-once)): a
vendored tree is in the repository, where anyone with a pull request can change it, and
hashing sources is cheap next to compiling them.

### Symbolic links

Bundles carry regular files only. `ingot vendor` refuses a package whose tree holds a
symbolic link, and verification refuses any link. A link whose target stays inside the
package is not enough: whether a target such as `a/../b` escapes depends on whether `a` is
itself a link, and checking that is exactly the kind of check that goes wrong. JVM source
packages do not need links.

## Threat model

| Threat | Defense |
| :-- | :-- |
| A pull request edits a vendored file | Step 5 fails and names the file; CI runs `ingot vendor --verify` or any `--locked` build |
| A pull request edits the file and its digest in the record | Step 3: the digests no longer add up to the locked hash |
| A pull request rewrites the record for another commit | Step 4: the record no longer copies `ingot.lock` |
| A pull request forges the hash in `ingot.lock` and brings a vendored tree whose digests add up to it | Offline checks cannot tell: the lock is the anchor and it was changed. Visible in review as a lock change, and caught by `ingot lock --locked --refresh` (or `ingot fetch --refresh`) with credentials, which reads every locked commit from its host, compares its hash with the lock, and never serves a package from the bundle |
| A pull request commits a bundle directory to switch a git project to it | A bundle is used only when the manifest opts in (`transport = "vendor"` or `transport = "import"`); otherwise its presence is an error. An `.ingot/import` is used only with this machine's import record in `INGOT_HOME`, which a commit cannot provide ([trusted-export.md](trusted-export.md#why-an-import-record)) |
| `vendor`, `.ingot` or another directory on the way is a symbolic link out of the project | Refused before anything is read, written, moved or deleted; temporary trees live in `.ingot/tmp`, never next to the target |
| A file added to a package directory or to the bundle root | Step 5 or 6: unexpected file |
| A `._<name>` file added beside a listed file, shaped like the AppleDouble file macOS writes on FAT | Step 5 or 6: unexpected file, as any other; such files are never skipped. On macOS, FAT and exFAT volumes, where the OS writes them itself, are refused up front ([store.md](store.md#volumes-without-extended-attributes)) |
| A path in the record that escapes the tree (`../`, absolute) | Step 2 |
| A symbolic link that points outside the tree, or a package directory replaced by a link | Steps 1 and 5 |
| Line-ending conversion by git | `.gitattributes`; any converted file still fails step 5 |
| A `.gitignore` inside a package that hides vendored files from the consumer's commit | The missing files fail step 5 in CI |
| An exported bundle altered in transit, or swapped for one made for another lock | Import runs steps 1 to 6 against the checkout's `ingot.lock`, copies only listed files, and runs them again on the copy before it replaces an earlier import |
| A worker exports a vendored or forged tree | Export never reads a bundle: it reads git and compares every tree with its locked hash |
| A project with both `vendor/ingot` and `.ingot/import` | An error: one transport per project |
| A file swapped after verification, while the build reads it (time of check to time of use) | Not defended. Ingot verifies when the command starts; the compiler reads the files later, and `ingot.toml` of a package is read again after the check. Whoever can write the project directory during the build can already change the build itself |

## Consumers

The core reads bundles; integrations do not read them directly
([ADR-0006](adr/0006-ingot-model-integration-contract.md)). `Workspace`, which the CLI, the
Gradle plugin and the Maven extension all use, serves each locked package from the bundle
when the bundle (`vendor/ingot` or `.ingot/import`) matches the lock, and its directories then appear in `ingot.model/1`, as
Gradle project directories and as Maven source directories. Tags are never read from a
bundle: resolution that has to read tags still asks the hosts.
