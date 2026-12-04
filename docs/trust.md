# Signed tags and the trust policy

The lock proves that the content of a package is the content first locked
([ADR-0004](adr/0004-lockfile-as-integrity-record.md)). It does not prove who published the tag.
A trust policy closes that gap: each locked tag must be signed by a key the project trusts, and
the signer is recorded in `ingot.lock` next to the commit and the content hash
([ADR-0022](adr/0022-signed-tags-and-trust-policy.md)).

Without trust declarations nothing changes: tags are not checked, no signer is recorded and
`ingot.lock` is written byte for byte as before.

## Declaring whom you trust

Only the root manifest declares trust, for every package of the build list, transitive ones
included, as with `[allow-processors]`. A dependency cannot declare trust for you; workspace
members are your code and are not checked.

```toml
[trust]
mode = "require"                 # "off", "report" or "require"; default "require"
policy = { file = "trust/acme.toml", hash = "sha256:6f1c...e04b" }

[trust-signers]
alice = { ssh = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDFul54dNrhPnaqJywvaAmfnu6tfolqgROJCAj98supF alice@acme.com" }
release = { openpgp = "trust/release.asc", fingerprint = "6E708B7C59AA8C99EEAC41F8394264CAE3F4C953" }

[trust-packages]
"github.com/acme" = ["alice", "release"]   # every package under github.com/acme
"github.com/acme/legacy-java" = "unsigned"  # exempt: not checked, no signer recorded
"*" = ["release"]                          # everything else
```

| Key | Meaning |
| :-- | :-- |
| `[trust] mode` | `off`: nothing is checked. `report`: every tag is checked and the signer recorded, but an unsigned or untrusted tag is only reported as a warning (for adoption). `require`: such a tag fails the command. Default `require` when any trust table is present. |
| `[trust] policy` | An organization policy file, relative to the project, pinned by the SHA-256 of its bytes (`shasum -a 256 trust/acme.toml`). A file that does not match the hash fails. |
| `[trust-signers]` | Named keys. `ssh` is the public key line of a `.pub` file (`ssh-ed25519`, `ssh-rsa`, `ecdsa-sha2-*` and the `sk-` variants; the comment is ignored). `openpgp` is a key file (`gpg --armor --export <fingerprint>`, armored or binary) relative to the file that declares it, with the full `fingerprint` of its primary key; the file must hold exactly that one primary key. Names are lower case letters, digits, `.`, `_` and `-`. |
| `[trust-packages]` | For a package path or a path prefix (whole segments, starting with a host), or `*`: the signers one of which must have signed the tag, or `"unsigned"` to exempt it. |

The rule for a package is the most specific one that matches: the exact package path, then the
longest prefix, then `*`. When `ingot.toml` and the policy file have a rule with the same key,
the manifest's applies: the manifest chose the policy file and pins it, so it is the root of
trust either way. In `require` mode a package that no rule matches fails; add a rule, or `"*"`.

A package pinned by `rev` has no tag. A rule with signers fails it in `require` mode; exempt it
with `"unsigned"` or require a version.

Anything malformed fails: an unknown key, a mode other than the three, a signer named twice
(the manifest and the policy file share one namespace), a rule that names an unknown signer, a
key file that does not hold its stated fingerprint, a path that leaves the project. A policy is
never read with another meaning than the one written. The JSON schema of `ingot.toml` covers
these tables ([schemas/ingot.toml.schema.json](../schemas/ingot.toml.schema.json)), and
[schemas/ingot.trust-1.schema.json](../schemas/ingot.trust-1.schema.json) covers policy files.

### Organization policy files

A policy file shares signers and rules between projects. It has the same two tables and a
format version, nothing else (no mode, no nested policy):

```toml
trust-version = 1

[trust-signers]
release = { openpgp = "release.asc", fingerprint = "6E708B7C59AA8C99EEAC41F8394264CAE3F4C953" }

[trust-packages]
"github.com/acme" = ["release"]
"git.acme.internal" = ["release"]
```

