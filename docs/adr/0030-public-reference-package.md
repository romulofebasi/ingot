# ADR 0030: A public reference package proves the public path

## Status

Accepted (2026-12-05, with #177) (Accepted when the pull request of ING-86 merges)

## Date

2026-12-05

## Context

Every git dependency in the README and the guides is a placeholder or a local fixture. The
README quick start names `github.com/your-org/your-lib`, which nobody can build, and
[try it locally](../first-use.md#try-it-locally) creates a library in a local repository.
The end-to-end scripts do the same: `scripts/adopt-e2e.sh` and `scripts/publish-smoke.sh`
depend on a `file://` package they create.

Local fixtures are the right tool for most tests: they are fast, need no network and cover
every edge case. They cannot cover the path a new user actually takes:

- an anonymous `git` fetch over HTTPS from a real host, with that host's protocol version,
  redirects and rate limits;
- tags created and pushed by a real release, read back through `ls-remote` and a mirror;
- tag signatures made with a real key by `ingot release --sign`, verified by a trust policy
  that a user copies from the documentation, with `bind = "message"`
  ([trust](../trust.md#binding-a-signature-to-the-package), ING-60);
- the Gradle plugin and the Maven extension as published on Maven Central, not as built from
  a checkout;
- `ingot outdated` against a package that really has a newer release.

A regression in any of these reaches users first. A reader also learns faster from a line
they can paste and run than from a placeholder.

## Decision

1. **A real public package, `github.com/romulofebasi/ingot-touchstone`**, is Ingot's
   reference package. A touchstone is the stone assayers used to test the purity of gold; the
   package tests that the public path works. It is a tiny Java library for gold fineness and
   karats (module `br.com.febasi.touchstone`), small enough to read in a minute.
2. **Its contract**, which the Ingot docs and checks rely on:
   - a small, stable API, Java 25, no runtime dependencies, the standard layout, an
     `ingot.toml` with `name = "touchstone"` and its `module`;
   - versions are semver tags made by `ingot release`, which checks the API diff;
   - every tag is SSH-signed with a dedicated demo key and its signed message carries
     `ingot-package: github.com/romulofebasi/ingot-touchstone`. The public key and a trust
     policy example are published in [trust](../trust.md#a-public-example-touchstone) and in
     the package's README;
   - the latest release is always one minor version ahead of the version the docs lock
     (today 1.0.0 and 1.1.0), so `ingot outdated` and `ingot update` have something to show.
     A new release moves both, and the docs and checks with them, in one change.
3. **The docs use it as the real example.** The first-use guide and the README quick start
   depend on it instead of a placeholder.
4. **A scheduled check proves the path.** `scripts/touchstone-e2e.sh`, run weekly and on
   demand by the Touchstone e2e workflow (and on a pull request that changes it), locks and builds a consumer of touchstone from an
   empty Ingot home, anonymously, with the released CLI, the Gradle plugin and the Maven
   extension from Maven Central; it checks `ingot outdated`, `ingot why`, and a `require`
   policy with the demo key and `bind = "message"`, and that another key is refused. It uses
   no secrets and retries network steps. It is not a required check: it tests the outside
   world, which a pull request cannot fix.
5. **Maintenance.** The package lives in its own repository, maintained with Ingot. The private
   key exists only as the Actions secret `TOUCHSTONE_SIGNING_KEY` of that repository; no copy
   is kept elsewhere. Rotating it is a new key, published in the same places, and a signer
   change that consumers acknowledge with `--accept-signer`
   ([signer changes](../trust.md#signer-changes)); old tags stay as they are.

### What it is not

- **Not a Febasi product.** It carries no support promise beyond keeping Ingot's examples
  working; it is never published to Maven Central or any registry.
- **Not the release key.** The demo key signs touchstone's tags only. Ingot's releases are
  signed with the Febasi release key ([KEYS](../../KEYS)), and no trust policy should list
  the demo key for anything but touchstone.

## Consequences

### Positive
- The quick start runs as written, from any machine with git and a JDK.
- A break of the public path (GitHub, Maven Central, a published artifact, signature
  verification) is noticed within a week, by a job, before users report it.
- The trust example in the docs is real: copying it accepts real tags.

### Negative
- One more repository to keep alive, and docs that change when it releases.
- The check depends on GitHub and Maven Central being up; a failure may be theirs.

### Risks
- The repository is deleted, renamed or its tags moved: every example breaks. Mitigation: the
  weekly check, the same owner as Ingot, and protected `v*` tags on the repository
  (a follow-up of ING-86).
- The demo key leaks: someone could sign a tag of touchstone. Mitigation: it only signs
  touchstone, `bind = "message"` ties a signature to this package, the lock records the
  signer, and a rotation is a visible signer change.
- Rate limits make the check flaky. Mitigation: retries with backoff, and no network calls
  beyond what a user's first build makes.

## Alternatives Considered

- Keep local fixtures only: they cannot exercise HTTPS, real tags or published artifacts.
- Use an existing open-source library: it would have no `ingot.toml`, no signed tags with
  the binding line, and no promise of a newer minor release.
- Point the docs at Ingot's own repository: its tags are releases of the tool, not a library
  to depend on, and its signing key is the release key.
- Sign touchstone with the Febasi release key: it would widen what that key vouches for and
  put it into a demo workflow.

## References

- [ADR-0002](0002-package-identity-and-versions.md) package identity and versions,
  [ADR-0015](0015-freshness-without-phoning-home.md) freshness,
  [ADR-0021](0021-verified-semantic-versioning.md) verified semver,
  [ADR-0022](0022-signed-tags-and-trust-policy.md) signed tags and the trust policy
- `scripts/touchstone-e2e.sh`, `.github/workflows/touchstone-e2e.yml`
- <https://github.com/romulofebasi/ingot-touchstone>
- Tracking issue: ING-86 (#176)
