# ADR 0022: Signed tags, a trust policy and verified binaries

## Status

Accepted (decisions 1 to 4, ING-50); decision 5 remains proposed (ING-55)

## Date

2026-11-30, accepted 2026-12-04

## Context

The lock (ADR-0004) proves that the content of a package is the content that was first locked. It does not prove who published the tag: a compromised account or host can publish a malicious tag that is locked on first use. Git supports signed tags (OpenPGP and SSH), and Sigstore's gitsign adds keyless signatures with a transparency log. Separately, nothing checks that a jar published to Maven Central for a coordinate a package provides was built from the source it claims.

## Decision

1. Ingot verifies tag signatures through `git verify-tag` (via GitRunner) for OpenPGP and SSH signatures, and gitsign where configured.
   Adjusted 2026-12-04 (ING-50): verification runs `git verify-tag --raw <tag object id>` in a private temporary directory: an empty repository whose configuration Ingot writes, the mirror's objects read through `GIT_OBJECT_DIRECTORY` (never its configuration), an allowed signers file and a GnuPG keyring holding the keys of the applicable rule only, and no system, global or inherited `GIT_*` configuration. The tag object must point at the locked commit and carry the locked tag name; a lightweight tag is unsigned. Success needs exit code 0 and the verifier's own success line naming a key of the rule. gitsign (X.509) is not implemented: it needs the Sigstore trust roots, an identity policy and the network, which a JDK-only core cannot verify robustly. Such tags are reported as unsupported, and the signer kind is the reserved extension point ([docs/trust.md](../trust.md#sigstore-and-gitsign)).
2. A trust policy says whom to trust: `trust` per dependency in the manifest, and an optional organization policy file pinned by hash. Rules match signers per host or path prefix.
   Adjusted 2026-12-04 (ING-50): the root manifest declares `[trust]` (mode and policy file), `[trust-signers]` (named SSH keys, and OpenPGP key files bound to their primary key fingerprint) and `[trust-packages]` (a package path, a path prefix in whole segments, or `*`, mapped to signer names or to `"unsigned"`), for every package of the build list, as `[allow-processors]` does (ADR-0020). The policy file (`trust-version = 1`) has the same two tables. The most specific rule applies; on the same key the manifest's rule wins, since the manifest pins the policy file. Malformed declarations, a policy file that does not match its hash, a key file that does not match its fingerprint and a rule naming an unknown signer all fail. The declarations are part of the lock's inputs digest when they exist ([docs/trust.md](../trust.md#declaring-whom-you-trust)).
   Adjusted 2026-12-04 (ING-60): a rule in table form, `{ signers = [...], bind = "message" }`, requires the signed tag message to hold the line `ingot-package: <package path>` (exact, on its own line, case-sensitive, trailing whitespace ignored, only before the signature). A tag without it fails as unbound before its signature is checked. The signature starts where git says it does (the last line of the object that starts with an armor header, untrimmed); a tag whose signature block could be read two ways is refused under every rule (security review of #129). A signer verified under a bound rule is recorded with `binding = "message"` in its lock entry, and a bundle without a mirror stands for a bound rule only with that entry. A manifest rule overrides an organization policy's `bind` for the same key. The binding is part of the signature record key, so a check made without it never satisfies a bound rule, and of the inputs digest only for bound rules, so earlier locks keep their fast path. Adding `bind` re-verifies the packages under the rule; the signer stays (the entry gains `binding`), so it is not a signer change unless the check fails. `ingot release --sign` writes the line when the package path is known (`[workspace] repository`, or `--package`). The binding is opt-in: the default stays unbound until ecosystems write the line ([docs/trust.md](../trust.md#binding-a-signature-to-the-package)).
3. The lock records the signer fingerprint of each package. A change of signer is a visible lock diff and is accepted only with `--refresh` and an explicit acknowledgment, never silently.
   Adjusted 2026-12-04 (ING-50): `signer` is an optional field of `[[package]]` (`ssh:SHA256:...` or `openpgp:<full fingerprint>` of the primary key), written only for a verified tag, so `lock-version` stays `1` and older locks read unchanged. The acknowledgment is `ingot lock --refresh --accept-signer <path>=<signer>` (`none` when the signer is lost); it applies in report and require mode, compares with the existing entry of the package, and is never accepted by `--locked` or by the Gradle and Maven integrations. Deleting the entry by hand is a reviewed lock change as for a moved tag. Commands that build from the lock enforce the recorded signer offline; a verified signature is recorded under `$INGOT_HOME/signatures` so the warm path runs no process, and `--verify` ignores those records ([docs/trust.md](../trust.md#signer-changes)).
4. Policies have a report mode for adoption and an enforce mode where unsigned or untrusted tags fail.
   Adjusted 2026-12-04 (ING-50): the modes are `off` (the default without trust declarations), `report` and `require` (the default with them). A package no rule matches, and a `rev` pin under a rule with signers, fail in `require` mode and are reported in `report` mode.
5. For packages that provide Maven coordinates, `ingot verify-binary` rebuilds the locked source with the reproducible recipe (ING-32) and compares the result with the published artifact.

## Consequences

### Positive

- The hallmark gains a fourth stamp: who signed.
- Published binaries can be checked against their source.

### Negative

- Signing becomes part of releasing a package; unsigned ecosystems adopt it gradually.
- Verifying a tag runs `git verify-tag` and `gpg` or `ssh-keygen`: one or two processes per package read from its host. Records of verified signatures keep the warm path at zero processes.

### Risks

- Key loss and rotation. Mitigation: signer changes are explicit lock diffs and the policy supports several signers.
- A tag signed anew at the same commit is noticed when its host is read (`--refresh`, a change that touches the package), not on the fast path, as for a moved tag (ADR-0004, rule 3).
- A signature does not bind the repository or the package (added 2026-12-04 after the ING-50 security review): under a prefix rule, whoever controls the host of one package can serve a sibling package's tag of the same name, signed by the same trusted key. Mitigation: exact-path rules or one signer per package for critical packages ([docs/trust.md](../trust.md#threat-model-and-limits)); an opt-in binding that requires the signed tag message to name the package path is [ING-60](https://github.com/romulofebasi/ingot/issues/125), opt-in through `bind = "message"` (decision 2).
- Anyone who can write to `$INGOT_HOME` (mirror objects, alternates, records) is outside what signatures protect, as for tree records.

## Alternatives Considered

- Trust on first use only: does not stop a malicious first publication.
- A Febasi-run signing service: contradicts running in the user's environment.
- Verifying signatures in Java (the JDK has Ed25519, RSA and ECDSA): avoids processes, but re-implements SSHSIG and OpenPGP signature parsing that `git verify-tag` already does; rejected for ING-50.
- Trusting the user's keyring and allowed signers file: makes what a build trusts depend on the machine; rejected.

## References

- Tracking: [ING-50](https://github.com/romulofebasi/ingot/issues/95), [ING-55](https://github.com/romulofebasi/ingot/issues/100)
- [Brainstorm of 2026-11-30](../roadmap-ideas.md)
- [Signed tags and the trust policy](../trust.md)