A rule of the policy file can only name signers of the same file; a rule of `ingot.toml` can
name signers of either. Key files of a policy file are relative to it and must stay inside the
project. Because the hash pins the policy and each fingerprint pins its key file, a change to any
of them is a visible change of `ingot.toml` or a failure.

## What is recorded

```toml
[[package]]
path = "github.com/acme/money-java"
version = "1.4.2"
source = "https://github.com/acme/money-java.git"
tag = "v1.4.2"
commit = "a91f3c0b2d4e6f8a0b1c2d3e4f5a6b7c8d9e0f1a"
hash = "sha256:41d7...9b3c"
signer = "ssh:SHA256:vSNanEI0G8XoLScrvA0UnSIE/EJtykIcwiZ5gUwYZ78"
dependencies = []
```

`signer` is `ssh:` and the SHA-256 fingerprint `ssh-keygen -l` prints, or `openpgp:` and the
full fingerprint of the primary key (40 hex digits, or 64 for version 5 and 6 keys). A signature
made by a subkey is recorded by its primary key. The field is written only for a tag the policy
verified, so `lock-version` stays `1` ([lockfile](lockfile.md#fields)).

The trust declarations are part of the lock's inputs digest, but only when they exist: a change
of mode, policy hash, signer or rule makes the next `ingot lock` resolve and check again, and a
lock written before ING-50 keeps its fast path.

## How a tag is verified

For each package resolved from a tag:

1. The tag `refs/tags/<tag>` is read from the mirror. A lightweight tag is unsigned. An annotated
   tag must point at the locked commit, have type `commit` and carry the same tag name: a
   signature made for `v9.9.9` is never accepted for `v1.0.0`. A tag object that points elsewhere
   fails as a moved tag.
2. `git verify-tag --raw <tag object id>` runs through Ingot's `GitRunner` in a private temporary
   directory (mode `0700`) that holds:
   - an empty repository whose configuration Ingot writes: `gpg.program`, `gpg.ssh.program`,
     `gpg.ssh.allowedSignersFile` and `gpg.minTrustLevel`. git reads the mirror's objects
     through `GIT_OBJECT_DIRECTORY`, never the mirror's configuration;
   - an allowed signers file with the SSH keys of the rule only, each under its signer name and
     the `git` namespace;
   - a GnuPG home whose keyring holds the OpenPGP keys of the rule only.

   The system and global git configuration are left out (`GIT_CONFIG_NOSYSTEM`,
   `GIT_CONFIG_GLOBAL` pointing at an empty file) and every inherited `GIT_*` variable and
   `GNUPGHOME` is removed, so your keyring, your allowed signers file, an `includeIf`, or
   `GIT_CONFIG_PARAMETERS` cannot widen what is trusted. The directory is deleted afterwards.
3. The output must say so: for SSH, `Good "git" signature for <signer> with <type> key
   <fingerprint>`, and the fingerprint must be that signer's; for OpenPGP, `GOODSIG` and
   `VALIDSIG`, whose primary key fingerprint must be a signer of the rule. Exit code 0 alone is
   not enough. An expired or revoked OpenPGP key fails.

A failure names the key that signed, when the signature says (`ssh:SHA256:...`, or the OpenPGP
fingerprint or key id), the rule and where it is declared, and the signers it trusts:

```text
error: tag v1.0.0 of github.com/acme/money-java is signed by ssh:SHA256:Xa3...q8, which the
trust rule "github.com/acme" (ingot.toml) does not trust (the key is not one of the rule's
signers). Trusted signers: alice (ssh:SHA256:vSN...78), release (openpgp:6E70...C953) (docs/trust.md).
```

`gpg` and `ssh-keygen` must be on the `PATH` when a tag of that kind is verified. X.509
signatures, which Sigstore's gitsign produces, are reported as not supported; see
[Sigstore and gitsign](#sigstore-and-gitsign).

A mirror written by Ingot 0.8 or earlier may hold the commit of a tag fetched alone instead of
its tag object. When the host is read, the tag object is fetched by its id; when the command
works from the cache, it fails and asks for `--refresh`.

### Verify once

A verified signature is recorded under `$INGOT_HOME/signatures`, keyed by repository URL, tag,
commit and signer. A command that reads a package from the lock and the cache (the
[fast path](lockfile.md#the-fast-path), `ingot fetch`, [settled packages](lockfile.md#settled-packages))
trusts that record for the locked signer and runs no process for it; without a record it
verifies the tag from the mirror, offline, and writes one. A package read from its host is
always verified again, so a tag signed anew is noticed. `--verify` trusts no record. Like tree
records, these protect against stale state, not against someone who can write to
`$INGOT_HOME`.

## The recorded signer is enforced

Every command that builds from the lock enforces the recorded signer, offline: `ingot lock` and
`ingot lock --locked` on the fast path, `ingot fetch`, `ingot model`, `ingot sbom` and the Gradle
plugin and Maven extension, which never resolve on their own. A tag in the cache that is not
signed by the recorded key fails in every mode but `off`, as does a lock edited to claim another
signer. A lock that lacks a signer the policy now verifies is out of date (`require`) or reported
(`report`).

Bundles carry no tags. When a vendored or imported tree serves a package and the cache has no
mirror of it, the signer the lock records stands, after checking that the rule still trusts it;
it was verified when the lock was written, and `--refresh` verifies it again from git.

## Signer changes

The lock records one signer per package. When a package's signer changes (the tag of a new
version is signed by another trusted key, a tag is signed anew, or a tag is no longer verified),
`ingot lock` fails and writes nothing, in `report` and `require` mode alike:

```text
error: the signer of github.com/acme/money-java changed: ingot.lock records ssh:SHA256:vSN...78
for 1.4.2, and tag v1.5.0 of 1.5.0 is signed by ssh:SHA256:Kd0...3a. A change of signer is
never accepted silently. If it is expected (a key rotation), run `ingot lock --refresh
--accept-signer github.com/acme/money-java=ssh:SHA256:Kd0...3a` and commit the result, so the
change is visible in review (docs/trust.md#signer-changes).
```

The acknowledgment names the package and the exact new signer (`none` when the package loses
its signer), and is accepted only with `--refresh`, so every host is read again first. It cannot
be combined with `--locked`; a locked build with a changed signer fails as an out-of-date lock.
The Gradle plugin and the Maven extension never accept a signer change. A package that had no
signer may gain one without an acknowledgment; the new `signer` line shows in the diff.

Deleting the `[[package]]` entry by hand also makes the next `ingot lock` record the new
signer, as it does for a moved tag; that edit is visible in review too. Switching `mode` to
`off` drops every signer and is a visible change of `ingot.toml`.

## Adopting it

1. Add the signers and rules with `mode = "report"` and run `ingot lock`. Warnings list every
   tag that is unsigned or signed by a key the policy does not know; signed tags get their
   `signer` line.
2. Ask maintainers to sign their release tags (`git tag -s`, with `gpg.format = ssh` for SSH
   keys), add their keys, or exempt packages with `"unsigned"`.
3. Switch to `mode = "require"` once `ingot lock` prints no warning.

## Sigstore and gitsign

gitsign signs tags with short-lived X.509 certificates and records them in the Rekor
transparency log. Verifying them robustly needs the Sigstore trust roots, an identity policy
(issuer and subject) and, for the log, the network, none of which the JDK-only core has. Such a
tag is reported as `UNSUPPORTED` today, which `require` mode refuses. The extension point is
reserved: a signer kind besides `ssh` and `openpgp` (for example
`{ gitsign = { issuer = "...", identity = "..." } }`), verified through a configured
`gpg.x509.program` in the same isolated directory. Running a transparency log is out of scope.
